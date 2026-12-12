//! Browser bindings: the layer the page draws through, and the functions its
//! tile workers call.

use crate::camera::{Fit, Mercator};
use crate::shared::Shared;
use crate::source::{DecodeStats, NetStats, WorkerSource};
use std::cell::RefCell;
use std::collections::{HashMap, HashSet};
use std::sync::{Arc, Mutex};
use topo_core::geom::{BBox, Pt};
use topo_gpu::Gpu;
use topo_pack::{Entry, Header};
use topo_view::{Key, MapView};
use wasm_bindgen::JsCast;
use wasm_bindgen::prelude::*;
use web_sys::WebGlFramebuffer;

fn js_err(e: impl std::fmt::Display) -> JsValue {
    JsValue::from_str(&e.to_string())
}

/// Where frames go.
enum Output {
    /// Into the map's own WebGL2 context (see `shared`).
    Shared(Shared),
    /// WebGPU: onto a canvas of its own, which the page copies into its map.
    Canvas { canvas: web_sys::HtmlCanvasElement, surface: wgpu::Surface<'static>, config: wgpu::SurfaceConfiguration },
}

/// A shared context's device is opened in the first frame: opening it
/// changes GL state, which the map restores only around its `render` call.
enum State {
    Waiting(Box<(wgpu::Adapter, Arc<Header>, WorkerSource)>),
    Ready { gpu: Gpu, map: Box<MapView> },
    Failed,
}

/// A second pack for the zoomed-out scales (Topo250), drawn instead of the
/// main one when the page asks: generalised for those scales, and far
/// lighter than the main pack's overview levels.
struct Overview {
    header: Arc<Header>,
    keys: HashSet<Key>,
    map: Box<MapView>,
    net: std::rc::Rc<std::cell::Cell<NetStats>>,
}

/// The vector Topo layer, drawn from a MapLibre custom layer.
#[wasm_bindgen]
pub struct TopoLayer {
    output: Output,
    state: State,
    /// The pixel format maps draw for.
    format: wgpu::TextureFormat,
    overview: Option<Overview>,
    /// Whether the page wants the overview pack now, and which pack the last frame drew.
    want_overview: bool,
    local_levels: bool,
    drew_overview: bool,
    /// The widest view drawn, ground metres per pixel, whatever the packs reach.
    max_upp: f64,
    /// See `set_load_ahead`.
    load_ahead: bool,
    /// The last frame's ground metres per pixel, and when it was drawn.
    zoomed: Option<(f64, web_time::Instant)>,
    /// Octaves of scale covered since the zoom was last slow or still.
    zoom_run: f64,
    extent: [f64; 4],
    backend: String,
    decoded: DecodeStats,
    net: std::rc::Rc<std::cell::Cell<NetStats>>,
    /// The last frame's ground metres per pixel and size, for `hud`.
    view: (f64, [u32; 2]),
    /// Asks the page for another frame.
    on_tile: js_sys::Function,
    /// What the shared frame texture last showed.
    last: Option<Shown>,
    /// Each drawn tile's projection fit, by its centre.
    fits: RefCell<HashMap<[u64; 2], Fit>>,
    /// The last frame's milliseconds in `update`, `render_shown` and `finish`.
    timing: [f64; 3],
    header: Arc<Header>,
    keys: HashSet<Key>,
    /// The first device error (validation, out of memory, device lost), for the page to report.
    error: Errors,
    /// Views at or closer than this many ground metres per pixel draw
    /// single-sampled plates; 0 never does.
    single_sample_upp: f64,
}

type Errors = Arc<Mutex<Option<String>>>;
/// A frame's camera, size, plate scale, pack (overview or not) and drawn tiles' generation.
type Shown = ([f64; 6], [u32; 2], u32, bool, u64);

/// Keep the first error a device reports; later ones are usually its consequences.
fn watch(device: &wgpu::Device, errors: &Errors) {
    let e = errors.clone();
    device.on_uncaptured_error(Arc::new(move |err: wgpu::Error| {
        e.lock().unwrap().get_or_insert_with(|| format!("GPU error: {err}"));
    }));
    let e = errors.clone();
    device.set_device_lost_callback(move |reason, message| {
        e.lock().unwrap().get_or_insert_with(|| format!("GPU device lost ({reason:?}): {message}"));
    });
}

/// A zoom faster than `FAST_ZOOM` octaves of scale a second that has covered
/// more than `FAST_RUN` octaves asks for no tiles until it slows. A pack level
/// spans one or two octaves, and a tile takes a quarter of a second at best
/// to fetch, decode and upload.
const FAST_ZOOM: f64 = 1.5;
const FAST_RUN: f64 = 1.1;

/// `view_state` codes.
const VIEW_OK: f64 = 0.0;
const VIEW_TOO_WIDE: f64 = 1.0;
const VIEW_OUTSIDE: f64 = 2.0;

/// `render` result bits.
const DREW: u32 = 1;
const LOADING: u32 = 2;
const TOO_WIDE: u32 = 4;
const SHARED: u32 = 8;
const FAILED: u32 = 16;

fn new_map(format: wgpu::TextureFormat, header: Arc<Header>, source: WorkerSource) -> Box<MapView> {
    let mut map = MapView::with_source(format, header, Box::new(source));
    map.set_transparent(true);
    Box::new(map)
}

fn describe(adapter: &wgpu::Adapter) -> String {
    format!("{:?} on {}", adapter.get_info().backend, adapter.get_info().name)
}

/// A WebGPU device drawing onto `canvas`.
async fn webgpu_output(canvas: &web_sys::HtmlCanvasElement, error: &Errors) -> Result<(Output, Gpu, wgpu::TextureFormat, String), JsValue> {
    let mut desc = wgpu::InstanceDescriptor::new_without_display_handle();
    desc.backends = wgpu::Backends::BROWSER_WEBGPU;
    let instance = wgpu::Instance::new(desc);
    let surface = instance.create_surface(wgpu::SurfaceTarget::Canvas(canvas.clone())).map_err(js_err)?;
    let adapter = instance
        .request_adapter(&wgpu::RequestAdapterOptions {
            compatible_surface: Some(&surface),
            // Asking for a different GPU than the page's WebGL context can make the
            // browser switch GPUs, which loses that context (MapLibre's).
            power_preference: wgpu::PowerPreference::None,
            ..Default::default()
        })
        .await
        .map_err(js_err)?;
    let required_limits = wgpu::Limits::downlevel_webgl2_defaults().using_resolution(adapter.limits());
    let (device, queue) = adapter.request_device(&wgpu::DeviceDescriptor { required_limits, ..Default::default() }).await.map_err(js_err)?;
    let caps = surface.get_capabilities(&adapter);
    // The renderer writes display-ready bytes, so the surface must not re-encode them.
    let format = caps.formats.iter().copied().find(|f| !f.is_srgb()).unwrap_or(caps.formats[0]);
    let alpha_mode = [wgpu::CompositeAlphaMode::PreMultiplied, wgpu::CompositeAlphaMode::Auto]
        .into_iter()
        .find(|m| caps.alpha_modes.contains(m))
        .unwrap_or(caps.alpha_modes[0]);
    let config = wgpu::SurfaceConfiguration {
        usage: wgpu::TextureUsages::RENDER_ATTACHMENT,
        format,
        width: canvas.width().max(1),
        height: canvas.height().max(1),
        present_mode: wgpu::PresentMode::AutoVsync,
        desired_maximum_frame_latency: 1,
        alpha_mode,
        view_formats: if format.is_srgb() { vec![format.remove_srgb_suffix()] } else { vec![] },
        color_space: wgpu::SurfaceColorSpace::Auto,
    };
    let gpu = Gpu { device, queue, pipeline_cache: None };
    watch(&gpu.device, error);
    surface.configure(&gpu.device, &config);
    Ok((Output::Canvas { canvas: canvas.clone(), surface, config }, gpu, format.remove_srgb_suffix(), describe(&adapter)))
}

#[wasm_bindgen]
impl TopoLayer {
    /// `canvas` is the map's own (WebGL2, drawn into directly) or, with
    /// `webgpu`, a canvas for this layer alone. `head` is the start of the
    /// pack (at least its header), `url` where the rest is, `workers` running
    /// `topo-worker.js` and already initialised with the module and `head`.
    /// `on_tile` is called whenever a tile arrives, so the page can ask for a frame.
    pub async fn create(
        canvas: web_sys::HtmlCanvasElement,
        head: Vec<u8>,
        url: String,
        workers: js_sys::Array,
        on_tile: js_sys::Function,
        webgpu: bool,
    ) -> Result<TopoLayer, JsValue> {
        console_error_panic_hook::set_once();
        let header = Arc::new(topo_view::map_header(&head).map_err(js_err)?);
        let bounds = header.tiles.iter().fold(BBox::EMPTY, |b, e| b.union(header.grid.at(e.level).bbox(e.tx, e.ty)));
        let extent = Mercator::lnglat_bounds(&bounds);
        let workers = workers.iter().filter_map(|w| w.dyn_into::<web_sys::Worker>().ok()).collect();
        let source = WorkerSource::new(workers, url, on_tile.clone());
        let decoded = source.decoded.clone();
        let net = source.net.clone();
        let keys = header.tiles.iter().map(|e| (e.level, e.tx, e.ty)).collect();
        let layer = |output, state, format, backend: String, header: Arc<Header>, error: Errors| TopoLayer {
            output,
            state,
            format,
            overview: None,
            want_overview: false,
            local_levels: false,
            drew_overview: false,
            max_upp: f64::INFINITY,
            load_ahead: true,
            zoomed: None,
            zoom_run: 0.0,
            extent,
            backend,
            decoded,
            net,
            view: (0.0, [0, 0]),
            on_tile,
            last: None,
            fits: RefCell::default(),
            timing: [0.0; 3],
            header,
            keys,
            error,
            single_sample_upp: 0.0,
        };
        let error = Errors::default();
        // WebGL2 by default: MapLibre draws with WebGL, and a WebGPU device beside it
        // has cost the page its WebGL context in testing. `webgpu` opts in.
        if webgpu {
            let (output, gpu, format, backend) = webgpu_output(&canvas, &error).await?;
            let map = new_map(format, header.clone(), source);
            return Ok(layer(output, State::Ready { gpu, map }, format, backend, header, error));
        }
        let (adapter, shared) = Shared::adapter(&canvas)?;
        let backend = describe(&adapter);
        let state = State::Waiting(Box::new((adapter, header.clone(), source)));
        Ok(layer(Output::Shared(shared), state, wgpu::TextureFormat::Rgba8Unorm, backend, header, error))
    }

    /// Add the pack drawn when the page asks for the overview (see
    /// `set_overview`): `head` its header, `url` where it is, `workers` of
    /// its own, initialised with the module and `head`.
    pub fn add_overview(&mut self, head: Vec<u8>, url: String, workers: js_sys::Array) -> Result<(), JsValue> {
        let header = Arc::new(topo_view::map_header(&head).map_err(js_err)?);
        let workers = workers.iter().filter_map(|w| w.dyn_into::<web_sys::Worker>().ok()).collect();
        let source = WorkerSource::new(workers, url, self.on_tile.clone());
        let net = source.net.clone();
        let keys = header.tiles.iter().map(|e| (e.level, e.tx, e.ty)).collect();
        let mut map = new_map(self.format, header.clone(), source);
        map.load_ahead = self.load_ahead;
        self.overview = Some(Overview { header, keys, map, net });
        Ok(())
    }

    /// Draw the overview pack (when there is one) rather than the main one.
    /// The pack on screen stays until every visible tile of the other is in.
    pub fn set_overview(&mut self, on: bool) {
        self.want_overview = on;
    }

    /// In local-only mode look for cached levels of this sheet before
    /// reporting a gap. Level probes must never trigger network downloads.
    pub fn set_local_levels(&mut self, on: bool) {
        self.local_levels = on;
    }

    /// Whether to fetch tiles ahead of need (on by default). The page turns it
    /// off while something it wants more is downloading on a slow link.
    pub fn set_load_ahead(&mut self, on: bool) {
        self.load_ahead = on;
        if let State::Ready { map, .. } = &mut self.state {
            map.load_ahead = on;
        }
        if let Some(o) = &mut self.overview {
            o.map.load_ahead = on;
        }
    }

    /// Draw nothing wider than `upp` ground metres per pixel (infinite by default).
    pub fn set_max_upp(&mut self, upp: f64) {
        self.max_upp = if upp > 0.0 { upp } else { f64::INFINITY };
    }

    /// Whether the last frame drew the overview pack.
    pub fn drew_overview(&self) -> bool {
        self.drew_overview
    }

    /// The map the last frame drew.
    fn drawn(&self) -> Option<&MapView> {
        match (&self.state, &self.overview) {
            (_, Some(o)) if self.drew_overview => Some(&o.map),
            (State::Ready { map, .. }, _) => Some(map),
            _ => None,
        }
    }

    /// Draw one frame of a `width` x `height` pixel view. `camera` holds six
    /// numbers mapping Web Mercator world units (0..1, y down) to pixels:
    /// `x = c0 mx + c1 my + c2`, `y = c3 mx + c4 my + c5`. `scale` is the
    /// plate resolution (1 for full quality). Returns bits: 1 drew, 2 tiles
    /// still loading, 4 the view is too wide to draw, 8 drawn straight into
    /// the map's framebuffer (otherwise the page copies this layer's canvas).
    pub fn render(&mut self, width: u32, height: u32, camera: &[f64], scale: f32) -> u32 {
        let framebuffer = match &self.output {
            Output::Shared(shared) => shared.begin(),
            Output::Canvas { .. } => None,
        };
        let flags = self.render_with(width, height, camera, scale, framebuffer.as_ref());
        // Every frame that did not compose into the map still changed its GL state.
        if let Output::Shared(shared) = &self.output
            && flags & SHARED == 0
        {
            shared.reset(framebuffer.as_ref());
        }
        flags
    }

    fn render_with(&mut self, width: u32, height: u32, camera: &[f64], scale: f32, framebuffer: Option<&WebGlFramebuffer>) -> u32 {
        let Ok(a) = <[f64; 6]>::try_from(camera) else { return 0 };
        let (w, h) = (width.max(1), height.max(1));
        if matches!(self.state, State::Waiting(_)) {
            let State::Waiting(waiting) = std::mem::replace(&mut self.state, State::Failed) else { unreachable!() };
            let (adapter, header, source) = *waiting;
            match Shared::device(&adapter) {
                Ok(gpu) => {
                    watch(&gpu.device, &self.error);
                    let mut map = new_map(wgpu::TextureFormat::Rgba8Unorm, header, source);
                    map.load_ahead = self.load_ahead;
                    self.state = State::Ready { gpu, map };
                }
                Err(e) => {
                    let why = e.as_string().unwrap_or_else(|| format!("{e:?}"));
                    self.error.lock().unwrap().get_or_insert_with(|| format!("GPU device: {why}"));
                }
            }
        }
        if self.error.lock().unwrap().is_some() {
            return FAILED;
        }
        let State::Ready { gpu, map: main } = &mut self.state else { return FAILED };
        let merc = Mercator { a };
        let (area, upp) = merc.view(w as f64, h as f64);
        self.view = (upp, [w, h]);
        let want_overview = self.want_overview && self.overview.is_some();
        let (map, mut other) = match &mut self.overview {
            Some(o) if want_overview => (&mut o.map, Some(main)),
            Some(o) => (main, Some(&mut o.map)),
            None => (main, None),
        };
        if upp > map.zoom_limits(w as f64, h as f64).1.min(self.max_upp) {
            return TOO_WIDE;
        }
        let fits = &self.fits;
        if fits.borrow().len() > 1024 {
            fits.borrow_mut().clear();
        }
        let place = |at: Pt| merc.apply(fits.borrow_mut().entry([at.x.to_bits(), at.y.to_bits()]).or_insert_with(|| Fit::at(at)));
        let samples = if upp <= self.single_sample_upp { 1 } else { topo_gpu::renderer::SAMPLES };
        // Reduced plates mean the map is moving; a still map takes tiles in faster.
        let moving = scale < 1.0;
        let upload_time = if moving { topo_view::UPLOAD_TIME_MOVING } else { topo_view::UPLOAD_TIME_STILL };
        // A long fast zoom passes through pack levels (and from one pack to the
        // other) sooner than their tiles could arrive, so past its first octave
        // it asks for none. One step of a zoom (a double tap, a button) is an
        // octave, and loads as it goes.
        let now = web_time::Instant::now();
        let (octaves, rate) = match self.zoomed {
            Some((was, at)) if moving => {
                let octaves = (upp / was).log2().abs();
                (octaves, octaves / (now - at).as_secs_f64().max(0.004))
            }
            _ => (0.0, 0.0),
        };
        self.zoomed = Some((upp, now));
        self.zoom_run = if rate > FAST_ZOOM { self.zoom_run + octaves } else { 0.0 };
        let hold = self.zoom_run > FAST_RUN;
        for m in std::iter::once(&mut **map).chain(other.as_deref_mut().map(|m| &mut **m)) {
            m.set_samples(samples);
            m.upload_time = upload_time;
            m.hold_requests = hold;
            m.local_levels = self.local_levels;
        }
        let loading = match &mut self.output {
            Output::Shared(shared) => {
                let t0 = web_time::Instant::now();
                let loading = map.update(gpu, area, upp);
                let t1 = web_time::Instant::now();
                // Keep the previous sheet during a transition only. A settled
                // failure must not leave a magnified or unrelated map on screen.
                let (shown, missing) = map.shown_and_missing();
                let keep_other = want_overview != self.drew_overview
                    && (loading || hold)
                    && (missing > 0 || shown == 0)
                    && other.as_ref().is_some_and(|o| o.shown_and_missing().0 > 0);
                let (draw, drew_overview): (&mut MapView, bool) = match other {
                    Some(o) if keep_other => (&mut **o, !want_overview),
                    _ => (&mut **map, want_overview),
                };
                self.drew_overview = drew_overview;
                // The map repaints for its own reasons too; then the last frame serves.
                let key = (a, [w, h], scale.to_bits(), drew_overview, draw.shown_generation());
                if self.last != Some(key) {
                    draw.render_shown(gpu, shared.target(gpu, [w, h]), [w, h], scale, &place);
                    self.last = Some(key);
                }
                let t2 = web_time::Instant::now();
                shared.finish(gpu, framebuffer);
                let ms = |a: web_time::Instant, b: web_time::Instant| (b - a).as_secs_f64() * 1e3;
                self.timing = [ms(t0, t1), ms(t1, t2), ms(t2, web_time::Instant::now())];
                loading || keep_other
            }
            Output::Canvas { canvas, surface, config } => {
                if (w, h) != (config.width, config.height) {
                    canvas.set_width(w);
                    canvas.set_height(h);
                    (config.width, config.height) = (w, h);
                    surface.configure(&gpu.device, config);
                }
                use wgpu::CurrentSurfaceTexture as T;
                let frame = match surface.get_current_texture() {
                    T::Success(f) | T::Suboptimal(f) => f,
                    T::Outdated | T::Lost => {
                        surface.configure(&gpu.device, config);
                        return LOADING;
                    }
                    _ => return LOADING,
                };
                let view = frame.texture.create_view(&wgpu::TextureViewDescriptor { format: Some(config.format.remove_srgb_suffix()), ..Default::default() });
                let loading = map.draw_area(gpu, &view, [w, h], scale, area, upp, &place);
                gpu.queue.present(frame);
                self.drew_overview = want_overview;
                loading
            }
        };
        // (A hold is let go by the next frame, so there must be one: a pinch
        // can stop with the fingers still down, and the map then draws nothing.)
        if map.uploading() || map.patterns_pending() || map.ahead_pending() || map.reselect || hold {
            // Tiles go up a slice per frame, patterns bake the frame after the
            // pipelines are built, and tiles ahead are asked for once the visible
            // ones are in: ask for the frame that continues.
            let _ = self.on_tile.call0(&JsValue::NULL);
        } else if !loading && map.needs_samples() {
            // Settled: a good moment for the pipelines the next frames want.
            map.prepare_samples(gpu);
        }
        let shared = matches!(self.output, Output::Shared(_));
        DREW | if shared { SHARED } else { 0 } | if loading { LOADING } else { 0 }
    }

    /// Draw views at or closer than `upp` ground metres per pixel with
    /// single-sampled plates (0, the default, never does). Lines are
    /// anti-aliased in the shader either way; this leaves triangle edges
    /// (fills, symbols, type) unsmoothed, which a dense enough screen hides
    /// when zoomed in, and takes a third or more off the plates pass.
    pub fn set_single_sample_upp(&mut self, upp: f64) {
        self.single_sample_upp = upp;
    }

    /// Longitude and latitude bounds of the pack: west, south, east, north.
    pub fn extent(&self) -> Vec<f64> {
        self.extent.to_vec()
    }

    /// The graphics backend and adapter, for diagnostics.
    pub fn backend(&self) -> String {
        self.backend.clone()
    }

    /// Diagnostics: tiles uploaded in the last frame and the milliseconds that
    /// took, visible tiles still missing, tiles decoded on this thread since
    /// the last call and the milliseconds that took, then the last frame's
    /// milliseconds taking tiles in, drawing, and composing into the map.
    pub fn stats(&self) -> Vec<f64> {
        let s = self.drawn().map(|m| m.stats).unwrap_or_default();
        let (n, ms) = self.decoded.take();
        let [update, draw, finish] = self.timing;
        vec![s.uploads as f64, s.upload_ms, s.missing as f64, n as f64, ms, update, draw, finish]
    }

    /// Counters for the page's overlay, in order: tiles downloaded this
    /// session, their bytes, the last one's bytes, downloads in flight, how
    /// many of the downloads a cache served; then the level drawn, its tile
    /// edge (km), the area drawn in the last frame, the area of every tile
    /// on the GPU (km²), the GPU memory they hold (MB, 10⁶ bytes), and the
    /// ground area of the view (km²).
    pub fn hud(&self) -> Vec<f64> {
        // Downloads count both packs; what is held is the pack on screen.
        let mut n = self.net.get();
        if let Some(o) = &self.overview {
            let m = o.net.get();
            (n.tiles, n.bytes, n.cached) = (n.tiles + m.tiles, n.bytes + m.bytes, n.cached + m.cached);
            if self.drew_overview {
                n.last_bytes = m.last_bytes;
            }
            n.inflight += m.inflight;
        }
        let held = self.drawn().map(|m| m.holding()).unwrap_or_default();
        let (upp, [w, h]) = self.view;
        let km = held.tile_size / 1e3;
        vec![
            n.tiles as f64,
            n.bytes,
            n.last_bytes,
            n.inflight as f64,
            n.cached as f64,
            held.level as f64,
            km,
            held.shown as f64 * km * km,
            held.loaded_m2 / 1e6,
            held.gpu_bytes as f64 / 1e6,
            w as f64 * h as f64 * upp * upp / 1e6,
        ]
    }

    /// Tiles uploaded, given up on, drawn and still loading in the displayed
    /// pack, followed by the visible failures and detail of the requested
    /// pack. These may differ when crossing a sheet boundary.
    pub fn tile_counts(&self) -> Vec<u32> {
        let State::Ready { map: main, .. } = &self.state else { return vec![0; 6] };
        let Some(map) = self.drawn() else { return vec![0; 6] };
        let requested = self.overview.as_ref().filter(|_| self.want_overview).map_or(main, |o| &o.map);
        let ((a, b), (c, d)) = (map.tile_counts(), map.shown_and_missing());
        vec![a as u32, b as u32, c as u32, d as u32, requested.visible_failures() as u32, requested.detail as u32]
    }

    /// Retry transient fetch failures without throwing away any good tiles.
    pub fn retry_failed(&mut self) {
        if let State::Ready { map, .. } = &mut self.state {
            map.forget_failed();
        }
        if let Some(overview) = &mut self.overview {
            overview.map.forget_failed();
        }
    }

    /// Whether a `width` x `height` view with this `camera` (as for `render`)
    /// can draw, without touching the GPU: returns a code (0 it can, 1 it is
    /// zoomed out past the coarsest level, 2 it shows no tile of the pack),
    /// the view's ground metres per pixel, and the widest it may be.
    pub fn view_state(&self, width: u32, height: u32, camera: &[f64]) -> Vec<f64> {
        let Ok(a) = <[f64; 6]>::try_from(camera) else { return vec![VIEW_OUTSIDE, 0.0, 0.0] };
        let (w, h) = (width.max(1) as f64, height.max(1) as f64);
        let (area, upp) = Mercator { a }.view(w, h);
        // The pack the page asked for decides: the overview reaches much further out.
        let (header, keys) = match &self.overview {
            Some(o) if self.want_overview => (&o.header, &o.keys),
            _ => (&self.header, &self.keys),
        };
        let widest = topo_view::widest(header, w, h).min(self.max_upp);
        if upp > widest {
            return vec![VIEW_TOO_WIDE, upp, widest];
        }
        // Any level will do: every level covers the same ground.
        let level = header.level_for(upp);
        let grid = header.grid.at(level);
        let on_pack = grid.cover(&area).unwrap_or_default().into_iter().any(|(x, y)| keys.contains(&(level, x, y)));
        vec![if on_pack { VIEW_OK } else { VIEW_OUTSIDE }, upp, widest]
    }

    /// The first GPU error since the layer started (validation, out of
    /// memory, a lost device), if any. Drawing stops once there is one.
    pub fn error(&self) -> Option<String> {
        self.error.lock().unwrap().clone()
    }
}

thread_local! {
    static WORKER_HEADER: RefCell<Option<Header>> = const { RefCell::new(None) };
}

/// Offset and length pairs for offline storage. Use the same outline and tile
/// intersections as Android. JS numbers address packs beyond the WASM heap.
#[wasm_bindgen]
pub fn tiles_in(head: &[u8], west: f64, south: f64, east: f64, north: f64) -> Result<Vec<f64>, JsValue> {
    let header = topo_view::map_header(head).map_err(js_err)?;
    Ok(header.tiles_in([west, south, east, north]).flat_map(|e| [e.offset as f64, e.len as f64]).collect())
}

#[wasm_bindgen]
pub fn trip_outline(xy: &[f64]) -> Vec<f64> {
    topo_pack::coverage::trip_outline(xy)
}

#[wasm_bindgen]
pub fn tiles_under(head: &[u8], xy: &[f64]) -> Result<Vec<f64>, JsValue> {
    let outline = topo_pack::coverage::Outline::new(xy).ok_or_else(|| JsValue::from_str("Invalid map boundary"))?;
    let header = topo_view::map_header(head).map_err(js_err)?;
    Ok(header.tiles_under(&outline).flat_map(|e| [e.offset as f64, e.len as f64]).collect())
}

/// On a failed layer creation, distinguish a damaged cached index from a
/// graphics failure. Successful starts need no additional parsing.
#[wasm_bindgen]
pub fn valid_index(head: &[u8]) -> bool {
    topo_view::map_header(head).is_ok()
}

/// Worker side: parse the pack header once.
#[wasm_bindgen]
pub fn worker_init(head: Vec<u8>) -> Result<(), JsValue> {
    console_error_panic_hook::set_once();
    let header = topo_view::map_header(&head).map_err(js_err)?;
    WORKER_HEADER.with(|h| *h.borrow_mut() = Some(header));
    Ok(())
}

/// Pre-trip check. Validate the same bytes as an ordinary tile worker,
/// without building meshes or taking a GPU context.
#[wasm_bindgen]
pub fn worker_check(block: &[u8]) -> Result<bool, JsValue> {
    WORKER_HEADER.with(|h| {
        let h = h.borrow();
        let header = h.as_ref().ok_or_else(|| js_err("worker_init has not run"))?;
        Ok(header.tile(block).is_ok())
    })
}

/// Worker side: decode and mesh one tile's compressed block, returning the
/// prepared tile as bytes for the page.
#[wasm_bindgen]
pub fn worker_prepare(level: u8, tx: i32, ty: i32, block: Vec<u8>) -> Result<js_sys::Uint8Array, JsValue> {
    WORKER_HEADER.with(|h| {
        let h = h.borrow();
        let header = h.as_ref().ok_or_else(|| js_err("worker_init has not run"))?;
        let entry = Entry { level, tx, ty, offset: 0, len: block.len() as u32 };
        let tile = topo_view::prepare(header, &block, entry).map_err(|e| js_err(format!("{e:#}")))?;
        // wasm-bindgen copies a returned Vec into JS. Fill the transferable
        // buffer directly instead of first assembling a full copy in WASM.
        let tile = tile.into_upload();
        let parts = tile.worker_parts();
        let out = js_sys::Uint8Array::new_with_length(parts.iter().map(|p| p.len() as u32).sum());
        let mut at = 0;
        for part in parts {
            let end = at + part.len() as u32;
            out.subarray(at, end).copy_from(&part);
            at = end;
        }
        Ok(out)
    })
}
