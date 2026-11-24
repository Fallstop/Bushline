//! The textures cells are drawn into: recycled, and kept alive a few frames
//! after their last use, because a host that draws them inside its own frame
//! may still have that frame on the GPU.

use std::collections::HashMap;
use std::sync::atomic::{AtomicU64, Ordering};
use topo_gpu::Gpu;

/// Frames a texture waits after it leaves the screen before it is reused or freed.
const GRACE_FRAMES: u64 = 3;
/// Spare textures kept for reuse.
const POOL: usize = 4;

/// Texture ids are never reused, even by a later layer: a host may key what it keeps on them.
static NEXT_ID: AtomicU64 = AtomicU64::new(1);

pub(crate) const FORMAT: wgpu::TextureFormat = wgpu::TextureFormat::Rgba8Unorm;

pub(crate) struct Tex {
    pub id: u64,
    pub size: [u32; 2],
    pub view: wgpu::TextureView,
    _texture: wgpu::Texture,
    /// For `Sealer`, made on first use.
    seal: Option<wgpu::BindGroup>,
}

impl Tex {
    pub fn bytes(&self) -> usize {
        self.size[0] as usize * self.size[1] as usize * 4
    }
}

#[derive(Default)]
pub(crate) struct Textures {
    pool: Vec<Tex>,
    /// Retired textures and the frame each was retired in.
    limbo: Vec<(u64, Tex)>,
    /// Every live texture's view, for the host.
    views: HashMap<u64, wgpu::TextureView>,
    /// Ids freed since the host last asked.
    pub freed: Vec<u64>,
}

impl Textures {
    pub fn take(&mut self, gpu: &Gpu, size: [u32; 2]) -> Tex {
        if let Some(i) = self.pool.iter().position(|t| t.size == size) {
            return self.pool.swap_remove(i);
        }
        let texture = gpu.device.create_texture(&wgpu::TextureDescriptor {
            label: Some("topo cell"),
            size: wgpu::Extent3d { width: size[0], height: size[1], depth_or_array_layers: 1 },
            mip_level_count: 1,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format: FORMAT,
            usage: wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::TEXTURE_BINDING,
            view_formats: &[],
        });
        let id = NEXT_ID.fetch_add(1, Ordering::Relaxed);
        let view = texture.create_view(&Default::default());
        self.views.insert(id, view.clone());
        Tex { id, size, view, _texture: texture, seal: None }
    }

    pub fn retire(&mut self, frame: u64, tex: Tex) {
        self.limbo.push((frame, tex));
    }

    /// Move textures whose grace has passed to the pool, freeing what it cannot hold.
    pub fn settle(&mut self, frame: u64, size: [u32; 2]) {
        let mut i = 0;
        while i < self.limbo.len() {
            if self.limbo[i].0 + GRACE_FRAMES > frame {
                i += 1;
                continue;
            }
            let tex = self.limbo.swap_remove(i).1;
            if tex.size == size && self.pool.len() < POOL {
                self.pool.push(tex);
            } else {
                self.free(tex);
            }
        }
        let stale: Vec<usize> = (0..self.pool.len()).rev().filter(|i| self.pool[*i].size != size).collect();
        for i in stale {
            let tex = self.pool.swap_remove(i);
            self.free(tex);
        }
    }

    fn free(&mut self, tex: Tex) {
        self.views.remove(&tex.id);
        self.freed.push(tex.id);
    }

    pub fn view(&self, id: u64) -> Option<&wgpu::TextureView> {
        self.views.get(&id)
    }

    /// Bytes held by textures that are not on screen.
    pub fn idle_bytes(&self) -> usize {
        self.pool.iter().chain(self.limbo.iter().map(|l| &l.1)).map(Tex::bytes).sum()
    }
}

/// Leaves freshly drawn cells in the state a sampler needs. wgpu moves a
/// texture between "render target" and "sampled" as its own passes use it; a
/// host that samples cells outside wgpu (in a Vulkan frame of its own) needs
/// them left sampled, so this reads each one in a throwaway pass.
pub(crate) struct Sealer {
    pipeline: wgpu::RenderPipeline,
    layout: wgpu::BindGroupLayout,
    target: wgpu::TextureView,
}

const SEAL_SHADER: &str = "
@group(0) @binding(0) var cell: texture_2d<f32>;
@vertex fn vs(@builtin(vertex_index) i: u32) -> @builtin(position) vec4<f32> {
    return vec4<f32>(f32(i32(i & 1u) * 4 - 1), f32(i32(i & 2u) * 2 - 1), 0.0, 1.0);
}
@fragment fn fs() -> @location(0) vec4<f32> {
    return textureLoad(cell, vec2<i32>(0, 0), 0);
}";

impl Sealer {
    pub fn new(gpu: &Gpu) -> Sealer {
        let device = &gpu.device;
        let layout = device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
            label: Some("topo seal"),
            entries: &[wgpu::BindGroupLayoutEntry {
                binding: 0,
                visibility: wgpu::ShaderStages::FRAGMENT,
                ty: wgpu::BindingType::Texture {
                    sample_type: wgpu::TextureSampleType::Float { filterable: false },
                    view_dimension: wgpu::TextureViewDimension::D2,
                    multisampled: false,
                },
                count: None,
            }],
        });
        let shader =
            device.create_shader_module(wgpu::ShaderModuleDescriptor { label: Some("topo seal"), source: wgpu::ShaderSource::Wgsl(SEAL_SHADER.into()) });
        let pipeline_layout = device.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor {
            label: Some("topo seal"),
            bind_group_layouts: &[Some(&layout)],
            immediate_size: 0,
        });
        let pipeline = device.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
            label: Some("topo seal"),
            layout: Some(&pipeline_layout),
            vertex: wgpu::VertexState { module: &shader, entry_point: Some("vs"), buffers: &[], compilation_options: Default::default() },
            fragment: Some(wgpu::FragmentState {
                module: &shader,
                entry_point: Some("fs"),
                targets: &[Some(FORMAT.into())],
                compilation_options: Default::default(),
            }),
            primitive: Default::default(),
            depth_stencil: None,
            multisample: Default::default(),
            multiview_mask: None,
            cache: gpu.pipeline_cache.as_ref(),
        });
        let target = device
            .create_texture(&wgpu::TextureDescriptor {
                label: Some("topo seal"),
                size: wgpu::Extent3d { width: 1, height: 1, depth_or_array_layers: 1 },
                mip_level_count: 1,
                sample_count: 1,
                dimension: wgpu::TextureDimension::D2,
                format: FORMAT,
                usage: wgpu::TextureUsages::RENDER_ATTACHMENT,
                view_formats: &[],
            })
            .create_view(&Default::default());
        Sealer { pipeline, layout, target }
    }

    pub fn seal<'a>(&self, gpu: &Gpu, cells: impl Iterator<Item = &'a mut Tex>) {
        let binds: Vec<wgpu::BindGroup> = cells
            .map(|tex| {
                tex.seal
                    .get_or_insert_with(|| {
                        gpu.device.create_bind_group(&wgpu::BindGroupDescriptor {
                            label: Some("topo seal"),
                            layout: &self.layout,
                            entries: &[wgpu::BindGroupEntry { binding: 0, resource: wgpu::BindingResource::TextureView(&tex.view) }],
                        })
                    })
                    .clone()
            })
            .collect();
        if binds.is_empty() {
            return;
        }
        let mut enc = gpu.device.create_command_encoder(&Default::default());
        {
            let attach = Some(wgpu::RenderPassColorAttachment {
                view: &self.target,
                depth_slice: None,
                resolve_target: None,
                ops: wgpu::Operations { load: wgpu::LoadOp::Clear(wgpu::Color::TRANSPARENT), store: wgpu::StoreOp::Discard },
            });
            let mut pass = enc.begin_render_pass(&wgpu::RenderPassDescriptor { label: Some("topo seal"), color_attachments: &[attach], ..Default::default() });
            pass.set_pipeline(&self.pipeline);
            for bind in &binds {
                pass.set_bind_group(0, bind, &[]);
                pass.draw(0..3, 0..1);
            }
        }
        gpu.queue.submit([enc.finish()]);
    }
}
