//! Places cells in MapLibre's render pass: raw Vulkan, recorded into the
//! command buffer MapLibre hands the layer. One quad per cell, sampled from
//! the texture wgpu drew.

use anyhow::{Context, Result};
use ash::vk;
use std::collections::HashMap;
use topo_layer::{Layer, Quad};
use wgpu::hal::api::Vulkan;

/// Descriptor sets the pool holds: far more than the cells that ever exist at once.
const SETS: u32 = 256;

fn words(spirv: &[u8]) -> Vec<u32> {
    spirv.as_chunks::<4>().0.iter().map(|c| u32::from_le_bytes(*c)).collect()
}

/// Where a frame's quads go.
#[derive(Clone, Copy)]
pub(crate) struct Target {
    pub cmd: vk::CommandBuffer,
    pub pass: vk::RenderPass,
    /// The output the quads were laid out for.
    pub size: [u32; 2],
    /// What Vulkan draws to: `size` turned by `prerotation` radians clockwise.
    pub framebuffer: [u32; 2],
    pub prerotation: f32,
}

pub(crate) struct Compositor {
    device: ash::Device,
    /// The pass the pipeline was built for; MapLibre's changes when its surface does.
    pass: vk::RenderPass,
    pipeline: vk::Pipeline,
    layout: vk::PipelineLayout,
    set_layout: vk::DescriptorSetLayout,
    pool: vk::DescriptorPool,
    sampler: vk::Sampler,
    shaders: [vk::ShaderModule; 2],
    /// Pipelines of earlier render passes, which a frame on the GPU may still use.
    retired: Vec<vk::Pipeline>,
    /// One set per cell texture, by the layer's texture id.
    sets: HashMap<u64, vk::DescriptorSet>,
}

impl Compositor {
    /// # Safety
    /// `device` is the live device `pass` belongs to.
    pub unsafe fn new(device: &ash::Device, pass: vk::RenderPass) -> Result<Compositor> {
        unsafe {
            let module = |spirv: &[u8]| device.create_shader_module(&vk::ShaderModuleCreateInfo::default().code(&words(spirv)), None);
            let shaders = [module(include_bytes!("../shaders/cell.vert.spv"))?, module(include_bytes!("../shaders/cell.frag.spv"))?];
            let sampler = device.create_sampler(
                &vk::SamplerCreateInfo::default()
                    .mag_filter(vk::Filter::LINEAR)
                    .min_filter(vk::Filter::LINEAR)
                    .address_mode_u(vk::SamplerAddressMode::CLAMP_TO_EDGE)
                    .address_mode_v(vk::SamplerAddressMode::CLAMP_TO_EDGE)
                    .address_mode_w(vk::SamplerAddressMode::CLAMP_TO_EDGE),
                None,
            )?;
            let binding = [vk::DescriptorSetLayoutBinding::default()
                .binding(0)
                .descriptor_type(vk::DescriptorType::COMBINED_IMAGE_SAMPLER)
                .descriptor_count(1)
                .stage_flags(vk::ShaderStageFlags::FRAGMENT)];
            let set_layout = device.create_descriptor_set_layout(&vk::DescriptorSetLayoutCreateInfo::default().bindings(&binding), None)?;
            let sizes = [vk::DescriptorPoolSize { ty: vk::DescriptorType::COMBINED_IMAGE_SAMPLER, descriptor_count: SETS }];
            let pool = device.create_descriptor_pool(
                &vk::DescriptorPoolCreateInfo::default().flags(vk::DescriptorPoolCreateFlags::FREE_DESCRIPTOR_SET).max_sets(SETS).pool_sizes(&sizes),
                None,
            )?;
            let push = [vk::PushConstantRange { stage_flags: vk::ShaderStageFlags::VERTEX, offset: 0, size: 48 }];
            let layout = device.create_pipeline_layout(
                &vk::PipelineLayoutCreateInfo::default().set_layouts(std::slice::from_ref(&set_layout)).push_constant_ranges(&push),
                None,
            )?;
            let mut this = Compositor {
                device: device.clone(),
                pass,
                pipeline: vk::Pipeline::null(),
                layout,
                set_layout,
                pool,
                sampler,
                shaders,
                retired: Vec::new(),
                sets: HashMap::new(),
            };
            this.pipeline = this.build(pass)?;
            Ok(this)
        }
    }

    unsafe fn build(&self, pass: vk::RenderPass) -> Result<vk::Pipeline> {
        let stages = [
            vk::PipelineShaderStageCreateInfo::default().stage(vk::ShaderStageFlags::VERTEX).module(self.shaders[0]).name(c"main"),
            vk::PipelineShaderStageCreateInfo::default().stage(vk::ShaderStageFlags::FRAGMENT).module(self.shaders[1]).name(c"main"),
        ];
        let vertex_input = vk::PipelineVertexInputStateCreateInfo::default();
        let assembly = vk::PipelineInputAssemblyStateCreateInfo::default().topology(vk::PrimitiveTopology::TRIANGLE_STRIP);
        let viewport = vk::PipelineViewportStateCreateInfo::default().viewport_count(1).scissor_count(1);
        let raster = vk::PipelineRasterizationStateCreateInfo::default().polygon_mode(vk::PolygonMode::FILL).cull_mode(vk::CullModeFlags::NONE).line_width(1.0);
        let multisample = vk::PipelineMultisampleStateCreateInfo::default().rasterization_samples(vk::SampleCountFlags::TYPE_1);
        // The basemap: under everything MapLibre draws after it, so no depth or stencil test.
        let depth = vk::PipelineDepthStencilStateCreateInfo::default();
        // Cells are premultiplied, transparent where the pack has nothing.
        let blend = [vk::PipelineColorBlendAttachmentState::default()
            .blend_enable(true)
            .src_color_blend_factor(vk::BlendFactor::ONE)
            .dst_color_blend_factor(vk::BlendFactor::ONE_MINUS_SRC_ALPHA)
            .color_blend_op(vk::BlendOp::ADD)
            .src_alpha_blend_factor(vk::BlendFactor::ONE)
            .dst_alpha_blend_factor(vk::BlendFactor::ONE_MINUS_SRC_ALPHA)
            .alpha_blend_op(vk::BlendOp::ADD)
            .color_write_mask(vk::ColorComponentFlags::RGBA)];
        let colour = vk::PipelineColorBlendStateCreateInfo::default().attachments(&blend);
        let states = [vk::DynamicState::VIEWPORT, vk::DynamicState::SCISSOR];
        let dynamic = vk::PipelineDynamicStateCreateInfo::default().dynamic_states(&states);
        let info = vk::GraphicsPipelineCreateInfo::default()
            .stages(&stages)
            .vertex_input_state(&vertex_input)
            .input_assembly_state(&assembly)
            .viewport_state(&viewport)
            .rasterization_state(&raster)
            .multisample_state(&multisample)
            .depth_stencil_state(&depth)
            .color_blend_state(&colour)
            .dynamic_state(&dynamic)
            .layout(self.layout)
            .render_pass(pass)
            .subpass(0);
        let pipelines = unsafe { self.device.create_graphics_pipelines(vk::PipelineCache::null(), &[info], None) }.map_err(|(_, e)| e)?;
        pipelines.first().copied().context("no pipeline")
    }

    /// The descriptor set for a cell texture, made on first use.
    unsafe fn set(&mut self, layer: &Layer, id: u64) -> Option<vk::DescriptorSet> {
        if let Some(set) = self.sets.get(&id) {
            return Some(*set);
        }
        let view = layer.texture(id)?;
        // SAFETY: reads the raw handle of a view the layer keeps alive while it reports the id.
        let raw = unsafe { view.as_hal::<Vulkan>()?.raw_handle() };
        unsafe {
            let set = *self
                .device
                .allocate_descriptor_sets(
                    &vk::DescriptorSetAllocateInfo::default().descriptor_pool(self.pool).set_layouts(std::slice::from_ref(&self.set_layout)),
                )
                .ok()?
                .first()?;
            let image = [vk::DescriptorImageInfo { sampler: self.sampler, image_view: raw, image_layout: vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL }];
            let write =
                vk::WriteDescriptorSet::default().dst_set(set).dst_binding(0).descriptor_type(vk::DescriptorType::COMBINED_IMAGE_SAMPLER).image_info(&image);
            self.device.update_descriptor_sets(&[write], &[]);
            self.sets.insert(id, set);
            Some(set)
        }
    }

    /// Drop everything kept for cell textures: their layer is being replaced.
    ///
    /// # Safety
    /// Nothing recorded by `draw` is still on the GPU.
    pub unsafe fn clear(&mut self) {
        self.sets.clear();
        let _ = unsafe { self.device.reset_descriptor_pool(self.pool, vk::DescriptorPoolResetFlags::empty()) };
    }

    /// Drop what was kept for textures the layer has freed.
    pub unsafe fn forget(&mut self, ids: &[u64]) {
        let sets: Vec<vk::DescriptorSet> = ids.iter().filter_map(|id| self.sets.remove(id)).collect();
        if !sets.is_empty() {
            let _ = unsafe { self.device.free_descriptor_sets(self.pool, &sets) };
        }
    }

    /// Record `quads` into the frame `to` describes.
    ///
    /// # Safety
    /// `to.cmd` is recording inside `to.pass`, on this compositor's device.
    pub unsafe fn draw(&mut self, layer: &Layer, quads: &[Quad], to: &Target) -> Result<()> {
        let Target { cmd, pass, size, framebuffer, prerotation } = *to;
        if quads.is_empty() {
            return Ok(());
        }
        unsafe {
            if pass != self.pass {
                // The old pipeline may still be in a frame on the GPU; it is tiny, so it is kept until `destroy`.
                let new = self.build(pass)?;
                let old = std::mem::replace(&mut self.pipeline, new);
                self.retired.push(old);
                self.pass = pass;
            }
            let device = self.device.clone();
            device.cmd_bind_pipeline(cmd, vk::PipelineBindPoint::GRAPHICS, self.pipeline);
            let extent = vk::Extent2D { width: framebuffer[0], height: framebuffer[1] };
            device.cmd_set_viewport(
                cmd,
                0,
                &[vk::Viewport { x: 0.0, y: 0.0, width: extent.width as f32, height: extent.height as f32, min_depth: 0.0, max_depth: 1.0 }],
            );
            device.cmd_set_scissor(cmd, 0, &[vk::Rect2D { offset: vk::Offset2D::default(), extent }]);
            let (w, h) = (size[0] as f32, size[1] as f32);
            let (sin, cos) = prerotation.sin_cos();
            for quad in quads {
                let Some(set) = self.set(layer, quad.texture) else { continue };
                let a = quad.affine;
                // Cell pixels to Vulkan clip space, y down.
                let place: [f32; 12] = [
                    2.0 * a[0] / w,
                    2.0 * a[1] / w,
                    2.0 * a[2] / w - 1.0,
                    quad.size[0] as f32,
                    2.0 * a[3] / h,
                    2.0 * a[4] / h,
                    2.0 * a[5] / h - 1.0,
                    quad.size[1] as f32,
                    cos,
                    sin,
                    0.0,
                    0.0,
                ];
                let bytes = std::slice::from_raw_parts(place.as_ptr() as *const u8, 48);
                device.cmd_bind_descriptor_sets(cmd, vk::PipelineBindPoint::GRAPHICS, self.layout, 0, &[set], &[]);
                device.cmd_push_constants(cmd, self.layout, vk::ShaderStageFlags::VERTEX, 0, bytes);
                device.cmd_draw(cmd, 4, 1, 0, 0);
            }
        }
        Ok(())
    }

    /// # Safety
    /// Nothing recorded by `draw` is still on the GPU.
    pub unsafe fn destroy(self) {
        unsafe {
            self.device.destroy_pipeline(self.pipeline, None);
            for pipeline in self.retired {
                self.device.destroy_pipeline(pipeline, None);
            }
            self.device.destroy_pipeline_layout(self.layout, None);
            self.device.destroy_descriptor_pool(self.pool, None);
            self.device.destroy_descriptor_set_layout(self.set_layout, None);
            self.device.destroy_sampler(self.sampler, None);
            for shader in self.shaders {
                self.device.destroy_shader_module(shader, None);
            }
        }
    }
}
