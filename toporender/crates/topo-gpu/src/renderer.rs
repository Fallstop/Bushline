//! The wgpu renderer: a plates pass (two targets, six ink plates) followed by
//! a composition pass that multiplies the plates into colour.

use crate::mesh::{CmdKind, LineInst, TileMesh, TriVertex};
use topo_core::geom::Pt;
use topo_core::scene::Scene;
use wgpu::util::DeviceExt;

pub(crate) const PLATE_FORMAT: wgpu::TextureFormat = wgpu::TextureFormat::Rgba8Unorm;
pub(crate) const SAMPLES: u32 = 4;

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
}

#[repr(C)]
#[derive(Clone, Copy, bytemuck::Pod, bytemuck::Zeroable)]
pub(crate) struct ViewUniform {
    row0: [f32; 4],
    row1: [f32; 4],
    px: [f32; 4],
    clip: [f32; 4],
    dashes: [[f32; 4]; 32],
}

struct Tint {
    quad: wgpu::Buffer,
    bind: wgpu::BindGroup,
}

/// One tile's buffers on the GPU.
pub struct GpuTile {
    origin: Pt,
    metres_per_mm: f64,
    verts: wgpu::Buffer,
    indices: wgpu::Buffer,
    lines: wgpu::Buffer,
    uniform: wgpu::Buffer,
    bind: wgpu::BindGroup,
    cmds: Vec<crate::mesh::Cmd>,
    dashes: Vec<[f32; 4]>,
    tints: Vec<Option<Tint>>,
    clip: [f32; 4],
}

/// Where the plates pass draws: multisampled storage and what it resolves to.
pub(crate) struct PlateTargets {
    pub msaa: [wgpu::TextureView; 2],
    pub resolved: [wgpu::TextureView; 2],
}

pub(crate) struct Targets {
    size: (u32, u32),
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
    // Indexed by blend: 0 overprint, 1 knock-out, 2 erase.
    pub(crate) tri: [wgpu::RenderPipeline; 3],
    pub(crate) line: [wgpu::RenderPipeline; 3],
    pub(crate) tint: [wgpu::RenderPipeline; 2],
    pub(crate) compose: wgpu::RenderPipeline,
    /// Repeating, mip-mapped: for pattern tiles.
    pub(crate) sampler: wgpu::Sampler,
    /// Clamped: a tint raster must not wrap round at its edges.
    pub(crate) tint_sampler: wgpu::Sampler,
    pub(crate) ramps: wgpu::TextureView,
    pub(crate) targets: Option<Targets>,
}

impl Renderer {
    /// Upload one tile. `scene` supplies the tint rasters the mesh refers to.
    pub fn upload(&self, gpu: &Gpu, mesh: &TileMesh, scene: &Scene) -> GpuTile {
        let d = &gpu.device;
        // wgpu rejects empty buffers, so pad to one element.
        let buf = |label: &str, bytes: &[u8], usage: wgpu::BufferUsages, min: usize| {
            let padded;
            let contents = if bytes.is_empty() {
                padded = vec![0u8; min];
                &padded[..]
            } else {
                bytes
            };
            d.create_buffer_init(&wgpu::util::BufferInitDescriptor { label: Some(label), contents, usage })
        };
        let uniform = d.create_buffer(&wgpu::BufferDescriptor {
            label: Some("view"),
            size: size_of::<ViewUniform>() as u64,
            usage: wgpu::BufferUsages::UNIFORM | wgpu::BufferUsages::COPY_DST,
            mapped_at_creation: false,
        });
        let bind = d.create_bind_group(&wgpu::BindGroupDescriptor {
            label: Some("view"),
            layout: &self.view_layout,
            entries: &[wgpu::BindGroupEntry { binding: 0, resource: uniform.as_entire_binding() }],
        });
        let mut tints: Vec<Option<Tint>> = Vec::new();
        for r in &scene.rasters {
            let size = wgpu::Extent3d { width: r.width, height: r.height, depth_or_array_layers: 1 };
            let desc = wgpu::TextureDescriptor {
                label: Some("tint"),
                size,
                mip_level_count: 1,
                sample_count: 1,
                dimension: wgpu::TextureDimension::D2,
                format: wgpu::TextureFormat::R8Unorm,
                usage: wgpu::TextureUsages::TEXTURE_BINDING | wgpu::TextureUsages::COPY_DST,
                view_formats: &[],
            };
            let view = d.create_texture_with_data(&gpu.queue, &desc, wgpu::util::TextureDataOrder::LayerMajor, &r.data).create_view(&Default::default());
            let bind = d.create_bind_group(&wgpu::BindGroupDescriptor {
                label: Some("tint"),
                layout: &self.tint_layout,
                entries: &[
                    wgpu::BindGroupEntry { binding: 0, resource: wgpu::BindingResource::TextureView(&view) },
                    wgpu::BindGroupEntry { binding: 1, resource: wgpu::BindingResource::Sampler(&self.tint_sampler) },
                ],
            });
            let (x0, y1) = ((r.origin.x - mesh.origin.x) as f32, (r.origin.y - mesh.origin.y) as f32);
            let (x1, y0) = (x0 + (r.width as f64 * r.pixel) as f32, y1 - (r.height as f64 * r.pixel) as f32);
            let ink = (r.plate as u32) << 8;
            let v = |pos, uv| TriVertex { pos, uv, ink };
            let quad = [
                v([x0, y1], [0.0, 0.0]),
                v([x1, y1], [1.0, 0.0]),
                v([x0, y0], [0.0, 1.0]),
                v([x0, y0], [0.0, 1.0]),
                v([x1, y1], [1.0, 0.0]),
                v([x1, y0], [1.0, 1.0]),
            ];
            tints.push(Some(Tint { quad: buf("tint quad", bytemuck::cast_slice(&quad), wgpu::BufferUsages::VERTEX, 0), bind }));
        }
        GpuTile {
            origin: mesh.origin,
            metres_per_mm: scene.metres_per_mm,
            verts: buf("verts", bytemuck::cast_slice(&mesh.verts), wgpu::BufferUsages::VERTEX, size_of::<TriVertex>()),
            indices: buf("indices", bytemuck::cast_slice(&mesh.indices), wgpu::BufferUsages::INDEX, 4),
            lines: buf("lines", bytemuck::cast_slice(&mesh.lines), wgpu::BufferUsages::VERTEX, size_of::<LineInst>()),
            uniform,
            bind,
            cmds: mesh.cmds.clone(),
            dashes: mesh.dashes.clone(),
            tints,
            clip: mesh.clip,
        }
    }

    fn targets(&mut self, gpu: &Gpu, w: u32, h: u32) {
        if self.targets.as_ref().is_some_and(|t| t.size == (w, h)) {
            return;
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
        let msaa = [0, 1].map(|_| make(SAMPLES, wgpu::TextureUsages::RENDER_ATTACHMENT));
        let resolved = [0, 1].map(|_| make(1, wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::TEXTURE_BINDING));
        let entry = |binding, view| wgpu::BindGroupEntry { binding, resource: wgpu::BindingResource::TextureView(view) };
        let compose_bind = gpu.device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: Some("compose"),
            layout: &self.compose_layout,
            entries: &[entry(0, &resolved[0]), entry(1, &resolved[1]), entry(2, &self.ramps)],
        });
        self.targets = Some(Targets { size: (w, h), plates: PlateTargets { msaa, resolved }, compose_bind });
    }

    /// Point each tile's uniforms at a view. `upp` is ground metres per pixel on each axis.
    pub(crate) fn aim(&self, gpu: &Gpu, tiles: &[&GpuTile], origin: Pt, upp: [f64; 2], size: [u32; 2]) {
        for tile in tiles {
            // Tile-local metres -> clip space, in f64 before narrowing.
            let (sx, sy) = (2.0 / (upp[0] * size[0] as f64), 2.0 / (upp[1] * size[1] as f64));
            let mut u = ViewUniform {
                row0: [sx as f32, 0.0, ((tile.origin.x - origin.x) * sx - 1.0) as f32, 0.0],
                row1: [0.0, sy as f32, (1.0 - (origin.y - tile.origin.y) * sy) as f32, 0.0],
                px: [size[0] as f32, size[1] as f32, (tile.metres_per_mm / upp[0]) as f32, 0.0],
                clip: tile.clip,
                dashes: [[0.0; 4]; 32],
            };
            for (slot, dash) in u.dashes.iter_mut().zip(&tile.dashes) {
                *slot = *dash;
            }
            gpu.queue.write_buffer(&tile.uniform, 0, bytemuck::bytes_of(&u));
        }
    }

    /// The plates pass: print every tile's marks onto the ink plates.
    pub(crate) fn plates_pass(&self, enc: &mut wgpu::CommandEncoder, tiles: &[&GpuTile], targets: &PlateTargets) {
        let attach = |i: usize| {
            Some(wgpu::RenderPassColorAttachment {
                view: &targets.msaa[i],
                depth_slice: None,
                resolve_target: Some(&targets.resolved[i]),
                // Multisampled storage is only needed until the resolve.
                ops: wgpu::Operations { load: wgpu::LoadOp::Clear(wgpu::Color::TRANSPARENT), store: wgpu::StoreOp::Discard },
            })
        };
        let mut pass =
            enc.begin_render_pass(&wgpu::RenderPassDescriptor { label: Some("plates"), color_attachments: &[attach(0), attach(1)], ..Default::default() });
        for tile in tiles {
            pass.set_bind_group(0, &tile.bind, &[]);
            for cmd in &tile.cmds {
                let k = cmd.mode as usize;
                match cmd.kind {
                    CmdKind::Tris => {
                        pass.set_pipeline(&self.tri[k]);
                        pass.set_bind_group(1, &self.patterns, &[]);
                        pass.set_vertex_buffer(0, tile.verts.slice(..));
                        pass.set_index_buffer(tile.indices.slice(..), wgpu::IndexFormat::Uint32);
                        pass.draw_indexed(cmd.start..cmd.start + cmd.count, 0, 0..1);
                    }
                    CmdKind::Lines => {
                        pass.set_pipeline(&self.line[k]);
                        pass.set_vertex_buffer(0, tile.lines.slice(..));
                        pass.draw(0..4, cmd.start..cmd.start + cmd.count);
                    }
                    CmdKind::Raster(r) => {
                        let Some(Some(tint)) = tile.tints.get(r as usize) else { continue };
                        pass.set_pipeline(&self.tint[k.min(1)]);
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
        self.targets(gpu, view.width, view.height);
        let t = self.targets.as_ref().expect("targets");
        self.aim(gpu, tiles, view.origin, [view.units_per_px; 2], [view.width, view.height]);
        let mut enc = gpu.device.create_command_encoder(&Default::default());
        self.plates_pass(&mut enc, tiles, &t.plates);
        {
            let attach = Some(wgpu::RenderPassColorAttachment {
                view: target,
                depth_slice: None,
                resolve_target: None,
                ops: wgpu::Operations { load: wgpu::LoadOp::Clear(wgpu::Color::WHITE), store: wgpu::StoreOp::Store },
            });
            let mut pass = enc.begin_render_pass(&wgpu::RenderPassDescriptor { label: Some("compose"), color_attachments: &[attach], ..Default::default() });
            pass.set_pipeline(&self.compose);
            pass.set_bind_group(0, &t.compose_bind, &[]);
            pass.draw(0..3, 0..1);
        }
        gpu.queue.submit([enc.finish()]);
    }
}
