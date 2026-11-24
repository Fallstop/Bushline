//! wgpu on a Vulkan device it did not make.

use crate::host::Device;
use crate::pipelines::Pipelines;
use crate::{Priority, log};
use anyhow::{Context, Result};
use ash::vk::{self, Handle};
use topo_gpu::Gpu;
use wgpu::hal::api::Vulkan;

/// Take wgpu onto MapLibre's own instance and device, which stay MapLibre's. Compiled pipelines are
/// kept in `cache_dir`, when there is one.
pub(crate) unsafe fn adopt(device: &Device, sdk: u32, cache_dir: Option<&std::path::Path>) -> Result<(Gpu, ash::Device, Option<Pipelines>)> {
    use wgpu::hal::vulkan;
    unsafe {
        let entry = ash::Entry::load().context("loading Vulkan")?;
        let instance = ash::Instance::load(entry.static_fn(), vk::Instance::from_raw(device.instance));
        let hal_instance = vulkan::Instance::from_raw(
            entry,
            instance.clone(),
            device.api_version,
            sdk,
            None,
            vec![ash::khr::surface::NAME, ash::khr::android_surface::NAME],
            wgpu::InstanceFlags::empty(),
            wgpu::MemoryBudgetThresholds::default(),
            false,
            // MapLibre destroys its instance and device; wgpu must not.
            Some(Box::new(|| {})),
        )?;
        let exposed = hal_instance.expose_adapter(vk::PhysicalDevice::from_raw(device.physical_device)).context("the GPU is not usable by the renderer")?;
        let raw = ash::Device::load(instance.fp_v1_0(), vk::Device::from_raw(device.device));
        let limits = wgpu::Limits::downlevel_webgl2_defaults().using_resolution(exposed.capabilities.limits.clone());
        let hints = wgpu::MemoryHints::MemoryUsage;
        // MapLibre enables the swapchain extension and nothing the renderer needs beyond Vulkan 1.1;
        // a pipeline cache is core Vulkan.
        let features = wgpu::Features::PIPELINE_CACHE;
        let open = exposed.adapter.device_from_raw(
            raw.clone(),
            Some(Box::new(|| {})),
            &[ash::khr::swapchain::NAME],
            features,
            &limits,
            &hints,
            device.queue_family,
            0,
        )?;
        let info = exposed.info.clone();
        let wgpu_instance = wgpu::Instance::from_hal::<Vulkan>(hal_instance);
        let adapter = wgpu_instance.create_adapter_from_hal(exposed);
        let descriptor = wgpu::DeviceDescriptor { required_features: features, required_limits: limits, memory_hints: hints, ..Default::default() };
        let (device, queue) = adapter.create_device_from_hal(open, &descriptor)?;
        let pipelines = cache_dir.and_then(|dir| Pipelines::open(&device, &info, dir));
        log(Priority::Info, &format!("drawing on MapLibre's Vulkan device: {}", info.name));
        Ok((Gpu { device, queue, pipeline_cache: pipelines.as_ref().map(|p| p.cache.clone()) }, raw, pipelines))
    }
}
