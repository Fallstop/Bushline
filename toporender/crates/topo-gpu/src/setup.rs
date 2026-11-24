//! Building the renderer: bind group layouts, pipelines, the ink ramp texture.

use crate::buffers::{LineInst, QuadVertex, TriVertex};
use crate::renderer::{Gpu, PLATE_FORMAT, Renderer, SAMPLES};
use topo_core::ink::{InkModel, MAX_PLATES};
use wgpu::util::DeviceExt;

fn blend(mode: usize) -> wgpu::BlendState {
    use wgpu::{BlendComponent, BlendFactor, BlendOperation};
    let c = match mode {
        // Each plate keeps the heaviest coverage printed on it.
        0 => BlendComponent { src_factor: BlendFactor::One, dst_factor: BlendFactor::One, operation: BlendOperation::Max },
        // Fragment output is premultiplied by coverage.
        1 => BlendComponent { src_factor: BlendFactor::One, dst_factor: BlendFactor::OneMinusSrcAlpha, operation: BlendOperation::Add },
        // Erase: the fragment is 1 everywhere but its own plate.
        _ => BlendComponent { src_factor: BlendFactor::One, dst_factor: BlendFactor::One, operation: BlendOperation::Min },
    };
    wgpu::BlendState { color: c, alpha: c }
}

// Few attributes, each packing several fields: on WebGL every attribute costs several calls per draw.
const TRI_ATTRS: [wgpu::VertexAttribute; 1] = wgpu::vertex_attr_array![0 => Uint32x2];
const QUAD_ATTRS: [wgpu::VertexAttribute; 3] = wgpu::vertex_attr_array![0 => Float32x2, 1 => Float32x2, 2 => Uint32];
const LINE_ATTRS: [wgpu::VertexAttribute; 2] = wgpu::vertex_attr_array![0 => Uint32x4, 1 => Uint32];

/// What plates pipelines are built from.
pub(crate) struct Layouts {
    shader: wgpu::ShaderModule,
    plain: wgpu::PipelineLayout,
    with_patterns: wgpu::PipelineLayout,
    with_tint: wgpu::PipelineLayout,
}

/// The plates-pass pipelines for one sample count. Indexed by blend:
/// 0 overprint, 1 knock-out, 2 erase.
pub(crate) struct PlateSet {
    pub samples: u32,
    pub tri: [wgpu::RenderPipeline; 3],
    pub paper: wgpu::RenderPipeline,
    pub pattern: [wgpu::RenderPipeline; 2],
    pub line: [wgpu::RenderPipeline; 3],
    pub tint: [wgpu::RenderPipeline; 2],
}

impl PlateSet {
    pub fn new(gpu: &Gpu, layouts: &Layouts, samples: u32) -> PlateSet {
        let d = &gpu.device;
        let Layouts { shader, plain, with_patterns, with_tint } = layouts;
        let pipeline = |layout: &wgpu::PipelineLayout, vs: &str, fs: &str, buffer: wgpu::VertexBufferLayout, strip: bool, mode: usize| {
            let target = Some(wgpu::ColorTargetState { format: PLATE_FORMAT, blend: Some(blend(mode)), write_mask: wgpu::ColorWrites::ALL });
            d.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
                label: Some(fs),
                layout: Some(layout),
                vertex: wgpu::VertexState { module: shader, entry_point: Some(vs), compilation_options: Default::default(), buffers: &[Some(buffer)] },
                primitive: wgpu::PrimitiveState {
                    topology: if strip { wgpu::PrimitiveTopology::TriangleStrip } else { wgpu::PrimitiveTopology::TriangleList },
                    ..Default::default()
                },
                depth_stencil: None,
                multisample: wgpu::MultisampleState { count: samples, ..Default::default() },
                fragment: Some(wgpu::FragmentState {
                    module: shader,
                    entry_point: Some(fs),
                    compilation_options: Default::default(),
                    targets: &[target.clone(), target],
                }),
                multiview_mask: None,
                cache: gpu.pipeline_cache.as_ref(),
            })
        };
        let tri_buf =
            || wgpu::VertexBufferLayout { array_stride: size_of::<TriVertex>() as u64, step_mode: wgpu::VertexStepMode::Vertex, attributes: &TRI_ATTRS };
        let quad_buf =
            || wgpu::VertexBufferLayout { array_stride: size_of::<QuadVertex>() as u64, step_mode: wgpu::VertexStepMode::Vertex, attributes: &QUAD_ATTRS };
        let line_buf =
            || wgpu::VertexBufferLayout { array_stride: size_of::<LineInst>() as u64, step_mode: wgpu::VertexStepMode::Instance, attributes: &LINE_ATTRS };
        let fs = |name: &'static str, mode: usize| if mode == 2 { [name, "_erase_fs"].concat() } else { [name, "_fs"].concat() };
        PlateSet {
            samples,
            tri: [0, 1, 2].map(|m| pipeline(plain, "tri_vs", &fs("tri", m), tri_buf(), false, m)),
            pattern: [0, 1].map(|m| pipeline(with_patterns, "tri_vs", "pattern_fs", tri_buf(), false, m)),
            line: [0, 1, 2].map(|m| pipeline(plain, "line_vs", &fs("line", m), line_buf(), true, m)),
            tint: [0, 1].map(|m| pipeline(with_tint, "tint_vs", "tint_fs", quad_buf(), false, m)),
            paper: pipeline(plain, "tint_vs", "paper_fs", quad_buf(), false, 0),
        }
    }
}

impl Renderer {
    pub fn new(gpu: &Gpu, output: wgpu::TextureFormat, inks: &InkModel) -> Renderer {
        let d = &gpu.device;
        let shader = d.create_shader_module(wgpu::include_wgsl!("shader.wgsl"));
        let compose_shader = d.create_shader_module(wgpu::include_wgsl!("compose.wgsl"));
        let tex = |binding, filterable| wgpu::BindGroupLayoutEntry {
            binding,
            visibility: wgpu::ShaderStages::FRAGMENT,
            ty: wgpu::BindingType::Texture {
                sample_type: wgpu::TextureSampleType::Float { filterable },
                view_dimension: wgpu::TextureViewDimension::D2,
                multisampled: false,
            },
            count: None,
        };
        let view_layout = d.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
            label: Some("view"),
            entries: &[wgpu::BindGroupLayoutEntry {
                binding: 0,
                visibility: wgpu::ShaderStages::VERTEX_FRAGMENT,
                ty: wgpu::BindingType::Buffer { ty: wgpu::BufferBindingType::Uniform, has_dynamic_offset: false, min_binding_size: None },
                count: None,
            }],
        });
        let tint_layout = d.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
            label: Some("tint"),
            entries: &[
                tex(0, true),
                wgpu::BindGroupLayoutEntry {
                    binding: 1,
                    visibility: wgpu::ShaderStages::FRAGMENT,
                    ty: wgpu::BindingType::Sampler(wgpu::SamplerBindingType::Filtering),
                    count: None,
                },
            ],
        });
        let pattern_layout = d.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
            label: Some("patterns"),
            entries: &[
                wgpu::BindGroupLayoutEntry {
                    binding: 0,
                    visibility: wgpu::ShaderStages::FRAGMENT,
                    ty: wgpu::BindingType::Texture {
                        sample_type: wgpu::TextureSampleType::Float { filterable: true },
                        view_dimension: wgpu::TextureViewDimension::D2Array,
                        multisampled: false,
                    },
                    count: None,
                },
                wgpu::BindGroupLayoutEntry {
                    binding: 1,
                    visibility: wgpu::ShaderStages::FRAGMENT,
                    ty: wgpu::BindingType::Sampler(wgpu::SamplerBindingType::Filtering),
                    count: None,
                },
            ],
        });
        let compose_layout = d.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
            label: Some("compose"),
            entries: &[
                tex(0, true),
                tex(1, true),
                tex(2, true),
                wgpu::BindGroupLayoutEntry {
                    binding: 3,
                    visibility: wgpu::ShaderStages::FRAGMENT,
                    ty: wgpu::BindingType::Sampler(wgpu::SamplerBindingType::Filtering),
                    count: None,
                },
            ],
        });
        let plain =
            d.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor { label: Some("lines"), bind_group_layouts: &[Some(&view_layout)], immediate_size: 0 });
        let with_patterns = d.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor {
            label: Some("tris"),
            bind_group_layouts: &[Some(&view_layout), Some(&pattern_layout)],
            immediate_size: 0,
        });
        let with_tint = d.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor {
            label: Some("tint"),
            bind_group_layouts: &[Some(&view_layout), None, Some(&tint_layout)],
            immediate_size: 0,
        });
        let layouts = Layouts { shader, plain, with_patterns, with_tint };
        let sets = vec![PlateSet::new(gpu, &layouts, SAMPLES)];
        let compose_pl = d.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor {
            label: Some("compose"),
            bind_group_layouts: &[Some(&compose_layout)],
            immediate_size: 0,
        });
        let compose_with = |entry: &str| {
            d.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
                label: Some("compose"),
                layout: Some(&compose_pl),
                vertex: wgpu::VertexState { module: &compose_shader, entry_point: Some("vs"), compilation_options: Default::default(), buffers: &[] },
                primitive: Default::default(),
                depth_stencil: None,
                multisample: Default::default(),
                fragment: Some(wgpu::FragmentState {
                    module: &compose_shader,
                    entry_point: Some(entry),
                    compilation_options: Default::default(),
                    targets: &[Some(output.into())],
                }),
                multiview_mask: None,
                cache: gpu.pipeline_cache.as_ref(),
            })
        };
        let compose = [compose_with("fs"), compose_with("fs_alpha")];
        // Ramp texture: one row per plate, white where a plate is unused.
        let mut data = vec![255u8; 256 * MAX_PLATES * 4];
        for (p, ramp) in inks.ramps.iter().enumerate() {
            for (v, c) in ramp.iter().enumerate() {
                data[(p * 256 + v) * 4..(p * 256 + v) * 4 + 3].copy_from_slice(c);
                data[(p * 256 + v) * 4 + 3] = if inks.mixes(p) { 255 } else { 0 };
            }
        }
        let size = wgpu::Extent3d { width: 256, height: MAX_PLATES as u32, depth_or_array_layers: 1 };
        let desc = wgpu::TextureDescriptor {
            label: Some("ramps"),
            size,
            mip_level_count: 1,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format: PLATE_FORMAT,
            usage: wgpu::TextureUsages::TEXTURE_BINDING | wgpu::TextureUsages::COPY_DST,
            view_formats: &[],
        };
        let ramps = d.create_texture_with_data(&gpu.queue, &desc, wgpu::util::TextureDataOrder::LayerMajor, &data).create_view(&Default::default());
        let sampler = d.create_sampler(&wgpu::SamplerDescriptor {
            address_mode_u: wgpu::AddressMode::Repeat,
            address_mode_v: wgpu::AddressMode::Repeat,
            mag_filter: wgpu::FilterMode::Linear,
            min_filter: wgpu::FilterMode::Linear,
            mipmap_filter: wgpu::MipmapFilterMode::Linear,
            ..Default::default()
        });
        let tint_sampler =
            d.create_sampler(&wgpu::SamplerDescriptor { mag_filter: wgpu::FilterMode::Linear, min_filter: wgpu::FilterMode::Linear, ..Default::default() });
        let patterns = crate::patterns::placeholder(gpu, &pattern_layout, &sampler);
        Renderer {
            view_layout,
            pattern_layout,
            patterns,
            tint_layout,
            compose_layout,
            sets,
            samples: SAMPLES,
            layouts,
            compose,
            transparent: false,
            sampler,
            tint_sampler,
            ramps,
            pattern_tiles: Vec::new(),
            targets: Vec::new(),
        }
    }
}
