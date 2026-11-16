//! Area patterns as textures. Each pattern's repeat is drawn once, with the
//! renderer's own pipelines, into two layers of an array texture (plates 0-2
//! and 3-5) at every mip level, so a pattern fill is a single texture lookup
//! however dense the stipple.

use crate::mesh;
use crate::renderer::{Gpu, GpuTile, PLATE_FORMAT, Placement, PlateTargets, Renderer, SAMPLES};
use topo_core::geom::{BBox, Pt};
use topo_core::scene::{Instance, Item, Prim, Scene};
use topo_core::style::Blend;

/// Texels across one pattern repeat at the finest level.
const SIZE: u32 = 256;

fn texture(gpu: &Gpu, layers: u32, mips: u32, size: u32) -> wgpu::Texture {
    // The GL backend takes a texture of 6n layers for a cube map, which WebGL2
    // can neither bind as an array nor render into layer by layer.
    let layers = if layers.is_multiple_of(6) { layers + 2 } else { layers };
    gpu.device.create_texture(&wgpu::TextureDescriptor {
        label: Some("patterns"),
        size: wgpu::Extent3d { width: size, height: size, depth_or_array_layers: layers },
        mip_level_count: mips,
        sample_count: 1,
        dimension: wgpu::TextureDimension::D2,
        format: PLATE_FORMAT,
        usage: wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::TEXTURE_BINDING,
        view_formats: &[],
    })
}

fn bind(gpu: &Gpu, layout: &wgpu::BindGroupLayout, sampler: &wgpu::Sampler, tex: &wgpu::Texture) -> wgpu::BindGroup {
    let view = tex.create_view(&wgpu::TextureViewDescriptor { dimension: Some(wgpu::TextureViewDimension::D2Array), ..Default::default() });
    gpu.device.create_bind_group(&wgpu::BindGroupDescriptor {
        label: Some("patterns"),
        layout,
        entries: &[
            wgpu::BindGroupEntry { binding: 0, resource: wgpu::BindingResource::TextureView(&view) },
            wgpu::BindGroupEntry { binding: 1, resource: wgpu::BindingResource::Sampler(sampler) },
        ],
    })
}

/// A blank pattern set, bound until real patterns are baked.
pub fn placeholder(gpu: &Gpu, layout: &wgpu::BindGroupLayout, sampler: &wgpu::Sampler) -> wgpu::BindGroup {
    bind(gpu, layout, sampler, &texture(gpu, 2, 1, 1))
}

impl Renderer {
    /// Bake the patterns of `scene`'s style. Call once per style.
    pub fn set_patterns(&mut self, gpu: &Gpu, scene: &Scene) {
        if scene.patterns.is_empty() {
            return;
        }
        let mpm = scene.metres_per_mm;
        let mips = SIZE.ilog2() + 1;
        let tex = texture(gpu, scene.patterns.len() as u32 * 2, mips, SIZE);
        // The marks of each pattern as an ordinary one-tile scene, repeated into
        // the neighbouring cells so marks that straddle the edge wrap round.
        // Vertices plus indices across every pattern: a few tens of megabytes at most.
        let mut budget: usize = 2_000_000;
        // One time limit for the whole set, not one per pattern.
        let deadline = web_time::Instant::now() + mesh::DEADLINE;
        let tiles: Vec<(GpuTile, [f64; 2])> = scene
            .patterns
            .iter()
            .map(|pat| {
                let mut mini = Scene { metres_per_mm: mpm, symbols: scene.symbols.clone(), inks: scene.inks.clone(), ..Scene::default() };
                for (symbol, place) in &pat.items {
                    let m = place.0;
                    let (angle, scale) = (m[1].atan2(m[0]) as f32, m[0].hypot(m[1]) as f32);
                    let cells = (-1..=1).flat_map(|j| (-1..=1).map(move |i| (i as f64, j as f64)));
                    // Paper y runs down; ground y runs up.
                    let instances =
                        cells.map(|(i, j)| Instance { at: Pt::new((m[4] + i * pat.tile[0]) * mpm, -(m[5] + j * pat.tile[1]) * mpm), angle, scale }).collect();
                    // Later marks cover earlier ones, as in the reference renderer.
                    mini.items.push(Item { z: 0, class: 0, blend: Blend::Normal, bbox: BBox::EMPTY, prim: Prim::Markers { symbol: *symbol, instances } });
                }
                // A pattern too large to mesh is left blank rather than fatal, and
                // so is any pattern once the set as a whole has used its budget.
                let mut built = if budget == 0 { Default::default() } else { mesh::build_until(&mini, Pt::new(0.0, 0.0), None, deadline).unwrap_or_default() };
                budget = budget.saturating_sub(built.verts.len() + built.indices.len());
                if budget == 0 {
                    built = mesh::TileMesh::default();
                }
                (self.upload(gpu, &built, &mini), pat.tile)
            })
            .collect();
        let mut enc = gpu.device.create_command_encoder(&Default::default());
        for level in 0..mips {
            let size = SIZE >> level;
            let msaa = [0, 1].map(|_| {
                let desc = wgpu::TextureDescriptor {
                    label: Some("pattern msaa"),
                    size: wgpu::Extent3d { width: size, height: size, depth_or_array_layers: 1 },
                    mip_level_count: 1,
                    sample_count: SAMPLES,
                    dimension: wgpu::TextureDimension::D2,
                    format: PLATE_FORMAT,
                    usage: wgpu::TextureUsages::RENDER_ATTACHMENT,
                    view_formats: &[],
                };
                gpu.device.create_texture(&desc).create_view(&Default::default())
            });
            for (i, (tile, repeat)) in tiles.iter().enumerate() {
                let layer = |l: u32| {
                    tex.create_view(&wgpu::TextureViewDescriptor {
                        dimension: Some(wgpu::TextureViewDimension::D2),
                        base_mip_level: level,
                        mip_level_count: Some(1),
                        base_array_layer: i as u32 * 2 + l,
                        array_layer_count: Some(1),
                        ..Default::default()
                    })
                };
                // One repeat fills the texture exactly, so texels need not be square.
                let upp = [repeat[0] * mpm / size as f64, repeat[1] * mpm / size as f64];
                let place = |at: Pt| Placement { m: [[1.0 / upp[0], 0.0], [0.0, -1.0 / upp[1]]], px: [at.x / upp[0], -at.y / upp[1]], q: [[0.0; 3]; 2] };
                self.aim(gpu, &[tile], &place, [size, size], [size, size]);
                let targets = PlateTargets { msaa: Some(msaa.clone()), resolved: [layer(0), layer(1)] };
                // Pattern marks are triangles, which only multisampling smooths.
                self.plates_pass(&mut enc, &[tile], &targets, self.set(SAMPLES).expect("the default set is always built"));
            }
            // Uniform writes are queued, not recorded: each pattern has its own
            // buffer, but each level rewrites it, so submit once per level.
            gpu.queue.submit([std::mem::replace(&mut enc, gpu.device.create_command_encoder(&Default::default())).finish()]);
        }
        self.patterns = bind(gpu, &self.pattern_layout, &self.sampler, &tex);
        self.pattern_tiles = scene.patterns.iter().map(|p| p.tile).collect();
    }
}
