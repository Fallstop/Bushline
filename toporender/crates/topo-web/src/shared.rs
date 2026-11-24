//! Drawing inside the page's own WebGL2 context (MapLibre's), so a frame
//! never crosses between contexts: wgpu prints the plates and composes them
//! into a texture of that context, and one blended full-screen draw puts the
//! texture into whatever framebuffer the map has bound.
//!
//! wgpu shares the context with the map, so this runs only inside the map's
//! custom-layer `render` call: the map unbinds its vertex array before it and
//! restores the state it tracks after it. What it does not track (sampler
//! objects, row lengths, the scissor test), `finish` puts back.

use glow::HasContext;
use topo_gpu::Gpu;
use wasm_bindgen::{JsCast, JsValue};
use web_sys::{WebGl2RenderingContext as Gl, WebGlFramebuffer};
use wgpu::hal::{api::Gles, gles};

/// Texture units wgpu may leave a sampler object bound to.
const SAMPLER_UNITS: u32 = 8;

const BLIT_VS: &str = "#version 300 es
void main() {
  vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
  gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}";
// wgpu's textures hold the top row first, the framebuffer the bottom row.
const BLIT_FS: &str = "#version 300 es
precision mediump float;
uniform sampler2D frame;
out vec4 colour;
void main() {
  ivec2 p = ivec2(gl_FragCoord.xy);
  colour = texelFetch(frame, ivec2(p.x, textureSize(frame, 0).y - 1 - p.y), 0);
}";

struct Frame {
    size: [u32; 2],
    view: wgpu::TextureView,
    raw: glow::Texture,
    _texture: wgpu::Texture,
}

pub(crate) struct Shared {
    gl: Gl,
    frame: Option<Frame>,
    program: Option<glow::Program>,
}

impl Shared {
    /// An adapter over the WebGL2 context `canvas` already has.
    pub fn adapter(canvas: &web_sys::HtmlCanvasElement) -> Result<(wgpu::Adapter, Shared), JsValue> {
        let gl: Gl = canvas.get_context("webgl2")?.ok_or("the map has no WebGL2 context")?.dyn_into()?;
        let mut desc = wgpu::InstanceDescriptor::new_without_display_handle();
        desc.backends = wgpu::Backends::GL;
        let instance = wgpu::Instance::new(desc);
        // SAFETY: the context outlives the layer: it is the map's, and the layer goes with the map.
        let exposed = unsafe { gles::Adapter::new_external(gl.clone(), Default::default()) }.ok_or("WebGL2 context not usable by wgpu")?;
        let adapter = unsafe { instance.create_adapter_from_hal(exposed) };
        Ok((adapter, Shared { gl, frame: None, program: None }))
    }

    /// Open the device. Changes GL state, so only inside the map's `render`.
    pub fn device(adapter: &wgpu::Adapter) -> Result<Gpu, JsValue> {
        let required_limits = wgpu::Limits::downlevel_webgl2_defaults().using_resolution(adapter.limits());
        let mut request = std::pin::pin!(adapter.request_device(&wgpu::DeviceDescriptor { required_limits, ..Default::default() }));
        // A GL device is made synchronously; the future is already resolved.
        let mut cx = std::task::Context::from_waker(std::task::Waker::noop());
        match request.as_mut().poll(&mut cx) {
            std::task::Poll::Ready(Ok((device, queue))) => Ok(Gpu { device, queue, pipeline_cache: None }),
            std::task::Poll::Ready(Err(e)) => Err(e.to_string().into()),
            std::task::Poll::Pending => Err("WebGL2 device not ready".into()),
        }
    }

    /// Call first in a frame: returns the framebuffer the map is drawing
    /// into, and restores the pixel-store settings wgpu set once and relies on.
    pub fn begin(&self) -> Option<WebGlFramebuffer> {
        self.gl.pixel_storei(Gl::UNPACK_ALIGNMENT, 1);
        self.gl.pixel_storei(Gl::PACK_ALIGNMENT, 1);
        self.gl.get_parameter(Gl::FRAMEBUFFER_BINDING).ok().and_then(|f| f.dyn_into().ok())
    }

    /// Put back the state wgpu (and `begin`) change and the map does not
    /// track, on a frame that draws nothing: the map's texture uploads go
    /// wrong otherwise. `finish` does the same after drawing.
    pub fn reset(&self, framebuffer: Option<&WebGlFramebuffer>) {
        let gl = &self.gl;
        gl.bind_framebuffer(Gl::FRAMEBUFFER, framebuffer);
        gl.bind_vertex_array(None);
        gl.use_program(None);
        for unit in 0..SAMPLER_UNITS {
            gl.bind_sampler(unit, None);
        }
        gl.disable(Gl::SCISSOR_TEST);
        gl.color_mask(true, true, true, true);
        for (key, value) in
            [(Gl::UNPACK_ROW_LENGTH, 0), (Gl::UNPACK_IMAGE_HEIGHT, 0), (Gl::PACK_ROW_LENGTH, 0), (Gl::PACK_ALIGNMENT, 4), (Gl::UNPACK_ALIGNMENT, 4)]
        {
            gl.pixel_storei(key, value);
        }
    }

    /// The texture a `size` frame is composed into.
    pub fn target(&mut self, gpu: &Gpu, size: [u32; 2]) -> &wgpu::TextureView {
        if self.frame.as_ref().is_none_or(|f| f.size != size) {
            let texture = gpu.device.create_texture(&wgpu::TextureDescriptor {
                label: Some("topo frame"),
                size: wgpu::Extent3d { width: size[0], height: size[1], depth_or_array_layers: 1 },
                mip_level_count: 1,
                sample_count: 1,
                dimension: wgpu::TextureDimension::D2,
                format: wgpu::TextureFormat::Rgba8Unorm,
                usage: wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::TEXTURE_BINDING,
                view_formats: &[],
            });
            // SAFETY: only reads the GL name of a texture this layer owns.
            let raw = match unsafe { texture.as_hal::<Gles>() }.map(|t| match t.inner {
                gles::TextureInner::Texture { raw, .. } => Some(raw),
                _ => None,
            }) {
                Some(Some(raw)) => raw,
                _ => unreachable!("a sampled 2D texture on GL is a GL texture"),
            };
            self.frame = Some(Frame { size, view: texture.create_view(&Default::default()), raw, _texture: texture });
        }
        &self.frame.as_ref().unwrap().view
    }

    /// Draw the composed frame, premultiplied, over `framebuffer` (from
    /// `begin`), then put back the state the map does not track.
    pub fn finish(&mut self, gpu: &Gpu, framebuffer: Option<&WebGlFramebuffer>) {
        let Some(frame) = &self.frame else { return };
        // SAFETY: GL calls on the context wgpu was made from, between its submissions.
        let Some(device) = (unsafe { gpu.device.as_hal::<Gles>() }) else { return };
        let gl = device.context().lock();
        unsafe {
            let program = match self.program {
                Some(p) => p,
                None => match link(gl) {
                    Ok(p) => *self.program.insert(p),
                    Err(e) => {
                        web_sys::console::error_1(&format!("vector Topo blit: {e}").into());
                        return;
                    }
                },
            };
            match framebuffer {
                Some(f) => gl.bind_external_framebuffer(glow::FRAMEBUFFER, f),
                None => gl.bind_framebuffer(glow::FRAMEBUFFER, None),
            }
            gl.viewport(0, 0, frame.size[0] as i32, frame.size[1] as i32);
            gl.bind_vertex_array(None);
            gl.use_program(Some(program));
            gl.active_texture(glow::TEXTURE0);
            gl.bind_texture(glow::TEXTURE_2D, Some(frame.raw));
            gl.disable(glow::DEPTH_TEST);
            gl.disable(glow::STENCIL_TEST);
            gl.disable(glow::SCISSOR_TEST);
            gl.disable(glow::CULL_FACE);
            gl.color_mask(true, true, true, true);
            gl.enable(glow::BLEND);
            gl.blend_equation(glow::FUNC_ADD);
            gl.blend_func(glow::ONE, glow::ONE_MINUS_SRC_ALPHA);
            gl.draw_arrays(glow::TRIANGLES, 0, 3);
            for unit in 0..SAMPLER_UNITS {
                gl.bind_sampler(unit, None);
            }
            gl.pixel_store_i32(glow::UNPACK_ROW_LENGTH, 0);
            gl.pixel_store_i32(glow::UNPACK_IMAGE_HEIGHT, 0);
            gl.pixel_store_i32(glow::PACK_ROW_LENGTH, 0);
            gl.pixel_store_i32(glow::PACK_ALIGNMENT, 4);
            gl.pixel_store_i32(glow::UNPACK_ALIGNMENT, 4);
            gl.use_program(None);
        }
    }
}

unsafe fn link(gl: &glow::Context) -> Result<glow::Program, String> {
    unsafe {
        let program = gl.create_program()?;
        for (kind, src) in [(glow::VERTEX_SHADER, BLIT_VS), (glow::FRAGMENT_SHADER, BLIT_FS)] {
            let shader = gl.create_shader(kind)?;
            gl.shader_source(shader, src);
            gl.compile_shader(shader);
            if !gl.get_shader_compile_status(shader) {
                return Err(gl.get_shader_info_log(shader));
            }
            gl.attach_shader(program, shader);
            gl.delete_shader(shader);
        }
        gl.link_program(program);
        if !gl.get_program_link_status(program) {
            return Err(gl.get_program_info_log(program));
        }
        Ok(program)
    }
}
