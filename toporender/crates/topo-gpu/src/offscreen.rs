//! Rendering without a window: a headless device, frame timing and readback.

use crate::renderer::{Gpu, GpuTile, Renderer, View};
use anyhow::{Context, Result, anyhow};

impl Gpu {
    /// A device with no surface, for off-screen rendering.
    pub fn headless() -> Result<Gpu> {
        pollster::block_on(async {
            let instance = wgpu::Instance::new(wgpu::InstanceDescriptor::new_without_display_handle());
            let adapter = instance
                .request_adapter(&wgpu::RequestAdapterOptions {
                    power_preference: wgpu::PowerPreference::HighPerformance,
                    // TOPO_GPU_SOFTWARE=1 picks a software rasteriser, to reproduce what emulators and CI see.
                    force_fallback_adapter: std::env::var_os("TOPO_GPU_SOFTWARE").is_some(),
                    ..Default::default()
                })
                .await
                .map_err(|e| anyhow!("no GPU adapter: {e}"))?;
            let (device, queue) = adapter.request_device(&wgpu::DeviceDescriptor::default()).await.context("requesting GPU device")?;
            Ok(Gpu { device, queue, pipeline_cache: None })
        })
    }
}

/// Average seconds per frame drawing to an off-screen target, waiting for the
/// GPU to finish each frame but without reading pixels back.
pub fn time_frames(gpu: &Gpu, renderer: &mut Renderer, view: &View, tiles: &[&GpuTile], frames: u32) -> Result<f64> {
    let size = wgpu::Extent3d { width: view.width, height: view.height, depth_or_array_layers: 1 };
    let desc = wgpu::TextureDescriptor {
        label: Some("output"),
        size,
        mip_level_count: 1,
        sample_count: 1,
        dimension: wgpu::TextureDimension::D2,
        format: wgpu::TextureFormat::Rgba8Unorm,
        usage: wgpu::TextureUsages::RENDER_ATTACHMENT,
        view_formats: &[],
    };
    let target = gpu.device.create_texture(&desc).create_view(&Default::default());
    let start = std::time::Instant::now();
    for _ in 0..frames {
        renderer.render(gpu, view, tiles, &target);
        gpu.device.poll(wgpu::PollType::wait_indefinitely()).map_err(|e| anyhow!("GPU poll failed: {e}"))?;
    }
    Ok(start.elapsed().as_secs_f64() / frames as f64)
}

/// Render off-screen and read the pixels back as RGBA.
pub fn render_rgba(gpu: &Gpu, renderer: &mut Renderer, view: &View, tiles: &[&GpuTile]) -> Result<Vec<u8>> {
    let size = wgpu::Extent3d { width: view.width, height: view.height, depth_or_array_layers: 1 };
    let desc = wgpu::TextureDescriptor {
        label: Some("output"),
        size,
        mip_level_count: 1,
        sample_count: 1,
        dimension: wgpu::TextureDimension::D2,
        format: wgpu::TextureFormat::Rgba8Unorm,
        usage: wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::COPY_SRC,
        view_formats: &[],
    };
    let texture = gpu.device.create_texture(&desc);
    renderer.render(gpu, view, tiles, &texture.create_view(&Default::default()));
    // Rows are padded to the copy alignment.
    let stride = (view.width * 4).next_multiple_of(wgpu::COPY_BYTES_PER_ROW_ALIGNMENT);
    let buffer = gpu.device.create_buffer(&wgpu::BufferDescriptor {
        label: Some("readback"),
        size: stride as u64 * view.height as u64,
        usage: wgpu::BufferUsages::COPY_DST | wgpu::BufferUsages::MAP_READ,
        mapped_at_creation: false,
    });
    let mut enc = gpu.device.create_command_encoder(&Default::default());
    enc.copy_texture_to_buffer(
        texture.as_image_copy(),
        wgpu::TexelCopyBufferInfo { buffer: &buffer, layout: wgpu::TexelCopyBufferLayout { offset: 0, bytes_per_row: Some(stride), rows_per_image: None } },
        size,
    );
    gpu.queue.submit([enc.finish()]);
    let slice = buffer.slice(..);
    slice.map_async(wgpu::MapMode::Read, |_| {});
    gpu.device.poll(wgpu::PollType::wait_indefinitely()).map_err(|e| anyhow!("GPU poll failed: {e}"))?;
    let data = slice.get_mapped_range().map_err(|e| anyhow!("mapping readback buffer: {e}"))?;
    let mut out = Vec::with_capacity(view.width as usize * view.height as usize * 4);
    for row in data.chunks_exact(stride as usize) {
        out.extend_from_slice(&row[..view.width as usize * 4]);
    }
    Ok(out)
}
