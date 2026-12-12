//! Getting a tile onto the GPU: all at once, or a slice per frame so that a
//! large tile does not stall the frame it arrives in.

use crate::buffers::QuadVertex;
use crate::indices::{IndexWindow, ShortIndices};
use crate::mesh::{LineInst, TileMesh, TriVertex};
use crate::renderer::{Gpu, GpuTile, MAX_PATTERNS, Renderer, Tint, ViewUniform};
use std::borrow::Cow;
use std::num::NonZeroU64;
use topo_core::scene::{RasterLayer, Scene};
use wgpu::util::DeviceExt;

/// Where an upload's arrays come from: the mesh itself, or bytes held
/// elsewhere (in a browser, the buffer a worker posted), which then go
/// straight into the GPU's staging memory with no copy in between.
///
/// Parts are numbered: 0 vertices, 1 indices, 2 line instances, then the
/// samples of each raster in turn.
pub trait TileBytes: Send {
    /// With no windows, indices are u32. Otherwise part 1 holds u16s
    /// padded to 4 bytes, relative to each window's base vertex.
    fn index_windows(&self) -> &[IndexWindow] {
        &[]
    }
    /// Mesh bounds when serialising a worker result.
    fn bounds(&self) -> Option<&crate::DrawBounds> {
        None
    }
    /// Move the worker-computed bounds into the tile cache.
    fn take_bounds(&mut self) -> Option<crate::DrawBounds> {
        None
    }
    /// A complete part for texture writes or serialization. Native buffers
    /// are already in Rust memory and can lend the slice directly.
    fn bytes(&self, part: usize) -> Cow<'_, [u8]> {
        let mut bytes = vec![0; self.len(part)];
        self.copy(part, 0, wgpu::WriteOnly::from(&mut bytes[..]));
        Cow::Owned(bytes)
    }
    /// Bytes in `part`.
    fn len(&self, part: usize) -> usize;
    /// Copy `dst.len()` bytes of `part`, starting `offset` bytes in.
    fn copy(&self, part: usize, offset: usize, dst: wgpu::WriteOnly<'_, [u8]>);
}

/// A mesh's own arrays, borrowed or moved into the upload queue.
struct Buffers<'a> {
    verts: Cow<'a, [TriVertex]>,
    indices: Cow<'a, [u32]>,
    lines: Cow<'a, [LineInst]>,
    rasters: Cow<'a, [RasterLayer]>,
    short: ShortIndices,
    bounds: Option<crate::DrawBounds>,
}

impl Buffers<'_> {
    fn part(&self, part: usize) -> &[u8] {
        match part {
            0 => bytemuck::cast_slice(&self.verts),
            1 => self.short.bytes(&self.indices),
            2 => bytemuck::cast_slice(&self.lines),
            r => &self.rasters[r - 3].data,
        }
    }
}

impl TileBytes for Buffers<'_> {
    fn index_windows(&self) -> &[IndexWindow] {
        &self.short.windows
    }
    fn bounds(&self) -> Option<&crate::DrawBounds> {
        self.bounds.as_ref()
    }
    fn take_bounds(&mut self) -> Option<crate::DrawBounds> {
        self.bounds.take()
    }
    fn bytes(&self, part: usize) -> Cow<'_, [u8]> {
        Cow::Borrowed(self.part(part))
    }
    fn len(&self, part: usize) -> usize {
        self.part(part).len()
    }
    fn copy(&self, part: usize, offset: usize, mut dst: wgpu::WriteOnly<'_, [u8]>) {
        let n = dst.len();
        dst.copy_from_slice(&self.part(part)[offset..offset + n]);
    }
}

impl TileMesh {
    /// Move the arrays out for a sliced upload, leaving the metadata in
    /// place. Do the conversion on the worker, before queueing a tile.
    pub fn take_buffers(&mut self, rasters: &mut [RasterLayer]) -> Box<dyn TileBytes> {
        use std::mem::take;
        let bounds = crate::DrawBounds::new(self);
        let mut indices = take(&mut self.indices);
        let short = ShortIndices::new(&indices);
        if !short.windows.is_empty() {
            indices = Vec::new();
        }
        let samples: Vec<_> = rasters
            .iter_mut()
            .map(|r| {
                let data = take(&mut r.data);
                RasterLayer { data, ..r.clone() }
            })
            .collect();
        Box::new(Buffers {
            verts: Cow::Owned(take(&mut self.verts)),
            indices: Cow::Owned(indices),
            lines: Cow::Owned(take(&mut self.lines)),
            rasters: Cow::Owned(samples),
            short,
            bounds,
        })
    }
}

/// A tile part-way to the GPU (see `Renderer::begin_upload`).
pub struct PendingTile {
    tile: GpuTile,
    textures: Vec<wgpu::Texture>,
    source: Box<dyn TileBytes>,
    progress: Progress,
}

/// The part being written and the bytes of it done.
#[derive(Default)]
struct Progress {
    part: usize,
    done: usize,
}

impl PendingTile {
    /// Write about `budget` more bytes (at least one slice; a raster goes
    /// whole) and return how many. The writes reach the GPU with the next
    /// submission.
    pub fn advance(&mut self, gpu: &Gpu, budget: usize) -> usize {
        write(gpu, &self.tile, &self.textures, &*self.source, &mut self.progress, budget)
    }

    pub fn is_done(&self) -> bool {
        self.progress.part >= 3 + self.textures.len()
    }

    /// GPU memory the tile will hold.
    pub fn bytes(&self) -> usize {
        self.tile.bytes
    }

    /// The finished tile. Call once `is_done`.
    pub fn finish(self) -> GpuTile {
        debug_assert!(self.is_done());
        self.tile
    }
}

/// Smallest slice worth a write call.
const MIN_SLICE: usize = 64 << 10;

fn write(gpu: &Gpu, tile: &GpuTile, textures: &[wgpu::Texture], source: &dyn TileBytes, at: &mut Progress, budget: usize) -> usize {
    let mut spent = 0;
    while spent < budget && at.part < 3 + textures.len() {
        let len = source.len(at.part);
        if let Some(texture) = at.part.checked_sub(3).map(|r| &textures[r]) {
            let samples = source.bytes(at.part);
            let layout = wgpu::TexelCopyBufferLayout { offset: 0, bytes_per_row: Some(texture.width()), rows_per_image: None };
            gpu.queue.write_texture(texture.as_image_copy(), &samples, layout, texture.size());
            (spent, at.part) = (spent + len, at.part + 1);
            continue;
        }
        let buffer = [&tile.verts, &tile.indices, &tile.lines][at.part];
        // Whole elements are 4-byte multiples, as buffer writes require.
        let n = (budget - spent).max(MIN_SLICE).min(len - at.done) & !3;
        if let Some(mut view) = NonZeroU64::new(n as u64).and_then(|size| gpu.queue.write_buffer_with(buffer, at.done as u64, size)) {
            source.copy(at.part, at.done, view.slice(..));
        }
        (spent, at.done) = (spent + n, at.done + n);
        if at.done >= len {
            (at.part, at.done) = (at.part + 1, 0);
        }
    }
    spent
}

impl Renderer {
    /// Upload one tile. `scene` supplies the tint rasters the mesh refers to.
    pub fn upload(&self, gpu: &Gpu, mesh: &TileMesh, scene: &Scene) -> GpuTile {
        let source = Buffers {
            verts: Cow::Borrowed(&mesh.verts),
            indices: Cow::Borrowed(&mesh.indices),
            lines: Cow::Borrowed(&mesh.lines),
            rasters: Cow::Borrowed(&scene.rasters),
            short: ShortIndices::new(&mesh.indices),
            bounds: None,
        };
        let (tile, textures) = self.allocate(gpu, mesh, scene, &source);
        write(gpu, &tile, &textures, &source, &mut Progress::default(), usize::MAX);
        tile
    }

    /// Start uploading a tile a slice at a time (`PendingTile::advance`).
    pub fn begin_upload(&self, gpu: &Gpu, mut mesh: TileMesh, mut scene: Scene) -> PendingTile {
        let source = mesh.take_buffers(&mut scene.rasters);
        self.begin_upload_from(gpu, &mesh, &scene, source)
    }

    /// `begin_upload` with the arrays coming from `source`: `mesh` and
    /// `scene` supply everything else (their arrays and samples may be empty).
    pub fn begin_upload_from(&self, gpu: &Gpu, mesh: &TileMesh, scene: &Scene, mut source: Box<dyn TileBytes>) -> PendingTile {
        let (mut tile, textures) = self.allocate(gpu, mesh, scene, &*source);
        tile.bounds = source.take_bounds();
        PendingTile { tile, textures, source, progress: Progress::default() }
    }

    /// A tile's buffers and textures, sized for `source` but not yet filled.
    fn allocate(&self, gpu: &Gpu, mesh: &TileMesh, scene: &Scene, source: &dyn TileBytes) -> (GpuTile, Vec<wgpu::Texture>) {
        let d = &gpu.device;
        // wgpu rejects empty buffers, so pad to one element.
        let empty = |label: &str, len: usize, usage: wgpu::BufferUsages, min: usize| {
            let size = len.max(min).next_multiple_of(wgpu::COPY_BUFFER_ALIGNMENT as usize) as u64;
            d.create_buffer(&wgpu::BufferDescriptor { label: Some(label), size, usage: usage | wgpu::BufferUsages::COPY_DST, mapped_at_creation: false })
        };
        let small = |label: &str, contents: &[u8]| {
            d.create_buffer_init(&wgpu::util::BufferInitDescriptor { label: Some(label), contents, usage: wgpu::BufferUsages::VERTEX })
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
        let mut tints = Vec::new();
        let mut textures = Vec::new();
        for r in &scene.rasters {
            let texture = d.create_texture(&wgpu::TextureDescriptor {
                label: Some("tint"),
                size: wgpu::Extent3d { width: r.width, height: r.height, depth_or_array_layers: 1 },
                mip_level_count: 1,
                sample_count: 1,
                dimension: wgpu::TextureDimension::D2,
                format: wgpu::TextureFormat::R8Unorm,
                usage: wgpu::TextureUsages::TEXTURE_BINDING | wgpu::TextureUsages::COPY_DST,
                view_formats: &[],
            });
            let view = texture.create_view(&Default::default());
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
            let v = |pos, uv| QuadVertex { pos, uv, ink };
            let quad = [
                v([x0, y1], [0.0, 0.0]),
                v([x1, y1], [1.0, 0.0]),
                v([x0, y0], [0.0, 1.0]),
                v([x0, y0], [0.0, 1.0]),
                v([x1, y1], [1.0, 0.0]),
                v([x1, y0], [1.0, 1.0]),
            ];
            tints.push(Some(Tint { quad: small("tint quad", bytemuck::cast_slice(&quad)), bind }));
            textures.push(texture);
        }
        let [x0, y0, x1, y1] = mesh.clip;
        // Coverage 0 with alpha 1: under the MAX blend this only marks the plates' alpha.
        let paper = [[x0, y0], [x1, y0], [x0, y1], [x0, y1], [x1, y0], [x1, y1]].map(|pos| QuadVertex { pos, uv: [0.0; 2], ink: 0 });
        // Pattern space is paper mm anchored at ground (0, 0), y down, in units of
        // the pattern's repeat. Start from the tile's own phase so f32 stays precise.
        let (o, mpm) = (mesh.origin, scene.metres_per_mm);
        let mut patterns = [[0.0; 4]; MAX_PATTERNS];
        for (slot, t) in patterns.iter_mut().zip(&self.pattern_tiles) {
            let (kx, ky) = (1.0 / (mpm * t[0]), 1.0 / (mpm * t[1]));
            *slot = [(o.x * kx).rem_euclid(1.0) as f32, (-o.y * ky).rem_euclid(1.0) as f32, kx as f32, -ky as f32];
        }
        let tile = GpuTile {
            paper: small("paper", bytemuck::cast_slice(&paper)),
            origin: mesh.origin,
            metres_per_mm: scene.metres_per_mm,
            verts: empty("verts", source.len(0), wgpu::BufferUsages::VERTEX, size_of::<TriVertex>()),
            indices: empty("indices", source.len(1), wgpu::BufferUsages::INDEX, 4),
            lines: empty("lines", source.len(2), wgpu::BufferUsages::VERTEX, size_of::<LineInst>()),
            uniform,
            bind,
            cmds: mesh.cmds.clone(),
            windows: source.index_windows().to_vec(),
            bounds: None,
            dashes: mesh.dashes.clone(),
            tints,
            clip: mesh.clip,
            quant: mesh.quant,
            patterns,
            bytes: (0..3 + scene.rasters.len()).map(|p| source.len(p)).sum(),
        };
        (tile, textures)
    }
}
