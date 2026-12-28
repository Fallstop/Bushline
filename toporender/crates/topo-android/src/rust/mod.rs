//! The wgpu renderer of this workspace on MapLibre's device.

mod adopt;
mod compositor;
mod pipelines;
mod source;
pub(crate) mod watch;

use crate::app::App;
use crate::host::{Device, FrameInfo};
use crate::layer::{Ask, Detail, Drawn, Look, PackInfo, Packs, Settings, lock};
use crate::{Priority, log};
use adopt::adopt;
use ash::vk::{self, Handle};
use compositor::{Compositor, Target};
use pipelines::Pipelines;
use source::AppSource;
use std::sync::{Arc, Mutex};
use topo_gpu::Gpu;
use topo_layer::{Camera, Layer, Options, Quad, State};

/// Worker threads for the main pack and for the overview's fewer, larger tiles.
const WORKERS: [usize; 2] = [3, 2];

/// A pack's header, read.
#[derive(Clone)]
pub(crate) struct Pack(Arc<topo_pack::Header>);

impl Pack {
    /// From the start of a pack's file.
    pub fn open(head: &[u8]) -> Result<Pack, String> {
        topo_pack::map_header(head).map(|h| Pack(Arc::new(h))).map_err(|e| format!("{e:#}"))
    }
}

pub(crate) struct Engine {
    gpu: Gpu,
    pipelines: Option<Pipelines>,
    raw: ash::Device,
    layer: Option<Layer>,
    compositor: Option<Compositor>,
    /// The last frame's quads and the output size they were laid out for.
    quads: Vec<Quad>,
    size: [u32; 2],
}

// SAFETY: the layer's tile sources hold channel ends that are not `Sync`; the
// engine is only touched under a mutex, by whichever thread runs MapLibre's callbacks.
unsafe impl Send for Engine {}

/// MapLibre's camera as an affine map from Web Mercator world units to output
/// pixels, y down. Its projection matrix takes world pixels (512 a tile) to
/// clip space; without pitch that is affine.
fn camera(frame: &FrameInfo, size: [u32; 2]) -> [f64; 6] {
    let p = &frame.projection;
    let world = 512.0 * 2f64.powf(frame.zoom);
    let (w, h) = (size[0] as f64, size[1] as f64);
    let k = world / p[15];
    let mut a =
        [w / 2.0 * p[0] * k, w / 2.0 * p[4] * k, w / 2.0 * (p[12] / p[15] + 1.0), -h / 2.0 * p[1] * k, -h / 2.0 * p[5] * k, h / 2.0 * (1.0 - p[13] / p[15])];
    // A map is never mirrored: if this one is, the matrix has y the other way up.
    if a[0] * a[4] - a[1] * a[3] < 0.0 {
        (a[3], a[4], a[5]) = (-a[3], -a[4], h - a[5]);
    }
    a
}

/// The output the map is laid out for: the framebuffer, turned back if the swapchain is pre-rotated.
/// For as long as the host has not caught up with a new window its framebuffer is the old one's shape,
/// which the matrix is stretched over, so the shape is then the map's own.
fn output_size(frame: &FrameInfo) -> [u32; 2] {
    let quarter = (frame.prerotation / std::f32::consts::FRAC_PI_2).round() as i32;
    let [w, h] = if quarter % 2 != 0 { [frame.framebuffer_height, frame.framebuffer_width] } else { [frame.framebuffer_width, frame.framebuffer_height] };
    // How far a pixel may be from square, as a logarithm: the map's size is in whole larger pixels.
    const STRETCHED: f64 = 0.02;
    let stretch = (w as f64 / frame.width / (h as f64 / frame.height)).ln().abs();
    if stretch.is_nan() || stretch <= STRETCHED {
        return [w, h];
    }
    let scale = w.max(h) as f64 / frame.width.max(frame.height);
    [frame.width, frame.height].map(|x| (x * scale).round() as u32)
}

impl Engine {
    /// # Safety
    /// The handles are of a live device, which outlives the engine.
    pub unsafe fn open(device: &Device, settings: &Settings) -> Result<Engine, String> {
        // SAFETY: as above.
        let (gpu, raw, pipelines) = unsafe { adopt(device, settings.sdk, settings.cache_dir.as_deref()) }.map_err(|e| format!("{e:#}"))?;
        let failed = Arc::new(Mutex::new(false));
        gpu.device.on_uncaptured_error(Arc::new(move |e: wgpu::Error| {
            if !std::mem::replace(&mut *lock(&failed), true) {
                log(Priority::Error, &format!("GPU error: {e}"));
            }
        }));
        Ok(Engine { gpu, pipelines, raw, layer: None, compositor: None, quads: Vec::new(), size: [0, 0] })
    }

    /// Start afresh with `packs`.
    pub fn set_packs(&mut self, app: &Arc<dyn App>, packs: &Packs, look: &Look) -> Result<(), String> {
        self.quads.clear();
        // MapLibre's last frame, submitted after anything of wgpu's, may still be sampling the old
        // layer's cells: wait for the whole device, not only wgpu's work. Rare (a pack arrives).
        // SAFETY: MapLibre's live device, on its render thread.
        unsafe {
            let _ = self.raw.device_wait_idle();
            if let Some(compositor) = &mut self.compositor {
                compositor.clear();
            }
        }
        self.layer = None;
        self.wait();
        self.layer = packs[0].clone().map(|main| build(app, main, packs[1].clone(), look));
        Ok(())
    }

    /// Draw what a frame owes: nothing without a pack.
    pub fn frame(&mut self, frame: &FrameInfo, ask: Ask) -> Result<Option<Drawn>, String> {
        self.quads.clear();
        let Some(layer) = &mut self.layer else { return Ok(None) };
        if ask.retry {
            layer.retry();
        }
        layer.local_levels = ask.offline;
        let size = output_size(frame);
        let cam = Camera { mercator: camera(frame, size), size, zoom: frame.zoom, moving: ask.moving };
        let out = layer.frame(&self.gpu, &cam);
        let freed = layer.take_freed();
        if let Some(compositor) = &mut self.compositor {
            // SAFETY: freed textures left the screen frames ago.
            unsafe { compositor.forget(&freed) };
        }
        // Lets wgpu release what its finished submissions held.
        self.gpu.device.poll(wgpu::PollType::Poll).ok();
        let (tile_bytes, cell_bytes) = layer.held();
        let drawn = Drawn {
            tile_bytes: tile_bytes as u64,
            cell_bytes: cell_bytes as u64,
            work: out.work,
            generations: out.generations,
            quads: out.quads.len() as u32,
            rendered: out.rendered,
            redrawn: out.redrawn,
            missing: out.missing,
            blank: out.blank,
            detail: match out.detail {
                topo_view::Detail::Normal => Detail::Normal,
                topo_view::Detail::Partial => Detail::Partial,
                topo_view::Detail::Missing => Detail::Missing,
                topo_view::Detail::Reduced => Detail::Reduced,
            },
            waiting: out.waiting,
            more: out.more,
            overview: out.overview,
            too_wide: out.state == State::TooWide,
            short: false,
        };
        self.size = size;
        self.quads = out.quads;
        Ok(Some(drawn))
    }

    /// # Safety
    /// The frame's command buffer is recording inside its render pass, on the engine's device.
    pub unsafe fn place(&mut self, frame: &FrameInfo) -> Result<bool, String> {
        let Some(layer) = &self.layer else { return Ok(true) };
        if self.quads.is_empty() {
            return Ok(true);
        }
        let pass = vk::RenderPass::from_raw(frame.render_pass);
        let to = Target {
            cmd: vk::CommandBuffer::from_raw(frame.command_buffer),
            pass,
            size: self.size,
            framebuffer: [frame.framebuffer_width, frame.framebuffer_height],
            prerotation: frame.prerotation,
        };
        // SAFETY: MapLibre's device and the pass it is drawing.
        let drawn = unsafe {
            let compositor = match &mut self.compositor {
                Some(compositor) => compositor,
                none => none.insert(Compositor::new(&self.raw, pass).map_err(|e| format!("{e:#}"))?),
            };
            compositor.draw(layer, &self.quads, &to)
        };
        drawn.map(|()| true).map_err(|e| format!("{e:#}"))
    }

    /// Wait for the GPU.
    pub fn wait(&self) {
        self.gpu.device.poll(wgpu::PollType::wait_indefinitely()).ok();
    }

    /// The map has come to rest.
    pub fn rest(&mut self) {
        if let Some(pipelines) = &mut self.pipelines {
            pipelines.rest();
        }
    }

    /// # Safety
    /// The device is alive, and this is the thread that submits to it.
    pub unsafe fn close(self) {
        let Engine { gpu, pipelines, raw, layer, compositor, .. } = self;
        // SAFETY: waiting first means none of the layer's objects are still in a frame.
        unsafe {
            let _ = raw.device_wait_idle();
            if let Some(compositor) = compositor {
                compositor.destroy();
            }
        }
        drop(layer);
        // A short visit to Topo still keeps what it compiled.
        if let Some(mut pipelines) = pipelines {
            pipelines.keep();
        }
        gpu.device.poll(wgpu::PollType::wait_indefinitely()).ok();
    }

    /// Its device has gone, and nothing can be freed on one.
    pub fn abandon(self) {
        std::mem::forget(self);
    }
}

fn build(app: &Arc<dyn App>, main: PackInfo, overview: Option<PackInfo>, look: &Look) -> Layer {
    let options = Options {
        tile_bytes: look.tile_bytes as usize,
        cell_bytes: look.cell_bytes as usize,
        single_sample_upp: look.single_sample_upp,
        seal: true,
        direct: look.direct,
        slice: look.slice,
        ahead: look.ahead,
        urgent: look.urgent,
    };
    let format = wgpu::TextureFormat::Rgba8Unorm;
    let pack = |slot: usize, info: PackInfo| topo_layer::Pack {
        source: Box::new(AppSource::new(app, info.source, info.pack.0.clone(), WORKERS[slot])),
        header: info.pack.0,
        max_upp: info.max_upp,
    };
    let mut layer = Layer::new(format, pack(0, main), options);
    if let Some(overview) = overview {
        layer.set_overview(format, pack(1, overview));
    }
    layer
}
