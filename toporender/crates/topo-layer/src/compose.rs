//! Puts a frame's quads on a wgpu target. Hosts that draw inside another
//! renderer's frame place the quads themselves (the Android layer does it in
//! MapLibre's Vulkan pass); this serves the rest, and the tests.

use crate::{Layer, Quad};
use topo_gpu::Gpu;

const SHADER: &str = "
struct Place { row0: vec4<f32>, row1: vec4<f32> }
@group(0) @binding(0) var cell: texture_2d<f32>;
@group(0) @binding(1) var smp: sampler;
@group(0) @binding(2) var<uniform> place: Place;
struct Out { @builtin(position) pos: vec4<f32>, @location(0) uv: vec2<f32> }
@vertex fn vs(@builtin(vertex_index) i: u32) -> Out {
    let uv = vec2<f32>(f32(i & 1u), f32((i >> 1u) & 1u));
    // Cell pixels to clip space: the rows hold the affine, already divided by the output size.
    let p = uv * vec2<f32>(place.row0.w, place.row1.w);
    return Out(vec4<f32>(dot(place.row0.xy, p) + place.row0.z, dot(place.row1.xy, p) + place.row1.z, 0.0, 1.0), uv);
}
@fragment fn fs(v: Out) -> @location(0) vec4<f32> {
    return textureSample(cell, smp, v.uv);
}";

pub struct Compositor {
    pipeline: wgpu::RenderPipeline,
    layout: wgpu::BindGroupLayout,
    sampler: wgpu::Sampler,
}

impl Compositor {
    pub fn new(gpu: &Gpu, format: wgpu::TextureFormat) -> Compositor {
        let device = &gpu.device;
        let entry = |binding, ty| wgpu::BindGroupLayoutEntry { binding, visibility: wgpu::ShaderStages::VERTEX_FRAGMENT, ty, count: None };
        let layout = device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
            label: Some("topo cells"),
            entries: &[
                entry(
                    0,
                    wgpu::BindingType::Texture {
                        sample_type: wgpu::TextureSampleType::Float { filterable: true },
                        view_dimension: wgpu::TextureViewDimension::D2,
                        multisampled: false,
                    },
                ),
                entry(1, wgpu::BindingType::Sampler(wgpu::SamplerBindingType::Filtering)),
                entry(2, wgpu::BindingType::Buffer { ty: wgpu::BufferBindingType::Uniform, has_dynamic_offset: false, min_binding_size: None }),
            ],
        });
        let shader = device.create_shader_module(wgpu::ShaderModuleDescriptor { label: Some("topo cells"), source: wgpu::ShaderSource::Wgsl(SHADER.into()) });
        let pipeline_layout = device.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor {
            label: Some("topo cells"),
            bind_group_layouts: &[Some(&layout)],
            immediate_size: 0,
        });
        // Cells are premultiplied, transparent where the pack has nothing.
        let target = wgpu::ColorTargetState { format, blend: Some(wgpu::BlendState::PREMULTIPLIED_ALPHA_BLENDING), write_mask: wgpu::ColorWrites::ALL };
        let pipeline = device.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
            label: Some("topo cells"),
            layout: Some(&pipeline_layout),
            vertex: wgpu::VertexState { module: &shader, entry_point: Some("vs"), buffers: &[], compilation_options: Default::default() },
            fragment: Some(wgpu::FragmentState { module: &shader, entry_point: Some("fs"), targets: &[Some(target)], compilation_options: Default::default() }),
            primitive: wgpu::PrimitiveState { topology: wgpu::PrimitiveTopology::TriangleStrip, ..Default::default() },
            depth_stencil: None,
            multisample: Default::default(),
            multiview_mask: None,
            cache: gpu.pipeline_cache.as_ref(),
        });
        let sampler = device.create_sampler(&wgpu::SamplerDescriptor {
            label: Some("topo cells"),
            mag_filter: wgpu::FilterMode::Linear,
            min_filter: wgpu::FilterMode::Linear,
            ..Default::default()
        });
        Compositor { pipeline, layout, sampler }
    }

    /// Draw `quads` over `target` (`size` pixels), clearing it to `clear` first if given.
    pub fn draw(&self, gpu: &Gpu, layer: &Layer, quads: &[Quad], target: &wgpu::TextureView, size: [u32; 2], clear: Option<wgpu::Color>) {
        let (w, h) = (size[0] as f32, size[1] as f32);
        let binds: Vec<wgpu::BindGroup> = quads
            .iter()
            .filter_map(|q| {
                let view = layer.texture(q.texture)?;
                let a = q.affine;
                // Output pixels (y down) to clip space (y up).
                let rows: [[f32; 4]; 2] = [
                    [2.0 * a[0] / w, 2.0 * a[1] / w, 2.0 * a[2] / w - 1.0, q.size[0] as f32],
                    [-2.0 * a[3] / h, -2.0 * a[4] / h, 1.0 - 2.0 * a[5] / h, q.size[1] as f32],
                ];
                let place = gpu.device.create_buffer(&wgpu::BufferDescriptor {
                    label: Some("topo cell"),
                    size: 32,
                    usage: wgpu::BufferUsages::UNIFORM,
                    mapped_at_creation: true,
                });
                place.slice(..).get_mapped_range_mut().expect("mapped at creation").copy_from_slice(bytemuck::cast_slice(&rows));
                place.unmap();
                Some(gpu.device.create_bind_group(&wgpu::BindGroupDescriptor {
                    label: Some("topo cell"),
                    layout: &self.layout,
                    entries: &[
                        wgpu::BindGroupEntry { binding: 0, resource: wgpu::BindingResource::TextureView(view) },
                        wgpu::BindGroupEntry { binding: 1, resource: wgpu::BindingResource::Sampler(&self.sampler) },
                        wgpu::BindGroupEntry { binding: 2, resource: place.as_entire_binding() },
                    ],
                }))
            })
            .collect();
        let mut enc = gpu.device.create_command_encoder(&Default::default());
        {
            let load = clear.map_or(wgpu::LoadOp::Load, wgpu::LoadOp::Clear);
            let attach = Some(wgpu::RenderPassColorAttachment {
                view: target,
                depth_slice: None,
                resolve_target: None,
                ops: wgpu::Operations { load, store: wgpu::StoreOp::Store },
            });
            let mut pass = enc.begin_render_pass(&wgpu::RenderPassDescriptor { label: Some("topo cells"), color_attachments: &[attach], ..Default::default() });
            pass.set_pipeline(&self.pipeline);
            for bind in &binds {
                pass.set_bind_group(0, bind, &[]);
                pass.draw(0..4, 0..1);
            }
        }
        gpu.queue.submit([enc.finish()]);
    }
}
