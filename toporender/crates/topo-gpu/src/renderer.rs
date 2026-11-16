//! The wgpu renderer: a plates pass (two targets, six ink plates) followed by
//! a composition pass that multiplies the plates into colour.

use crate::mesh::CmdKind;
use topo_core::geom::Pt;

pub(crate) const PLATE_FORMAT: wgpu::TextureFormat = wgpu::TextureFormat::Rgba8Unorm;
/// Samples per plate pixel by default, and always for baked patterns.
pub const SAMPLES: u32 = 4;

/// Profiling switches: bit 0 skips lines, bit 1 triangles, bit 2 the relief,
/// bit 3 the composition pass. Zero in normal use.
pub static SKIP: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);

pub struct Gpu {
    pub device: wgpu::Device,
    pub queue: wgpu::Queue,
}

/// What to draw: `origin` is the ground position of the output's top-left
/// corner, `units_per_px` the ground metres one output pixel covers.
#[derive(Clone, Copy, Debug)]
pub struct View {
    pub origin: Pt,
    pub units_per_px: f64,
    pub width: u32,
    pub height: u32,
    /// Resolution of the ink plates relative to the output: 1 for full
    /// quality, less while the map is moving on a slow device.
    pub scale: f32,
}

/// How ground maps to output pixels near one point (`at`): with `d = ground - at`,
/// pixel `i` is `px[i] + m[i]·d + (q[i][0] dx² + 2 q[i][1] dx dy + q[i][2] dy²) / 2`,
/// x to the right and y down. Any smooth map projection works: second order
/// is exact to well under a pixel across a tile.
#[derive(Clone, Copy, Debug, Default)]
pub struct Placement {
    pub m: [[f64; 2]; 2],
    pub px: [f64; 2],
    pub q: [[f64; 3]; 2],
}

impl View {
    /// This view's (exactly affine) mapping, around `at`.
    pub fn placement(&self, at: Pt) -> Placement {
        let k = 1.0 / self.units_per_px;
        Placement { m: [[k, 0.0], [0.0, -k]], px: [(at.x - self.origin.x) * k, (self.origin.y - at.y) * k], q: [[0.0; 3]; 2] }
    }
}

#[repr(C)]
#[derive(Clone, Copy, bytemuck::Pod, bytemuck::Zeroable)]
pub(crate) struct ViewUniform {
    row0: [f32; 4],
    row1: [f32; 4],
    px: [f32; 4],
    clip: [f32; 4],
    quad_x: [f32; 4],
    quad_y: [f32; 4],
    quant: [f32; 4],
    patterns: [[f32; 4]; MAX_PATTERNS],
    dashes: [[f32; 4]; 32],
}

/// Patterns a style may use; any beyond these are left blank.
pub(crate) const MAX_PATTERNS: usize = 32;

pub(crate) struct Tint {
    pub(crate) quad: wgpu::Buffer,
    pub(crate) bind: wgpu::BindGroup,
}

/// One tile's buffers on the GPU.
pub struct GpuTile {
    pub(crate) origin: Pt,
    pub(crate) metres_per_mm: f64,
    pub(crate) verts: wgpu::Buffer,
    pub(crate) indices: wgpu::Buffer,
    pub(crate) lines: wgpu::Buffer,
    pub(crate) uniform: wgpu::Buffer,
    pub(crate) bind: wgpu::BindGroup,
    pub(crate) cmds: Vec<crate::mesh::Cmd>,
    pub(crate) dashes: Vec<[f32; 4]>,
    pub(crate) tints: Vec<Option<Tint>>,
    pub(crate) clip: [f32; 4],
    pub(crate) quant: [f32; 3],
    /// Per pattern: its phase at the tile origin and repeats per tile-local metre.
    pub(crate) patterns: [[f32; 4]; MAX_PATTERNS],
    /// The clip box as two triangles, marking where the tile is drawn at all.
    pub(crate) paper: wgpu::Buffer,
    /// Bytes of GPU memory this tile holds, for cache budgets.
    pub bytes: usize,
}

/// Where the plates pass draws: multisampled storage, if any, and what it resolves to.
pub(crate) struct PlateTargets {
    pub msaa: Option<[wgpu::TextureView; 2]>,
    pub resolved: [wgpu::TextureView; 2],
}

pub(crate) struct Targets {
    /// Width, height and samples per pixel.
    size: (u32, u32, u32),
    plates: PlateTargets,
    compose_bind: wgpu::BindGroup,
}

pub struct Renderer {
    pub(crate) view_layout: wgpu::BindGroupLayout,
    pub(crate) pattern_layout: wgpu::BindGroupLayout,
    /// Pattern tiles, or a blank placeholder until `set_patterns` runs.
    pub(crate) patterns: wgpu::BindGroup,
    pub(crate) tint_layout: wgpu::BindGroupLayout,
    pub(crate) compose_layout: wgpu::BindGroupLayout,
    /// Plates-pass pipelines by sample count; `SAMPLES` always, others once
    /// `prepare_samples` builds them.
    pub(crate) sets: Vec<crate::setup::PlateSet>,
    /// Samples per plate pixel to draw with, when that set is built (see
    /// `prepare_samples`); otherwise `SAMPLES`. Lines are anti-aliased in
    /// the shader either way; only triangle edges need multisampling, and
    /// on a dense enough screen they barely show without it.
    pub samples: u32,
    pub(crate) layouts: crate::setup::Layouts,
    /// Opaque, and premultiplied with paper alpha (see `transparent`).
    pub(crate) compose: [wgpu::RenderPipeline; 2],
    /// Leave the output transparent where no tile is drawn, instead of white
    /// paper, so the map can sit between layers of another one.
    pub transparent: bool,
    /// Repeating, mip-mapped: for pattern tiles.
    pub(crate) sampler: wgpu::Sampler,
    /// Clamped: a tint raster must not wrap round at its edges.
    pub(crate) tint_sampler: wgpu::Sampler,
    pub(crate) ramps: wgpu::TextureView,
    /// The repeat of each baked pattern, paper mm.
    pub(crate) pattern_tiles: Vec<[f64; 2]>,
    /// Plate targets by size; a couple are kept so switching scale does not reallocate.
    pub(crate) targets: Vec<Targets>,
}

impl Renderer {
    /// Index of the plate targets of this size and sample count, creating them if needed.
    fn targets(&mut self, gpu: &Gpu, w: u32, h: u32, samples: u32) -> usize {
        if let Some(i) = self.targets.iter().position(|t| t.size == (w, h, samples)) {
            return i;
        }
        if self.targets.len() >= 3 {
            self.targets.remove(0);
        }
        let make = |samples: u32, usage| {
            let size = wgpu::Extent3d { width: w, height: h, depth_or_array_layers: 1 };
            let desc = wgpu::TextureDescriptor {
                label: Some("plates"),
                size,
                mip_level_count: 1,
                sample_count: samples,
                dimension: wgpu::TextureDimension::D2,
                format: PLATE_FORMAT,
                usage,
                view_formats: &[],
            };
            gpu.device.create_texture(&desc).create_view(&Default::default())
        };
        let msaa = (samples > 1).then(|| [0, 1].map(|_| make(samples, wgpu::TextureUsages::RENDER_ATTACHMENT)));
        let resolved = [0, 1].map(|_| make(1, wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::TEXTURE_BINDING));
        let entry = |binding, view| wgpu::BindGroupEntry { binding, resource: wgpu::BindingResource::TextureView(view) };
        let compose_bind = gpu.device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: Some("compose"),
            layout: &self.compose_layout,
            entries: &[
                entry(0, &resolved[0]),
                entry(1, &resolved[1]),
                entry(2, &self.ramps),
                wgpu::BindGroupEntry { binding: 3, resource: wgpu::BindingResource::Sampler(&self.tint_sampler) },
            ],
        });
        self.targets.push(Targets { size: (w, h, samples), plates: PlateTargets { msaa, resolved }, compose_bind });
        self.targets.len() - 1
    }

    /// Point each tile's uniforms at the output (`size` pixels), drawn onto
    /// plates of `plates` pixels.
    pub(crate) fn aim(&self, gpu: &Gpu, tiles: &[&GpuTile], place: &dyn Fn(Pt) -> Placement, size: [u32; 2], plates: [u32; 2]) {
        let (w, h) = (size[0] as f64, size[1] as f64);
        for tile in tiles {
            // Placed at the tile's centre, where an approximate mapping is best.
            let c = Pt::new(tile.origin.x + (tile.clip[0] + tile.clip[2]) as f64 / 2.0, tile.origin.y + (tile.clip[1] + tile.clip[3]) as f64 / 2.0);
            let Placement { m, px, q } = place(c);
            let o = [
                px[0] + m[0][0] * (tile.origin.x - c.x) + m[0][1] * (tile.origin.y - c.y),
                px[1] + m[1][0] * (tile.origin.x - c.x) + m[1][1] * (tile.origin.y - c.y),
            ];
            // Output pixels per ground metre along x; a conformal mapping has no other.
            let k = m[0][0].hypot(m[1][0]);
            // Tile-local metres -> clip space, in f64 before narrowing.
            let mut u = ViewUniform {
                row0: [(2.0 * m[0][0] / w) as f32, (2.0 * m[0][1] / w) as f32, (2.0 * o[0] / w - 1.0) as f32, 0.0],
                row1: [(-2.0 * m[1][0] / h) as f32, (-2.0 * m[1][1] / h) as f32, (1.0 - 2.0 * o[1] / h) as f32, 0.0],
                px: [plates[0] as f32, plates[1] as f32, (tile.metres_per_mm * k * plates[0] as f64 / w) as f32, 0.0],
                clip: tile.clip,
                quad_x: [(2.0 * q[0][0] / w) as f32, (2.0 * q[0][1] / w) as f32, (2.0 * q[0][2] / w) as f32, (c.x - tile.origin.x) as f32],
                quad_y: [(-2.0 * q[1][0] / h) as f32, (-2.0 * q[1][1] / h) as f32, (-2.0 * q[1][2] / h) as f32, (c.y - tile.origin.y) as f32],
                quant: [tile.quant[0], tile.quant[1], tile.quant[2], 0.0],
                patterns: tile.patterns,
                dashes: [[0.0; 4]; 32],
            };
            for (slot, dash) in u.dashes.iter_mut().zip(&tile.dashes) {
                *slot = *dash;
            }
            gpu.queue.write_buffer(&tile.uniform, 0, bytemuck::bytes_of(&u));
        }
    }

    /// The set of plates pipelines for `samples` per pixel, if built.
    pub(crate) fn set(&self, samples: u32) -> Option<&crate::setup::PlateSet> {
        self.sets.iter().find(|s| s.samples == samples)
    }

    /// Build the plates pipelines for `samples` per pixel (1 or `SAMPLES`),
    /// so that `samples` takes effect. Costs as much again as the
    /// pipelines `new` builds: a host does it when the map is idle.
    pub fn prepare_samples(&mut self, gpu: &Gpu, samples: u32) {
        if self.set(samples).is_none() {
            let set = crate::setup::PlateSet::new(&gpu.device, &self.layouts, samples);
            self.sets.push(set);
        }
    }

    /// Whether drawing with `samples` per pixel needs `prepare_samples` first.
    pub fn needs_samples(&self, samples: u32) -> bool {
        self.set(samples).is_none()
    }

    /// The plates pass: print every tile's marks onto the ink plates, with
    /// the pipelines of `set` (whose sample count the targets must have).
    pub(crate) fn plates_pass(&self, enc: &mut wgpu::CommandEncoder, tiles: &[&GpuTile], targets: &PlateTargets, set: &crate::setup::PlateSet) {
        let attach = |i: usize| {
            let load = wgpu::LoadOp::Clear(wgpu::Color::TRANSPARENT);
            Some(match &targets.msaa {
                Some(msaa) => wgpu::RenderPassColorAttachment {
                    view: &msaa[i],
                    depth_slice: None,
                    resolve_target: Some(&targets.resolved[i]),
                    // Multisampled storage is only needed until the resolve.
                    ops: wgpu::Operations { load, store: wgpu::StoreOp::Discard },
                },
                None => wgpu::RenderPassColorAttachment {
                    view: &targets.resolved[i],
                    depth_slice: None,
                    resolve_target: None,
                    ops: wgpu::Operations { load, store: wgpu::StoreOp::Store },
                },
            })
        };
        let mut pass =
            enc.begin_render_pass(&wgpu::RenderPassDescriptor { label: Some("plates"), color_attachments: &[attach(0), attach(1)], ..Default::default() });
        for tile in tiles {
            pass.set_bind_group(0, &tile.bind, &[]);
            if self.transparent {
                pass.set_pipeline(&set.paper);
                pass.set_vertex_buffer(0, tile.paper.slice(..));
                pass.draw(0..6, 0..1);
            }
            let skip = SKIP.load(std::sync::atomic::Ordering::Relaxed);
            for cmd in &tile.cmds {
                let k = cmd.mode as usize;
                let bit = match cmd.kind {
                    CmdKind::Lines => 1,
                    CmdKind::Tris | CmdKind::Patterns => 2,
                    CmdKind::Raster(_) => 4,
                };
                if skip & bit != 0 {
                    continue;
                }
                match cmd.kind {
                    CmdKind::Tris | CmdKind::Patterns => {
                        if cmd.kind == CmdKind::Patterns {
                            pass.set_pipeline(&set.pattern[k.min(1)]);
                            pass.set_bind_group(1, &self.patterns, &[]);
                        } else {
                            pass.set_pipeline(&set.tri[k]);
                        }
                        pass.set_vertex_buffer(0, tile.verts.slice(..));
                        pass.set_index_buffer(tile.indices.slice(..), wgpu::IndexFormat::Uint32);
                        pass.draw_indexed(cmd.start..cmd.start + cmd.count, 0, 0..1);
                    }
                    CmdKind::Lines => {
                        pass.set_pipeline(&set.line[k]);
                        pass.set_vertex_buffer(0, tile.lines.slice(..));
                        pass.draw(0..4, cmd.start..cmd.start + cmd.count);
                    }
                    CmdKind::Raster(r) => {
                        let Some(Some(tint)) = tile.tints.get(r as usize) else { continue };
                        pass.set_pipeline(&set.tint[k.min(1)]);
                        pass.set_bind_group(2, &tint.bind, &[]);
                        pass.set_vertex_buffer(0, tint.quad.slice(..));
                        pass.draw(0..6, 0..1);
                    }
                }
            }
        }
    }

    /// Draw `tiles` as seen through `view` into `target`.
    pub fn render(&mut self, gpu: &Gpu, view: &View, tiles: &[&GpuTile], target: &wgpu::TextureView) {
        self.render_placed(gpu, [view.width, view.height], view.scale, &|at| view.placement(at), tiles, target);
    }

    /// Draw `tiles` into a `size` pixel `target`, each placed by `place`
    /// (which may be a different map projection). `scale` is the plate
    /// resolution relative to the output (see `View::scale`).
    pub fn render_placed(&mut self, gpu: &Gpu, size: [u32; 2], scale: f32, place: &dyn Fn(Pt) -> Placement, tiles: &[&GpuTile], target: &wgpu::TextureView) {
        let scale = scale.clamp(0.25, 1.0) as f64;
        let (pw, ph) = (((size[0] as f64 * scale).ceil() as u32).max(1), ((size[1] as f64 * scale).ceil() as u32).max(1));
        let samples = if self.set(self.samples).is_some() { self.samples } else { SAMPLES };
        let i = self.targets(gpu, pw, ph, samples);
        let t = &self.targets[i];
        // The plates cover the same ground with fewer, larger pixels.
        self.aim(gpu, tiles, place, size, [pw, ph]);
        let mut enc = gpu.device.create_command_encoder(&Default::default());
        self.plates_pass(&mut enc, tiles, &t.plates, self.set(samples).expect("the default set is always built"));
        {
            let attach = Some(wgpu::RenderPassColorAttachment {
                view: target,
                depth_slice: None,
                resolve_target: None,
                ops: wgpu::Operations {
                    load: wgpu::LoadOp::Clear(if self.transparent { wgpu::Color::TRANSPARENT } else { wgpu::Color::WHITE }),
                    store: wgpu::StoreOp::Store,
                },
            });
            let mut pass = enc.begin_render_pass(&wgpu::RenderPassDescriptor { label: Some("compose"), color_attachments: &[attach], ..Default::default() });
            if SKIP.load(std::sync::atomic::Ordering::Relaxed) & 8 == 0 {
                pass.set_pipeline(&self.compose[self.transparent as usize]);
                pass.set_bind_group(0, &t.compose_bind, &[]);
                pass.draw(0..3, 0..1);
            }
        }
        gpu.queue.submit([enc.finish()]);
    }
}
