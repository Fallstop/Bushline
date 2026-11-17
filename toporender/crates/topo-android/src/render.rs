//! The layer's state and what each of MapLibre's callbacks does with it.

use crate::adopt::adopt;
use crate::compositor::{Compositor, Target};
use crate::debug::{Timing, number};
use crate::host::{Device, FrameInfo};
use crate::source::{JniSource, Sink};
use crate::{Priority, log};
use anyhow::Result;
use ash::vk::{self, Handle};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Instant;
use topo_gpu::Gpu;
use topo_layer::{Camera, Layer, Options, Pack, Quad, State};
use topo_pack::Header;

/// Worker threads for the main pack and for the overview's fewer, larger tiles.
const WORKERS: [usize; 2] = [3, 2];
/// Screens this dense (device pixels per dp) draw close views without
/// multisampling: lines are smoothed in the shader, and fill and type edges
/// a third of a dp wide do not show. Closer than this many metres per pixel.
const SINGLE_SAMPLE_DENSITY: f32 = 2.5;
const SINGLE_SAMPLE_UPP: f64 = 4.0;

/// What the app set once, at creation.
#[derive(Clone, Copy)]
pub(crate) struct Settings {
    pub tile_bytes: usize,
    pub cell_bytes: usize,
    pub density: f32,
    pub sdk: u32,
    /// `debug.bushline.topo.direct`: no cell cache, for comparison (see `Options::direct`).
    pub direct: bool,
    /// `debug.bushline.topo.log`: a line of frame timings to logcat every second or so.
    pub log: bool,
    /// `debug.bushline.topo.gpu`: wait for the GPU after drawing cells and log how long each batch took.
    /// It stalls frames, so it is for measuring a cell's cost, not for pacing.
    pub gpu_time: bool,
}

/// One of the two packs: its header and the widest view it draws, metres per pixel.
type PackInfo = (Arc<Header>, f64);

/// Numbers for the app: see `TopoNative.stats`.
#[derive(Clone, Copy, Default)]
pub(crate) struct Stats {
    pub frames: u64,
    pub cells: u64,
    pub prepare_ms: f64,
    pub worst_prepare_ms: f64,
    pub quads: u32,
    pub missing: u32,
    pub tile_bytes: usize,
    pub cell_bytes: usize,
    pub overview: bool,
    pub too_wide: bool,
    pub failed: bool,
}

struct Live {
    gpu: Gpu,
    raw: ash::Device,
    layer: Option<Layer>,
    compositor: Option<Compositor>,
    /// The last `prepare`'s quads and the output size they were laid out for.
    quads: Vec<Quad>,
    size: [u32; 2],
}

/// The render thread's state; `prepare` holds it for a whole frame.
#[derive(Default)]
struct Inner {
    packs: [Option<PackInfo>; 2],
    /// Whether `live.layer` was built from `packs`.
    built: bool,
    live: Option<Live>,
}

/// What the app has asked for since the last frame. Its own lock, so the app's thread never waits on a frame.
#[derive(Default)]
struct Pending {
    packs: Option<[Option<PackInfo>; 2]>,
    /// The packs as last set, to change one slot of.
    current: [Option<PackInfo>; 2],
    retry: bool,
}

/// A lock that outlives a panic elsewhere: a frame that panicked has already stopped the layer
/// (`Shared::fail`), and the app's later calls must not abort the process over the poisoned lock.
fn lock<T>(mutex: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(std::sync::PoisonError::into_inner)
}

pub(crate) struct Shared {
    sink: Sink,
    settings: Settings,
    pub moving: AtomicBool,
    failed: AtomicBool,
    pub stats: Mutex<Stats>,
    timing: Mutex<Timing>,
    inner: Mutex<Inner>,
    pending: Mutex<Pending>,
}

// SAFETY: `Inner::live` holds the tile sources' channel ends, which are not
// `Sync`; it is only touched under the mutex, by whichever thread runs
// MapLibre's callbacks.
unsafe impl Send for Shared {}
unsafe impl Sync for Shared {}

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
fn output_size(frame: &FrameInfo) -> [u32; 2] {
    let quarter = (frame.prerotation / std::f32::consts::FRAC_PI_2).round() as i32;
    if quarter % 2 != 0 { [frame.framebuffer_height, frame.framebuffer_width] } else { [frame.framebuffer_width, frame.framebuffer_height] }
}

impl Shared {
    pub fn new(sink: Sink, settings: Settings) -> Shared {
        Shared {
            sink,
            settings,
            moving: AtomicBool::new(false),
            failed: AtomicBool::new(false),
            stats: Mutex::default(),
            timing: Mutex::default(),
            inner: Mutex::default(),
            pending: Mutex::default(),
        }
    }

    /// Stop drawing for good, and say why once.
    pub fn fail(&self, why: &str) {
        if !self.failed.swap(true, Ordering::Relaxed) {
            log(Priority::Error, why);
            lock(&self.stats).failed = true;
        }
    }

    pub fn set_pack(&self, slot: usize, pack: Option<PackInfo>) {
        let mut pending = lock(&self.pending);
        pending.current[slot] = pack;
        pending.packs = Some(pending.current.clone());
    }

    /// Ask again for tiles that could not be read, as when the network returns.
    pub fn retry(&self) {
        lock(&self.pending).retry = true;
    }

    pub fn initialize(&self, device: &Device) {
        let mut inner = lock(&self.inner);
        if inner.live.is_some() || self.failed.load(Ordering::Relaxed) {
            return;
        }
        // SAFETY: the handles are MapLibre's live instance and device, which outlive the layer.
        match unsafe { adopt(device, self.settings.sdk) } {
            Ok((gpu, raw)) => {
                let failed = Arc::new(Mutex::new(None::<String>));
                let seen = failed.clone();
                gpu.device.on_uncaptured_error(Arc::new(move |e: wgpu::Error| {
                    let mut first = lock(&seen);
                    if first.is_none() {
                        log(Priority::Error, &format!("GPU error: {e}"));
                        *first = Some(e.to_string());
                    }
                }));
                inner.live = Some(Live { gpu, raw, layer: None, compositor: None, quads: Vec::new(), size: [0, 0] });
                inner.built = false;
            }
            Err(e) => self.fail(&format!("cannot draw on MapLibre's device: {e:#}")),
        }
    }

    fn build(&self, packs: &[Option<PackInfo>; 2]) -> Option<Layer> {
        let (header, max_upp) = packs[0].clone()?;
        let s = &self.settings;
        let opts = Options {
            tile_bytes: s.tile_bytes,
            cell_bytes: s.cell_bytes,
            single_sample_upp: match number(c"debug.bushline.topo.single") {
                0 if s.density >= SINGLE_SAMPLE_DENSITY => SINGLE_SAMPLE_UPP,
                0 => 0.0,
                // For measurements: single-sampled closer than this many metres per pixel.
                upp => upp as f64,
            },
            seal: true,
            direct: s.direct,
            slice: number(c"debug.bushline.topo.slice") as u64 * 1000,
        };
        topo_gpu::renderer::SKIP.store(number(c"debug.bushline.topo.skip"), Ordering::Relaxed);
        let format = wgpu::TextureFormat::Rgba8Unorm;
        let pack = |slot: usize, header: Arc<Header>, max_upp: f64| Pack {
            source: Box::new(JniSource::new(&self.sink, slot as i32, header.clone(), WORKERS[slot])),
            header,
            max_upp,
        };
        let mut layer = Layer::new(format, pack(0, header, max_upp), opts);
        if let Some((header, max_upp)) = packs[1].clone() {
            layer.set_overview(format, pack(1, header, max_upp));
        }
        Some(layer)
    }

    /// Before MapLibre's render pass: draw the cells this frame owes.
    pub fn prepare(&self, frame: &FrameInfo) {
        if self.failed.load(Ordering::Relaxed) {
            return;
        }
        let t0 = Instant::now();
        let mut guard = lock(&self.inner);
        let inner = &mut *guard;
        let Some(live) = &mut inner.live else { return };
        live.quads.clear();
        let (packs, retry) = {
            let mut pending = lock(&self.pending);
            (pending.packs.take(), std::mem::take(&mut pending.retry))
        };
        if let Some(packs) = packs {
            inner.packs = packs;
            inner.built = false;
        }
        if !inner.built {
            inner.built = true;
            // MapLibre's last frame, submitted after anything of wgpu's, may still be sampling the old
            // layer's cells: wait for the whole device, not only wgpu's work. Rare (a pack arrives).
            // SAFETY: MapLibre's live device, on its render thread.
            unsafe {
                let _ = live.raw.device_wait_idle();
                if let Some(compositor) = &mut live.compositor {
                    compositor.clear();
                }
            }
            live.layer = None;
            live.gpu.device.poll(wgpu::PollType::wait_indefinitely()).ok();
            live.layer = self.build(&inner.packs);
        }
        let Some(layer) = &mut live.layer else { return };
        if retry {
            layer.retry();
        }
        let size = output_size(frame);
        let cam = Camera { mercator: camera(frame, size), size, zoom: frame.zoom, moving: self.moving.load(Ordering::Relaxed) };
        let out = layer.frame(&live.gpu, &cam);
        let cpu_ms = t0.elapsed().as_secs_f64() * 1e3;
        if self.settings.gpu_time && (out.rendered > 0 || out.work > 0) {
            let t = Instant::now();
            live.gpu.device.poll(wgpu::PollType::wait_indefinitely()).ok();
            log(
                Priority::Info,
                &format!(
                    "{} cell(s), work {}: cpu {:.1} ms, gpu {:.1} ms, moving {}",
                    out.rendered,
                    out.work,
                    cpu_ms,
                    t.elapsed().as_secs_f64() * 1e3,
                    cam.moving
                ),
            );
        } else if self.settings.log && cpu_ms > 8.0 {
            log(Priority::Info, &format!("slow frame: {cpu_ms:.1} ms, {} cell(s), missing {}, moving {}", out.rendered, out.missing, cam.moving));
        }
        let freed = layer.take_freed();
        if let Some(compositor) = &mut live.compositor {
            // SAFETY: freed textures left the screen frames ago.
            unsafe { compositor.forget(&freed) };
        }
        // Lets wgpu release what its finished submissions held.
        live.gpu.device.poll(wgpu::PollType::Poll).ok();
        let (tile_bytes, cell_bytes) = layer.held();
        live.size = size;
        live.quads = out.quads;
        let ms = t0.elapsed().as_secs_f64() * 1e3;
        {
            let mut s = lock(&self.stats);
            s.frames += 1;
            s.cells += out.rendered as u64;
            s.prepare_ms = ms;
            s.worst_prepare_ms = s.worst_prepare_ms.max(ms);
            s.quads = live.quads.len() as u32;
            s.missing = out.missing;
            (s.tile_bytes, s.cell_bytes) = (tile_bytes, cell_bytes);
            s.overview = out.overview;
            s.too_wide = out.state == State::TooWide;
        }
        drop(guard);
        if self.settings.log {
            let mut t = lock(&self.timing);
            t.frames += 1;
            t.cells += out.rendered;
            t.prepare_ms += ms;
            t.worst_prepare_ms = t.worst_prepare_ms.max(ms);
            let moving = self.moving.load(Ordering::Relaxed);
            if let Some(last) = t.last_moving.filter(|_| moving) {
                let gap = (t0 - last).as_secs_f64() * 1e3;
                t.moving_gaps += 1;
                t.long_gaps += (gap > 25.0) as u32;
                t.worst_gap_ms = t.worst_gap_ms.max(gap);
            }
            t.last_moving = moving.then_some(t0);
            let since = *t.since.get_or_insert(t0);
            let seconds = since.elapsed().as_secs_f64();
            if seconds >= 1.0 {
                log(
                    Priority::Info,
                    &format!(
                        "frames {} in {:.2} s, cells {}, prepare mean {:.2} worst {:.2} ms, place worst {:.2} ms, tiles {} MB, cells {} MB, moving gaps {} long {} worst {:.1} ms",
                        t.frames,
                        seconds,
                        t.cells,
                        t.prepare_ms / t.frames as f64,
                        t.worst_prepare_ms,
                        t.worst_render_ms,
                        tile_bytes >> 20,
                        cell_bytes >> 20,
                        t.moving_gaps,
                        t.long_gaps,
                        t.worst_gap_ms
                    ),
                );
                *t = Timing { last_moving: t.last_moving, ..Timing::default() };
            }
        }
        if out.more {
            self.sink.repaint();
        }
    }

    /// Inside MapLibre's render pass: place the cells.
    pub fn render(&self, frame: &FrameInfo) {
        if self.failed.load(Ordering::Relaxed) {
            return;
        }
        let t0 = Instant::now();
        let mut guard = lock(&self.inner);
        let Some(live) = &mut guard.live else { return };
        let Some(layer) = &live.layer else { return };
        if live.quads.is_empty() {
            return;
        }
        let pass = vk::RenderPass::from_raw(frame.render_pass);
        let result = (|| -> Result<()> {
            if live.compositor.is_none() {
                // SAFETY: MapLibre's device and the pass it is drawing.
                live.compositor = Some(unsafe { Compositor::new(&live.raw, pass)? });
            }
            let compositor = live.compositor.as_mut().expect("just made");
            let to = Target {
                cmd: vk::CommandBuffer::from_raw(frame.command_buffer),
                pass,
                size: live.size,
                framebuffer: [frame.framebuffer_width, frame.framebuffer_height],
                prerotation: frame.prerotation,
            };
            // SAFETY: MapLibre is recording this command buffer inside `pass`.
            unsafe { compositor.draw(layer, &live.quads, &to) }
        })();
        drop(guard);
        if self.settings.log {
            let mut t = lock(&self.timing);
            t.worst_render_ms = t.worst_render_ms.max(t0.elapsed().as_secs_f64() * 1e3);
        }
        if let Err(e) = result {
            self.fail(&format!("cannot place cells: {e:#}"));
        }
    }

    /// The layer is leaving the map (`lost`: with its device already gone).
    pub fn release(&self, lost: bool) {
        let Some(live) = lock(&self.inner).live.take() else { return };
        if lost {
            // Nothing can be freed on a device that no longer exists.
            std::mem::forget(live);
            return;
        }
        let Live { gpu, raw, layer, compositor, .. } = live;
        // SAFETY: MapLibre calls this on its render thread with its device alive; waiting first
        // means none of the layer's objects are still in a frame.
        unsafe {
            let _ = raw.device_wait_idle();
            if let Some(compositor) = compositor {
                compositor.destroy();
            }
        }
        drop(layer);
        gpu.device.poll(wgpu::PollType::wait_indefinitely()).ok();
        drop(gpu);
    }
}
