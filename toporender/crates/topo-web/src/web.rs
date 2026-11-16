//! Browser bindings: the layer the page draws through, and the functions its
//! tile workers call.

use crate::camera::Mercator;
use std::cell::RefCell;
use std::collections::HashMap;
use std::rc::Rc;
use std::sync::Arc;
use topo_gpu::Gpu;
use topo_pack::{Entry, Header};
use topo_view::{Key, MapView, Prepared, TileSource};
use wasm_bindgen::JsCast;
use wasm_bindgen::prelude::*;

/// Requests each worker may hold: one decoding while the next downloads.
const PER_WORKER: usize = 2;

type Inbox = Rc<RefCell<Vec<(Key, usize, anyhow::Result<Prepared>)>>>;

fn js_err(e: impl std::fmt::Display) -> JsValue {
    JsValue::from_str(&e.to_string())
}

fn set(obj: &js_sys::Object, key: &str, value: impl Into<JsValue>) {
    let _ = js_sys::Reflect::set(obj, &key.into(), &value.into());
}

/// Tiles fetched by range request and prepared in Web Workers. Each worker
/// runs `topo-worker.js`: it fetches the bytes, calls `worker_prepare` and
/// posts the encoded result back.
struct WorkerSource {
    workers: Vec<web_sys::Worker>,
    in_flight: Vec<usize>,
    url: String,
    inbox: Inbox,
    pending: HashMap<Key, usize>,
    _handlers: Vec<Closure<dyn FnMut(web_sys::MessageEvent)>>,
}

impl WorkerSource {
    fn new(workers: Vec<web_sys::Worker>, url: String, on_tile: js_sys::Function) -> Self {
        let inbox: Inbox = Rc::default();
        let handlers = workers
            .iter()
            .enumerate()
            .map(|(i, w)| {
                let (inbox, on_tile) = (inbox.clone(), on_tile.clone());
                let handler = Closure::<dyn FnMut(_)>::new(move |e: web_sys::MessageEvent| {
                    let data = e.data();
                    let get = |k: &str| js_sys::Reflect::get(&data, &k.into()).unwrap_or(JsValue::UNDEFINED);
                    let key = js_sys::Array::from(&get("key"));
                    let n = |j: u32| key.get(j).as_f64().unwrap_or(0.0);
                    let key: Key = (n(0) as u8, n(1) as i32, n(2) as i32);
                    let result = match get("data").dyn_into::<js_sys::Uint8Array>() {
                        Ok(bytes) => Prepared::decode(&bytes.to_vec()),
                        Err(_) => Err(anyhow::anyhow!("tile {key:?}: {}", get("error").as_string().unwrap_or_default())),
                    };
                    if let Err(e) = &result {
                        web_sys::console::warn_1(&format!("{e:#}").into());
                    }
                    inbox.borrow_mut().push((key, i, result));
                    let _ = on_tile.call0(&JsValue::NULL);
                });
                w.set_onmessage(Some(handler.as_ref().unchecked_ref()));
                handler
            })
            .collect();
        let n = workers.len();
        WorkerSource { workers, in_flight: vec![0; n], url, inbox, pending: HashMap::new(), _handlers: handlers }
    }
}

impl TileSource for WorkerSource {
    fn load(&mut self, requests: Vec<(Key, Entry)>) -> Vec<(Key, anyhow::Result<Prepared>)> {
        let done: Vec<_> = self.inbox.borrow_mut().drain(..).collect();
        let mut completed = Vec::with_capacity(done.len());
        for (key, worker, result) in done {
            self.pending.remove(&key);
            self.in_flight[worker] = self.in_flight[worker].saturating_sub(1);
            completed.push((key, result));
        }
        for (key, entry) in requests {
            if self.pending.contains_key(&key) || completed.iter().any(|(k, _)| *k == key) {
                continue;
            }
            let Some((worker, load)) = self.in_flight.iter().copied().enumerate().min_by_key(|(_, n)| *n) else { break };
            if load >= PER_WORKER {
                break;
            }
            let msg = js_sys::Object::new();
            set(&msg, "key", js_sys::Array::of3(&key.0.into(), &key.1.into(), &key.2.into()));
            set(&msg, "url", self.url.as_str());
            set(&msg, "offset", entry.offset as f64);
            set(&msg, "len", entry.len);
            if self.workers[worker].post_message(&msg).is_ok() {
                self.in_flight[worker] += 1;
                self.pending.insert(key, worker);
            }
        }
        completed
    }

    fn pending(&self) -> bool {
        !self.pending.is_empty()
    }
}

/// The vector Topo layer: draws into its own canvas, which the page then
/// composites into its map.
#[wasm_bindgen]
pub struct TopoLayer {
    canvas: web_sys::HtmlCanvasElement,
    surface: wgpu::Surface<'static>,
    config: wgpu::SurfaceConfiguration,
    gpu: Gpu,
    map: MapView,
    extent: [f64; 4],
    backend: String,
}

/// `render` result bits.
const DREW: u32 = 1;
const LOADING: u32 = 2;
const TOO_WIDE: u32 = 4;

#[wasm_bindgen]
impl TopoLayer {
    /// `head` is the start of the pack (at least its header), `url` where the
    /// rest is, `workers` running `topo-worker.js` and already initialised
    /// with the module and `head`. `on_tile` is called whenever a tile arrives,
    /// so the page can ask for a frame.
    pub async fn create(
        canvas: web_sys::HtmlCanvasElement,
        head: Vec<u8>,
        url: String,
        workers: js_sys::Array,
        on_tile: js_sys::Function,
        webgpu: bool,
    ) -> Result<TopoLayer, JsValue> {
        console_error_panic_hook::set_once();
        let header = Arc::new(topo_pack::read_header(&head).map_err(js_err)?);
        // WebGL2 by default: MapLibre draws with WebGL, and a WebGPU device beside it
        // has cost the page its WebGL context in testing. `webgpu` opts in.
        let mut desc = wgpu::InstanceDescriptor::new_without_display_handle();
        desc.backends = if webgpu { wgpu::Backends::BROWSER_WEBGPU } else { wgpu::Backends::GL };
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
        let gpu = Gpu { device, queue };
        surface.configure(&gpu.device, &config);
        let backend = format!("{:?} on {}", adapter.get_info().backend, adapter.get_info().name);
        let workers = workers.iter().filter_map(|w| w.dyn_into::<web_sys::Worker>().ok()).collect();
        let source = WorkerSource::new(workers, url, on_tile);
        let mut map = MapView::with_source(&gpu, format.remove_srgb_suffix(), header, Box::new(source));
        map.set_transparent(true);
        let extent = Mercator::lnglat_bounds(&map.extent());
        Ok(TopoLayer { canvas, surface, config, gpu, map, extent, backend })
    }

    /// Draw one frame of a `width` x `height` pixel view. `camera` holds six
    /// numbers mapping Web Mercator world units (0..1, y down) to pixels:
    /// `x = c0 mx + c1 my + c2`, `y = c3 mx + c4 my + c5`. `scale` is the
    /// plate resolution (1 for full quality). Returns bits: 1 drew, 2 tiles
    /// still loading, 4 the view is too wide to draw.
    pub fn render(&mut self, width: u32, height: u32, camera: &[f64], scale: f32) -> u32 {
        let Ok(a) = <[f64; 6]>::try_from(camera) else { return 0 };
        let (w, h) = (width.max(1), height.max(1));
        if (w, h) != (self.config.width, self.config.height) {
            self.canvas.set_width(w);
            self.canvas.set_height(h);
            (self.config.width, self.config.height) = (w, h);
            self.surface.configure(&self.gpu.device, &self.config);
        }
        let merc = Mercator { a };
        let (area, upp) = merc.view(w as f64, h as f64);
        if upp > self.map.zoom_limits(w as f64, h as f64).1 {
            return TOO_WIDE;
        }
        use wgpu::CurrentSurfaceTexture as T;
        let frame = match self.surface.get_current_texture() {
            T::Success(f) | T::Suboptimal(f) => f,
            T::Outdated | T::Lost => {
                self.surface.configure(&self.gpu.device, &self.config);
                return LOADING;
            }
            _ => return LOADING,
        };
        let view = frame.texture.create_view(&wgpu::TextureViewDescriptor { format: Some(self.config.format.remove_srgb_suffix()), ..Default::default() });
        let loading = self.map.draw_area(&self.gpu, &view, [w, h], scale, area, upp, &|at| merc.placement(at));
        self.gpu.queue.present(frame);
        DREW | if loading { LOADING } else { 0 }
    }

    /// Longitude and latitude bounds of the pack: west, south, east, north.
    pub fn extent(&self) -> Vec<f64> {
        self.extent.to_vec()
    }

    /// The graphics backend and adapter, for diagnostics.
    pub fn backend(&self) -> String {
        self.backend.clone()
    }

    /// Tiles uploaded, and tiles given up on.
    pub fn tile_counts(&self) -> Vec<u32> {
        let (a, b) = self.map.tile_counts();
        vec![a as u32, b as u32]
    }
}

thread_local! {
    static WORKER_HEADER: RefCell<Option<Header>> = const { RefCell::new(None) };
}

/// Worker side: parse the pack header once.
#[wasm_bindgen]
pub fn worker_init(head: Vec<u8>) -> Result<(), JsValue> {
    console_error_panic_hook::set_once();
    let header = topo_pack::read_header(&head).map_err(js_err)?;
    WORKER_HEADER.with(|h| *h.borrow_mut() = Some(header));
    Ok(())
}

/// Worker side: decode and mesh one tile's compressed block, returning the
/// prepared tile as bytes for the page.
#[wasm_bindgen]
pub fn worker_prepare(level: u8, tx: i32, ty: i32, block: Vec<u8>) -> Result<Vec<u8>, JsValue> {
    WORKER_HEADER.with(|h| {
        let h = h.borrow();
        let header = h.as_ref().ok_or_else(|| js_err("worker_init has not run"))?;
        let entry = Entry { level, tx, ty, offset: 0, len: block.len() as u32 };
        let tile = topo_view::prepare(header, &block, entry).map_err(|e| js_err(format!("{e:#}")))?;
        Ok(tile.encode())
    })
}
