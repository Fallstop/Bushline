//! MapLibre's part: an instance and a device of its own, two frames in
//! flight, and a render pass with colour and depth that the layer draws in.

use anyhow::{Context, Result, ensure};
use ash::vk::{self, Handle};
use bushline_topo::harness::{Device, FrameInfo, Host};
use std::ffi::{CStr, c_void};
use std::sync::atomic::{AtomicU32, Ordering};

/// What the validation layers had to say.
static COMPLAINTS: AtomicU32 = AtomicU32::new(0);

/// How many, since the last time this was asked.
pub fn complaints() -> u32 {
    COMPLAINTS.swap(0, Ordering::Relaxed)
}

unsafe extern "system" fn complain(
    severity: vk::DebugUtilsMessageSeverityFlagsEXT,
    _kind: vk::DebugUtilsMessageTypeFlagsEXT,
    data: *const vk::DebugUtilsMessengerCallbackDataEXT<'_>,
    _user: *mut c_void,
) -> vk::Bool32 {
    // SAFETY: the layers pass a valid message for the call.
    let text = unsafe { CStr::from_ptr((*data).p_message) }.to_string_lossy();
    if COMPLAINTS.fetch_add(1, Ordering::Relaxed) < 12 {
        eprintln!("validation {severity:?}: {text}");
    }
    vk::FALSE
}

const COLOUR: vk::Format = vk::Format::R8G8B8A8_UNORM;
const DEPTH: vk::Format = vk::Format::D24_UNORM_S8_UINT;
const DEPTH_ELSE: vk::Format = vk::Format::D32_SFLOAT_S8_UINT;
/// What the map is cleared to: anything the layer leaves clear shows it.
pub const BACKDROP: [u8; 4] = [255, 0, 255, 255];

struct Frame {
    commands: vk::CommandBuffer,
    fence: vk::Fence,
}

/// An offscreen surface and the pass that draws on it.
struct Surface {
    size: [u32; 2],
    pass: vk::RenderPass,
    framebuffer: vk::Framebuffer,
    images: [(vk::Image, vk::DeviceMemory, vk::ImageView); 2],
}

pub struct Player {
    _entry: ash::Entry,
    instance: ash::Instance,
    debug: Option<(ash::ext::debug_utils::Instance, vk::DebugUtilsMessengerEXT)>,
    physical: vk::PhysicalDevice,
    device: ash::Device,
    family: u32,
    queue: vk::Queue,
    pool: vk::CommandPool,
    frames: [Frame; 2],
    turn: usize,
    depth: vk::Format,
    surface: Surface,
}

impl Player {
    pub fn new(size: [u32; 2]) -> Result<Player> {
        // SAFETY: plain Vulkan set-up; everything made here is destroyed in `drop`.
        unsafe {
            let entry = ash::Entry::load().context("no Vulkan loader")?;
            let validation = c"VK_LAYER_KHRONOS_validation";
            let checked = entry.enumerate_instance_layer_properties()?.iter().any(|l| l.layer_name_as_c_str() == Ok(validation));
            let app = vk::ApplicationInfo::default().api_version(vk::API_VERSION_1_1);
            let (layers, extensions) = if checked { (vec![validation.as_ptr()], vec![ash::ext::debug_utils::NAME.as_ptr()]) } else { Default::default() };
            let features = [vk::ValidationFeatureEnableEXT::SYNCHRONIZATION_VALIDATION];
            let mut extra = vk::ValidationFeaturesEXT::default().enabled_validation_features(&features);
            let mut info = vk::InstanceCreateInfo::default().application_info(&app).enabled_layer_names(&layers).enabled_extension_names(&extensions);
            if checked {
                info = info.push_next(&mut extra);
            }
            let instance = entry.create_instance(&info, None)?;
            println!("validation layers: {}", if checked { "on, with synchronization validation" } else { "NOT FOUND" });
            let debug = if checked {
                use vk::{DebugUtilsMessageSeverityFlagsEXT as Severity, DebugUtilsMessageTypeFlagsEXT as Kind};
                let utils = ash::ext::debug_utils::Instance::new(&entry, &instance);
                let info = vk::DebugUtilsMessengerCreateInfoEXT::default()
                    .message_severity(Severity::ERROR | Severity::WARNING)
                    .message_type(Kind::VALIDATION | Kind::GENERAL)
                    .pfn_user_callback(Some(complain));
                let messenger = utils.create_debug_utils_messenger(&info, None)?;
                Some((utils, messenger))
            } else {
                None
            };
            let physical = *instance.enumerate_physical_devices()?.first().context("no GPU")?;
            let family = instance
                .get_physical_device_queue_family_properties(physical)
                .iter()
                .position(|f| f.queue_flags.contains(vk::QueueFlags::GRAPHICS))
                .context("no graphics queue")? as u32;
            let queues = [vk::DeviceQueueCreateInfo::default().queue_family_index(family).queue_priorities(&[1.0])];
            // As MapLibre's Android build: this feature and nothing else.
            let wanted = vk::PhysicalDeviceFeatures::default().sampler_anisotropy(true);
            let device = instance.create_device(physical, &vk::DeviceCreateInfo::default().queue_create_infos(&queues).enabled_features(&wanted), None)?;
            let queue = device.get_device_queue(family, 0);
            let pool = device.create_command_pool(
                &vk::CommandPoolCreateInfo::default().queue_family_index(family).flags(vk::CommandPoolCreateFlags::RESET_COMMAND_BUFFER),
                None,
            )?;
            let frame = || -> Result<Frame> {
                let commands = device.allocate_command_buffers(&vk::CommandBufferAllocateInfo::default().command_pool(pool).command_buffer_count(1))?[0];
                let fence = device.create_fence(&vk::FenceCreateInfo::default().flags(vk::FenceCreateFlags::SIGNALED), None)?;
                Ok(Frame { commands, fence })
            };
            let frames = [frame()?, frame()?];
            let usable = |f: vk::Format| {
                let has = instance.get_physical_device_format_properties(physical, f).optimal_tiling_features;
                has.contains(vk::FormatFeatureFlags::DEPTH_STENCIL_ATTACHMENT)
            };
            let depth = if usable(DEPTH) { DEPTH } else { DEPTH_ELSE };
            let surface = make_surface(&instance, physical, &device, depth, size)?;
            Ok(Player { _entry: entry, instance, debug, physical, device, family, queue, pool, frames, turn: 0, depth, surface })
        }
    }

    /// What MapLibre tells a layer's `initialize`.
    pub fn device(&self) -> Device {
        Device {
            instance: self.instance.handle().as_raw(),
            physical_device: self.physical.as_raw(),
            device: self.device.handle().as_raw(),
            queue_family: self.family,
            api_version: vk::API_VERSION_1_1,
        }
    }

    /// Another surface with another pass, as when the phone turns.
    pub fn resize(&mut self, size: [u32; 2]) -> Result<()> {
        // SAFETY: the device rests before the old surface goes.
        unsafe {
            self.device.device_wait_idle()?;
            let new = make_surface(&self.instance, self.physical, &self.device, self.depth, size)?;
            drop_surface(&self.device, &std::mem::replace(&mut self.surface, new));
        }
        Ok(())
    }

    /// One frame of the map with every host in its order. `info` needs only its camera.
    pub fn frame(&mut self, hosts: &[&Host], info: &FrameInfo) -> Result<()> {
        self.turn = 1 - self.turn;
        let Frame { commands, fence } = self.frames[self.turn];
        let [width, height] = self.surface.size;
        let info = FrameInfo {
            framebuffer_width: width,
            framebuffer_height: height,
            command_buffer: commands.as_raw(),
            render_pass: self.surface.pass.as_raw(),
            ..*info
        };
        // SAFETY: the frame's fence has been waited for, so its commands may be recorded again.
        unsafe {
            self.device.wait_for_fences(&[fence], true, u64::MAX)?;
            self.device.reset_fences(&[fence])?;
            self.device.begin_command_buffer(commands, &vk::CommandBufferBeginInfo::default().flags(vk::CommandBufferUsageFlags::ONE_TIME_SUBMIT))?;
            for host in hosts {
                (host.prepare)(host.user, &info);
            }
            let clear = [
                vk::ClearValue { color: vk::ClearColorValue { float32: BACKDROP.map(|c| c as f32 / 255.0) } },
                vk::ClearValue { depth_stencil: vk::ClearDepthStencilValue { depth: 1.0, stencil: 0 } },
            ];
            let area = vk::Rect2D { offset: vk::Offset2D::default(), extent: vk::Extent2D { width, height } };
            let begin =
                vk::RenderPassBeginInfo::default().render_pass(self.surface.pass).framebuffer(self.surface.framebuffer).render_area(area).clear_values(&clear);
            self.device.cmd_begin_render_pass(commands, &begin, vk::SubpassContents::INLINE);
            for host in hosts {
                (host.render)(host.user, &info);
            }
            self.device.cmd_end_render_pass(commands);
            self.device.end_command_buffer(commands)?;
            self.device.queue_submit(self.queue, &[vk::SubmitInfo::default().command_buffers(&[commands])], fence)?;
        }
        Ok(())
    }

    /// The last frame's RGBA rows.
    pub fn picture(&self) -> Result<Vec<u8>> {
        let [width, height] = self.surface.size;
        let bytes = width as u64 * height as u64 * 4;
        // SAFETY: the device rests before the copy and before the pixels are read.
        unsafe {
            let d = &self.device;
            d.device_wait_idle()?;
            let buffer = d.create_buffer(&vk::BufferCreateInfo::default().size(bytes).usage(vk::BufferUsageFlags::TRANSFER_DST), None)?;
            let needs = d.get_buffer_memory_requirements(buffer);
            let mapped = vk::MemoryPropertyFlags::HOST_VISIBLE | vk::MemoryPropertyFlags::HOST_COHERENT;
            let memory = allocate(&self.instance, self.physical, d, needs, mapped)?;
            d.bind_buffer_memory(buffer, memory, 0)?;
            let commands = d.allocate_command_buffers(&vk::CommandBufferAllocateInfo::default().command_pool(self.pool).command_buffer_count(1))?;
            d.begin_command_buffer(commands[0], &vk::CommandBufferBeginInfo::default().flags(vk::CommandBufferUsageFlags::ONE_TIME_SUBMIT))?;
            let copy = vk::BufferImageCopy::default()
                .image_subresource(vk::ImageSubresourceLayers { aspect_mask: vk::ImageAspectFlags::COLOR, mip_level: 0, base_array_layer: 0, layer_count: 1 })
                .image_extent(vk::Extent3D { width, height, depth: 1 });
            // The pass leaves the image ready to be copied from.
            d.cmd_copy_image_to_buffer(commands[0], self.surface.images[0].0, vk::ImageLayout::TRANSFER_SRC_OPTIMAL, buffer, &[copy]);
            let seen = vk::MemoryBarrier::default().src_access_mask(vk::AccessFlags::TRANSFER_WRITE).dst_access_mask(vk::AccessFlags::HOST_READ);
            d.cmd_pipeline_barrier(
                commands[0],
                vk::PipelineStageFlags::TRANSFER,
                vk::PipelineStageFlags::HOST,
                vk::DependencyFlags::empty(),
                &[seen],
                &[],
                &[],
            );
            d.end_command_buffer(commands[0])?;
            d.queue_submit(self.queue, &[vk::SubmitInfo::default().command_buffers(&commands)], vk::Fence::null())?;
            d.device_wait_idle()?;
            let from = d.map_memory(memory, 0, bytes, vk::MemoryMapFlags::empty())? as *const u8;
            let out = std::slice::from_raw_parts(from, bytes as usize).to_vec();
            d.free_command_buffers(self.pool, &commands);
            d.destroy_buffer(buffer, None);
            d.free_memory(memory, None);
            Ok(out)
        }
    }

    pub fn size(&self) -> [u32; 2] {
        self.surface.size
    }
}

impl Drop for Player {
    fn drop(&mut self) {
        // SAFETY: everything here was made in `new` or `resize` and is not used again.
        unsafe {
            let _ = self.device.device_wait_idle();
            drop_surface(&self.device, &self.surface);
            for frame in &self.frames {
                self.device.destroy_fence(frame.fence, None);
            }
            self.device.destroy_command_pool(self.pool, None);
            self.device.destroy_device(None);
            if let Some((utils, messenger)) = &self.debug {
                utils.destroy_debug_utils_messenger(*messenger, None);
            }
            self.instance.destroy_instance(None);
        }
    }
}

unsafe fn allocate(
    instance: &ash::Instance,
    physical: vk::PhysicalDevice,
    device: &ash::Device,
    needs: vk::MemoryRequirements,
    want: vk::MemoryPropertyFlags,
) -> Result<vk::DeviceMemory> {
    // SAFETY: the caller's handles are live.
    unsafe {
        let kinds = instance.get_physical_device_memory_properties(physical);
        let kind = (0..kinds.memory_type_count).find(|i| needs.memory_type_bits >> i & 1 == 1 && kinds.memory_types[*i as usize].property_flags.contains(want));
        let info = vk::MemoryAllocateInfo::default().allocation_size(needs.size).memory_type_index(kind.context("no memory of that kind")?);
        Ok(device.allocate_memory(&info, None)?)
    }
}

unsafe fn make_surface(instance: &ash::Instance, physical: vk::PhysicalDevice, d: &ash::Device, depth: vk::Format, size: [u32; 2]) -> Result<Surface> {
    ensure!(size[0] > 0 && size[1] > 0, "an empty surface");
    // SAFETY: the caller's handles are live.
    unsafe {
        let attachment = |format, store, last| {
            vk::AttachmentDescription::default()
                .format(format)
                .samples(vk::SampleCountFlags::TYPE_1)
                .load_op(vk::AttachmentLoadOp::CLEAR)
                .store_op(store)
                .stencil_load_op(vk::AttachmentLoadOp::CLEAR)
                .stencil_store_op(vk::AttachmentStoreOp::DONT_CARE)
                .final_layout(last)
        };
        let attachments = [
            attachment(COLOUR, vk::AttachmentStoreOp::STORE, vk::ImageLayout::TRANSFER_SRC_OPTIMAL),
            attachment(depth, vk::AttachmentStoreOp::DONT_CARE, vk::ImageLayout::DEPTH_STENCIL_ATTACHMENT_OPTIMAL),
        ];
        let colour = [vk::AttachmentReference { attachment: 0, layout: vk::ImageLayout::COLOR_ATTACHMENT_OPTIMAL }];
        let depth_ref = vk::AttachmentReference { attachment: 1, layout: vk::ImageLayout::DEPTH_STENCIL_ATTACHMENT_OPTIMAL };
        let subpasses = [vk::SubpassDescription::default().color_attachments(&colour).depth_stencil_attachment(&depth_ref)];
        let drawn =
            vk::PipelineStageFlags::COLOR_ATTACHMENT_OUTPUT | vk::PipelineStageFlags::EARLY_FRAGMENT_TESTS | vk::PipelineStageFlags::LATE_FRAGMENT_TESTS;
        let writes = vk::AccessFlags::COLOR_ATTACHMENT_WRITE | vk::AccessFlags::DEPTH_STENCIL_ATTACHMENT_WRITE;
        let dependencies = [
            vk::SubpassDependency {
                src_subpass: vk::SUBPASS_EXTERNAL,
                dst_subpass: 0,
                src_stage_mask: drawn | vk::PipelineStageFlags::TRANSFER,
                dst_stage_mask: drawn,
                src_access_mask: writes,
                dst_access_mask: writes | vk::AccessFlags::COLOR_ATTACHMENT_READ | vk::AccessFlags::DEPTH_STENCIL_ATTACHMENT_READ,
                dependency_flags: vk::DependencyFlags::empty(),
            },
            vk::SubpassDependency {
                src_subpass: 0,
                dst_subpass: vk::SUBPASS_EXTERNAL,
                src_stage_mask: vk::PipelineStageFlags::COLOR_ATTACHMENT_OUTPUT,
                dst_stage_mask: vk::PipelineStageFlags::TRANSFER,
                src_access_mask: vk::AccessFlags::COLOR_ATTACHMENT_WRITE,
                dst_access_mask: vk::AccessFlags::TRANSFER_READ,
                dependency_flags: vk::DependencyFlags::empty(),
            },
        ];
        let info = vk::RenderPassCreateInfo::default().attachments(&attachments).subpasses(&subpasses).dependencies(&dependencies);
        let pass = d.create_render_pass(&info, None)?;
        let image = |format, usage, aspects| -> Result<_> {
            let info = vk::ImageCreateInfo::default()
                .image_type(vk::ImageType::TYPE_2D)
                .format(format)
                .extent(vk::Extent3D { width: size[0], height: size[1], depth: 1 })
                .mip_levels(1)
                .array_layers(1)
                .samples(vk::SampleCountFlags::TYPE_1)
                .usage(usage);
            let image = d.create_image(&info, None)?;
            let memory = allocate(instance, physical, d, d.get_image_memory_requirements(image), vk::MemoryPropertyFlags::DEVICE_LOCAL)?;
            d.bind_image_memory(image, memory, 0)?;
            let range = vk::ImageSubresourceRange { aspect_mask: aspects, base_mip_level: 0, level_count: 1, base_array_layer: 0, layer_count: 1 };
            let info = vk::ImageViewCreateInfo::default().image(image).view_type(vk::ImageViewType::TYPE_2D).format(format).subresource_range(range);
            Ok((image, memory, d.create_image_view(&info, None)?))
        };
        let images = [
            image(COLOUR, vk::ImageUsageFlags::COLOR_ATTACHMENT | vk::ImageUsageFlags::TRANSFER_SRC, vk::ImageAspectFlags::COLOR)?,
            image(depth, vk::ImageUsageFlags::DEPTH_STENCIL_ATTACHMENT, vk::ImageAspectFlags::DEPTH | vk::ImageAspectFlags::STENCIL)?,
        ];
        let views = [images[0].2, images[1].2];
        let info = vk::FramebufferCreateInfo::default().render_pass(pass).attachments(&views).width(size[0]).height(size[1]).layers(1);
        Ok(Surface { size, pass, framebuffer: d.create_framebuffer(&info, None)?, images })
    }
}

unsafe fn drop_surface(d: &ash::Device, surface: &Surface) {
    // SAFETY: the caller has waited for the device.
    unsafe {
        d.destroy_framebuffer(surface.framebuffer, None);
        d.destroy_render_pass(surface.pass, None);
        for (image, memory, view) in surface.images {
            d.destroy_image_view(view, None);
            d.destroy_image(image, None);
            d.free_memory(memory, None);
        }
    }
}
