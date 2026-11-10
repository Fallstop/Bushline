//! Interactive viewer for a topo pack: drag to pan, wheel or pinch to zoom.
//! The same code runs on the desktop and, compiled to WebAssembly, in a browser.

use anyhow::{Context, Result, anyhow};
use std::collections::HashMap;
use std::sync::Arc;
use topo_gpu::Gpu;
use topo_view::MapView;
use winit::application::ApplicationHandler;
use winit::dpi::PhysicalPosition;
use winit::event::{ElementState, MouseButton, MouseScrollDelta, TouchPhase, WindowEvent};
use winit::event_loop::{ActiveEventLoop, EventLoop, EventLoopProxy};
use winit::window::{Window, WindowId};

struct State {
    window: Arc<Window>,
    instance: wgpu::Instance,
    /// `None` between Android's suspend and resume, when there is no window to draw to.
    surface: Option<wgpu::Surface<'static>>,
    config: wgpu::SurfaceConfiguration,
    gpu: Gpu,
    map: MapView,
    cursor: PhysicalPosition<f64>,
    dragging: bool,
    touches: HashMap<u64, PhysicalPosition<f64>>,
    frames: u32,
    since: web_time::Instant,
    bench: Option<Bench>,
    bench_scale: f32,
    /// Input counts as motion until this instant.
    moving_until: web_time::Instant,
}

/// Plate resolution while the map is being dragged or zoomed.
const MOVING_SCALE: f32 = 0.7;

/// Benchmark mode: the camera flies a fixed loop, drawing as fast as the
/// display allows, and the log reports frame times.
struct Bench {
    home: topo_core::geom::Pt,
    started: web_time::Instant,
    last: web_time::Instant,
    /// Seconds between presents, and seconds spent in `draw`, since the last report.
    gaps: Vec<f64>,
    cpu: f64,
}

/// A debug setting: `adb shell setprop debug.toporender.<name> <n>` on Android,
/// `TOPO_<NAME>=<n>` elsewhere. Zero when unset.
fn setting(name: &str) -> u32 {
    #[cfg(target_os = "android")]
    {
        let key = std::ffi::CString::new(format!("debug.toporender.{name}")).unwrap_or_default();
        let mut value = [0u8; 92];
        let n = unsafe { __system_property_get(key.as_ptr(), value.as_mut_ptr().cast()) };
        return std::str::from_utf8(&value[..n.max(0) as usize]).ok().and_then(|v| v.trim().parse().ok()).unwrap_or(0);
    }
    #[cfg(not(target_os = "android"))]
    std::env::var(format!("TOPO_{}", name.to_uppercase())).ok().and_then(|v| v.parse().ok()).unwrap_or(0)
}

/// Benchmark mode is on when the `bench` setting is 1.
fn bench_requested() -> bool {
    setting("bench") == 1
}

async fn init(window: Arc<Window>, pack: Vec<u8>) -> Result<State> {
    // In a browser this falls back to WebGL2 when WebGPU has no adapter.
    let instance = wgpu::util::new_instance_with_webgpu_detection(wgpu::InstanceDescriptor::new_without_display_handle()).await;
    let surface = instance.create_surface(window.clone()).context("creating surface")?;
    let adapter = instance
        .request_adapter(&wgpu::RequestAdapterOptions {
            compatible_surface: Some(&surface),
            power_preference: wgpu::PowerPreference::HighPerformance,
            ..Default::default()
        })
        .await
        .map_err(|e| anyhow!("no GPU adapter: {e}"))?;
    // WebGL2 and old GLES get the reduced limit set; the renderer stays within it.
    let required_limits = wgpu::Limits::downlevel_webgl2_defaults().using_resolution(adapter.limits());
    let (device, queue) = adapter.request_device(&wgpu::DeviceDescriptor { required_limits, ..Default::default() }).await.context("requesting device")?;
    let size = window.inner_size();
    let caps = surface.get_capabilities(&adapter);
    // The renderer writes display-ready bytes, so the surface must not re-encode them.
    let format = caps.formats.iter().copied().find(|f| !f.is_srgb()).unwrap_or(caps.formats[0]);
    let config = wgpu::SurfaceConfiguration {
        usage: wgpu::TextureUsages::RENDER_ATTACHMENT,
        format,
        width: size.width.max(1),
        height: size.height.max(1),
        // Benchmarks should not be capped at the refresh rate where the platform allows.
        present_mode: if bench_requested() { wgpu::PresentMode::AutoNoVsync } else { wgpu::PresentMode::AutoVsync },
        desired_maximum_frame_latency: 2,
        alpha_mode: caps.alpha_modes[0],
        // If only sRGB formats exist, draw through a non-sRGB view of one.
        view_formats: if format.is_srgb() { vec![format.remove_srgb_suffix()] } else { vec![] },
        color_space: wgpu::SurfaceColorSpace::Auto,
    };
    surface.configure(&device, &config);
    log(&format!("rendering with {:?} on {}", adapter.get_info().backend, adapter.get_info().name));
    let gpu = Gpu { device, queue };
    let map = MapView::new(&gpu, format.remove_srgb_suffix(), pack)?;
    let now = web_time::Instant::now();
    let bench = bench_requested().then(|| Bench { home: map.center, started: now, last: now, gaps: Vec::new(), cpu: 0.0 });
    if bench.is_some() {
        let skip = setting("skip");
        topo_gpu::renderer::SKIP.store(skip, std::sync::atomic::Ordering::Relaxed);
        log(&format!("benchmark mode, present mode {:?}, skip mask {skip}", config.present_mode));
    }
    Ok(State {
        window,
        instance,
        surface: Some(surface),
        config,
        gpu,
        map,
        cursor: PhysicalPosition::new(0.0, 0.0),
        dragging: false,
        touches: HashMap::new(),
        frames: 0,
        since: web_time::Instant::now(),
        bench,
        bench_scale: match setting("scale") {
            0 => 1.0,
            pct => pct as f32 / 100.0,
        },
        moving_until: now,
    })
}

impl State {
    fn size(&self) -> (f64, f64) {
        (self.config.width as f64, self.config.height as f64)
    }

    fn draw(&mut self) {
        use wgpu::CurrentSurfaceTexture as T;
        let Some(surface) = &self.surface else { return };
        let frame = match surface.get_current_texture() {
            T::Success(f) | T::Suboptimal(f) => f,
            // Reconfigure and try again next frame, or the map would stay stale until the next input.
            T::Outdated => {
                surface.configure(&self.gpu.device, &self.config);
                return self.window.request_redraw();
            }
            // A lost surface has to be made again from the window.
            T::Lost => {
                // Drop the old one first: a window can back only one surface at a time.
                self.surface = None;
                self.surface = self.instance.create_surface(self.window.clone()).inspect_err(|e| log(&format!("recreating surface: {e}"))).ok();
                if let Some(surface) = &self.surface {
                    surface.configure(&self.gpu.device, &self.config);
                    self.window.request_redraw();
                }
                return;
            }
            T::Timeout => return self.window.request_redraw(),
            _ => return,
        };
        let view = frame.texture.create_view(&wgpu::TextureViewDescriptor { format: Some(self.config.format.remove_srgb_suffix()), ..Default::default() });
        if let Some(b) = &self.bench {
            // A circle of 3 km radius every 20 s, zooming between 2 and 10 m per pixel every 13 s.
            let t = b.started.elapsed().as_secs_f64();
            let (sn, cs) = (t * std::f64::consts::TAU / 20.0).sin_cos();
            self.map.center = topo_core::geom::Pt::new(b.home.x + 3000.0 * cs, b.home.y + 3000.0 * sn);
            self.map.units_per_px = 6.0 + 4.0 * (t * std::f64::consts::TAU / 13.0).sin();
        }
        let began = web_time::Instant::now();
        // Reduced plate resolution while the map moves; one full-quality frame once it settles.
        let moving = began < self.moving_until;
        let scale = match &self.bench {
            Some(_) => self.bench_scale,
            None if moving => MOVING_SCALE,
            None => 1.0,
        };
        // Keep drawing while tiles arrive or the map is still moving.
        if self.map.draw(&self.gpu, &view, self.config.width, self.config.height, scale) || moving {
            self.window.request_redraw();
        }
        self.gpu.queue.present(frame);
        if let Some(b) = &mut self.bench {
            b.cpu += began.elapsed().as_secs_f64();
            b.gaps.push(b.last.elapsed().as_secs_f64());
            b.last = web_time::Instant::now();
            if b.gaps.len() >= 240 {
                b.gaps.sort_by(|x, y| x.total_cmp(y));
                let n = b.gaps.len();
                let mean = b.gaps.iter().sum::<f64>() / n as f64;
                log(&format!(
                    "bench {}x{}: {:.1} fps, frame mean {:.2} ms, median {:.2}, p95 {:.2}, worst {:.2}; draw call work {:.2} ms; {} tiles loaded, {} failed",
                    self.config.width,
                    self.config.height,
                    1.0 / mean,
                    mean * 1e3,
                    b.gaps[n / 2] * 1e3,
                    b.gaps[n * 95 / 100] * 1e3,
                    b.gaps[n - 1] * 1e3,
                    b.cpu / n as f64 * 1e3,
                    self.map.tile_counts().0,
                    self.map.tile_counts().1
                ));
                b.gaps.clear();
                b.cpu = 0.0;
            }
            return self.window.request_redraw();
        }
        self.frames += 1;
        let dt = self.since.elapsed().as_secs_f64();
        if dt > 2.0 {
            log(&format!("{:.0} fps at {}x{}, {:.2} m per pixel", self.frames as f64 / dt, self.config.width, self.config.height, self.map.units_per_px));
            (self.frames, self.since) = (0, web_time::Instant::now());
        }
    }

    fn event(&mut self, event: WindowEvent, el: &ActiveEventLoop) {
        let (w, h) = self.size();
        match event {
            WindowEvent::CloseRequested => el.exit(),
            WindowEvent::Resized(s) => {
                (self.config.width, self.config.height) = (s.width.max(1), s.height.max(1));
                if let Some(surface) = &self.surface {
                    surface.configure(&self.gpu.device, &self.config);
                }
            }
            WindowEvent::RedrawRequested => return self.draw(),
            WindowEvent::CursorMoved { position, .. } => {
                let dragged = self.dragging;
                if dragged {
                    self.map.pan(position.x - self.cursor.x, position.y - self.cursor.y);
                }
                self.cursor = position;
                // A pointer merely passing over the map changes nothing.
                if !dragged {
                    return;
                }
            }
            WindowEvent::MouseInput { state, button: MouseButton::Left, .. } => {
                self.dragging = state == ElementState::Pressed;
                return;
            }
            WindowEvent::MouseWheel { delta, .. } => {
                let steps = match delta {
                    MouseScrollDelta::LineDelta(_, y) => y as f64,
                    MouseScrollDelta::PixelDelta(p) => p.y / 60.0,
                };
                self.map.zoom_at(1.2f64.powf(steps), self.cursor.x, self.cursor.y, w, h);
            }
            WindowEvent::PinchGesture { delta, .. } => self.map.zoom_at(1.0 + delta, self.cursor.x, self.cursor.y, w, h),
            WindowEvent::Touch(t) => {
                let before: Vec<_> = self.touches.values().copied().collect();
                match t.phase {
                    TouchPhase::Started | TouchPhase::Moved => {
                        self.touches.insert(t.id, t.location);
                    }
                    TouchPhase::Ended | TouchPhase::Cancelled => {
                        self.touches.remove(&t.id);
                    }
                }
                let after: Vec<_> = self.touches.values().copied().collect();
                if t.phase == TouchPhase::Moved && before.len() == after.len() {
                    let mid = |v: &[PhysicalPosition<f64>]| {
                        (v.iter().map(|p| p.x).sum::<f64>() / v.len() as f64, v.iter().map(|p| p.y).sum::<f64>() / v.len() as f64)
                    };
                    let ((bx, by), (ax, ay)) = (mid(&before), mid(&after));
                    self.map.pan(ax - bx, ay - by);
                    if after.len() == 2 {
                        let span = |v: &[PhysicalPosition<f64>]| (v[0].x - v[1].x).hypot(v[0].y - v[1].y).max(1.0);
                        self.map.zoom_at(span(&after) / span(&before), ax, ay, w, h);
                    }
                }
            }
            _ => return,
        }
        self.moving_until = web_time::Instant::now() + std::time::Duration::from_millis(150);
        self.window.request_redraw();
    }
}

fn log(msg: &str) {
    #[cfg(target_arch = "wasm32")]
    web_sys::console::log_1(&msg.into());
    #[cfg(target_os = "android")]
    {
        // stderr goes nowhere on Android; write to logcat.
        let text = std::ffi::CString::new(msg).unwrap_or_default();
        unsafe { __android_log_write(4, c"toporender".as_ptr(), text.as_ptr()) };
    }
    #[cfg(not(any(target_arch = "wasm32", target_os = "android")))]
    eprintln!("{msg}");
}

#[cfg(target_os = "android")]
unsafe extern "C" {
    fn __android_log_write(prio: std::ffi::c_int, tag: *const std::ffi::c_char, text: *const std::ffi::c_char) -> std::ffi::c_int;
    fn __system_property_get(name: *const std::ffi::c_char, value: *mut std::ffi::c_char) -> std::ffi::c_int;
}

/// Android entry point: shows the pack bundled as the asset `map.tpk`.
#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
fn android_main(app: winit::platform::android::activity::AndroidApp) {
    use winit::platform::android::EventLoopBuilderExtAndroid;
    let pack = app.asset_manager().open(c"map.tpk").and_then(|mut a| a.buffer().ok().map(<[u8]>::to_vec));
    let Some(pack) = pack else { return log("asset map.tpk is missing") };
    let el = match EventLoop::<State>::with_user_event().with_android_app(app).build() {
        Ok(el) => el,
        Err(e) => return log(&format!("event loop: {e}")),
    };
    if let Err(e) = run_on(el, pack) {
        log(&format!("{e:#}"));
    }
}

struct App {
    pack: Option<Vec<u8>>,
    proxy: EventLoopProxy<State>,
    state: Option<State>,
}

impl ApplicationHandler<State> for App {
    fn resumed(&mut self, el: &ActiveEventLoop) {
        if let Some(s) = &mut self.state {
            // Android hands back a new native window after every pause.
            match s.instance.create_surface(s.window.clone()) {
                Ok(surface) => {
                    surface.configure(&s.gpu.device, &s.config);
                    s.surface = Some(surface);
                    s.window.request_redraw();
                }
                Err(e) => log(&format!("recreating surface: {e}")),
            }
            return;
        }
        let Some(pack) = self.pack.take() else { return };
        #[allow(unused_mut)]
        let mut attrs = Window::default_attributes().with_title("Topo50 vector");
        #[cfg(target_arch = "wasm32")]
        {
            use wasm_bindgen::JsCast;
            use winit::platform::web::WindowAttributesExtWebSys;
            let canvas = web_sys::window()
                .and_then(|w| w.document())
                .and_then(|d| d.get_element_by_id("map"))
                .and_then(|e| e.dyn_into::<web_sys::HtmlCanvasElement>().ok());
            attrs = attrs.with_canvas(canvas);
        }
        let window = Arc::new(el.create_window(attrs).expect("window"));
        let proxy = self.proxy.clone();
        // Device setup is asynchronous; the browser cannot block on it.
        let start = async move {
            match init(window, pack).await {
                Ok(state) => drop(proxy.send_event(state)),
                Err(e) => log(&format!("start failed: {e:#}")),
            }
        };
        #[cfg(target_arch = "wasm32")]
        wasm_bindgen_futures::spawn_local(start);
        #[cfg(not(target_arch = "wasm32"))]
        pollster::block_on(start);
    }

    fn suspended(&mut self, _: &ActiveEventLoop) {
        // Android destroys the native window on pause; the surface must not outlive it.
        if let Some(s) = &mut self.state {
            s.surface = None;
        }
    }

    fn user_event(&mut self, _: &ActiveEventLoop, state: State) {
        state.window.request_redraw();
        self.state = Some(state);
    }

    fn window_event(&mut self, el: &ActiveEventLoop, _: WindowId, event: WindowEvent) {
        if let Some(s) = &mut self.state {
            s.event(event, el);
        }
    }
}

/// Open a window (or bind the page's `#map` canvas) showing `pack`.
pub fn run(pack: Vec<u8>) -> Result<()> {
    run_on(EventLoop::<State>::with_user_event().build()?, pack)
}

fn run_on(el: EventLoop<State>, pack: Vec<u8>) -> Result<()> {
    let app = App { pack: Some(pack), proxy: el.create_proxy(), state: None };
    #[cfg(target_arch = "wasm32")]
    {
        use winit::platform::web::EventLoopExtWebSys;
        el.spawn_app(app);
    }
    #[cfg(not(target_arch = "wasm32"))]
    {
        let mut app = app;
        el.run_app(&mut app)?;
    }
    Ok(())
}

/// Browser entry point: pass the bytes of a pack file.
#[cfg(target_arch = "wasm32")]
#[wasm_bindgen::prelude::wasm_bindgen]
pub fn start(pack: Vec<u8>) {
    console_error_panic_hook::set_once();
    if let Err(e) = run(pack) {
        log(&format!("{e:#}"));
    }
}
