//! Tiles fetched by range request and prepared in Web Workers.

use std::cell::RefCell;
use std::rc::Rc;
use topo_gpu::{DrawBounds, IndexWindow, TileBytes};
use topo_pack::Entry;
use topo_view::{Key, PendingTiles, Prepared, TileSource};
use wasm_bindgen::JsCast;
use wasm_bindgen::prelude::*;

/// Requests each worker may hold: one decoding while the next downloads.
const PER_WORKER: usize = 2;
/// Tiles that arrived from a worker: the worker, then the prepared bytes or an error.
type Inbox = Rc<RefCell<Vec<(Key, usize, Result<js_sys::Uint8Array, String>)>>>;
/// Tiles decoded on the page's thread since the last `stats` call, and the milliseconds that took.
pub(crate) type DecodeStats = Rc<std::cell::Cell<(u32, f64)>>;

/// Tile downloads this session, as the workers report them.
#[derive(Clone, Copy, Debug, Default)]
pub(crate) struct NetStats {
    pub tiles: u32,
    /// Bytes received, and the last download's.
    pub bytes: f64,
    pub last_bytes: f64,
    /// Of `tiles`, those a cache served.
    pub cached: u32,
    /// Worker requests that have not yet delivered a tile or an error.
    pub inflight: u32,
}

fn set(obj: &js_sys::Object, key: &str, value: impl Into<JsValue>) {
    let _ = js_sys::Reflect::set(obj, &key.into(), &value.into());
}

/// A prepared tile's arrays, left in the buffer its worker posted until they
/// are copied straight into the GPU's staging memory.
struct JsBulk {
    bytes: js_sys::Uint8Array,
    starts: Vec<u32>,
    lens: Vec<usize>,
    windows: Vec<IndexWindow>,
    bounds: Option<DrawBounds>,
}

// SAFETY: wasm32 without atomics has a single thread; nothing is ever sent.
unsafe impl Send for JsBulk {}

impl TileBytes for JsBulk {
    fn index_windows(&self) -> &[IndexWindow] {
        &self.windows
    }

    fn bounds(&self) -> Option<&DrawBounds> {
        self.bounds.as_ref()
    }

    fn take_bounds(&mut self) -> Option<DrawBounds> {
        self.bounds.take()
    }

    fn len(&self, part: usize) -> usize {
        self.lens[part]
    }

    fn copy(&self, part: usize, offset: usize, mut dst: wgpu::WriteOnly<'_, [u8]>) {
        let start = self.starts[part] + offset as u32;
        let src = self.bytes.subarray(start, start + dst.len() as u32);
        // SAFETY: `dst` is `src.length()` writable bytes.
        unsafe { src.raw_copy_to_ptr(dst.as_raw_element_ptr().as_ptr()) }
    }
}

/// Read a prepared tile's head; its arrays stay in the JavaScript buffer.
fn decode(bytes: &js_sys::Uint8Array) -> anyhow::Result<Prepared> {
    let len = bytes.length() as usize;
    anyhow::ensure!(len >= 4, "prepared tile is truncated");
    let mut start = [0; 4];
    bytes.subarray(0, 4).copy_to(&mut start);
    let head_end = Prepared::head_len(start).checked_add(4).ok_or_else(|| anyhow::anyhow!("prepared tile is truncated"))?;
    anyhow::ensure!(len >= head_end, "prepared tile is truncated");
    let (mut prepared, topo_view::TransferLayout { sizes: lens, windows, bounds }) =
        Prepared::decode_worker_head(&bytes.subarray(4, head_end as u32).to_vec())?;
    anyhow::ensure!(lens.iter().try_fold(head_end, |total, &n| total.checked_add(n)) == Some(len), "prepared tile has the wrong length");
    let starts = lens.iter().scan(head_end as u32, |at, n| Some(std::mem::replace(at, *at + *n as u32))).collect();
    prepared.bulk = Some(Box::new(JsBulk { bytes: bytes.clone(), starts, lens, windows, bounds }));
    Ok(prepared)
}

/// Tiles fetched by range request and prepared in Web Workers. Each worker
/// runs `topo-worker.js`: it fetches the bytes, calls `worker_prepare` and
/// posts the encoded result back.
pub(crate) struct WorkerSource {
    workers: Vec<web_sys::Worker>,
    in_flight: Vec<usize>,
    url: String,
    inbox: Inbox,
    pending: PendingTiles,
    pub decoded: DecodeStats,
    pub net: Rc<std::cell::Cell<NetStats>>,
    _handlers: Vec<Closure<dyn FnMut(web_sys::MessageEvent)>>,
}

impl WorkerSource {
    pub fn new(workers: Vec<web_sys::Worker>, url: String, on_tile: js_sys::Function) -> Self {
        let inbox: Inbox = Rc::default();
        let net: Rc<std::cell::Cell<NetStats>> = Rc::default();
        let handlers = workers
            .iter()
            .enumerate()
            .map(|(i, w)| {
                let (inbox, on_tile, net) = (inbox.clone(), on_tile.clone(), net.clone());
                let handler = Closure::<dyn FnMut(_)>::new(move |e: web_sys::MessageEvent| {
                    let data = e.data();
                    let get = |k: &str| js_sys::Reflect::get(&data, &k.into()).unwrap_or(JsValue::UNDEFINED);
                    let key = js_sys::Array::from(&get("key"));
                    let n = |j: u32| key.get(j).as_f64().unwrap_or(0.0);
                    let key: Key = (n(0) as u8, n(1) as i32, n(2) as i32);
                    // The pack may no longer be drawn when this arrives. Retire the
                    // request now, even if the next load() is on the other pack.
                    let mut n = net.get();
                    n.inflight = n.inflight.saturating_sub(1);
                    let download = get("net");
                    if let Some(bytes) = js_sys::Reflect::get(&download, &"bytes".into()).ok().and_then(|b| b.as_f64()) {
                        let cached = js_sys::Reflect::get(&download, &"cached".into()).is_ok_and(|c| c.is_truthy());
                        (n.tiles, n.bytes, n.last_bytes, n.cached) = (n.tiles + 1, n.bytes + bytes, bytes, n.cached + cached as u32);
                    }
                    net.set(n);
                    let result = get("data").dyn_into::<js_sys::Uint8Array>().map_err(|_| get("error").as_string().unwrap_or_default());
                    inbox.borrow_mut().push((key, i, result));
                    let _ = on_tile.call0(&JsValue::NULL);
                });
                w.set_onmessage(Some(handler.as_ref().unchecked_ref()));
                handler
            })
            .collect();
        let n = workers.len();
        WorkerSource { workers, in_flight: vec![0; n], url, inbox, pending: PendingTiles::default(), decoded: DecodeStats::default(), net, _handlers: handlers }
    }
}

impl TileSource for WorkerSource {
    fn load(&mut self, requests: Vec<(Key, Entry)>) -> Vec<(Key, anyhow::Result<Prepared>)> {
        let done: Vec<_> = self.inbox.borrow_mut().drain(..).collect();
        let mut completed = Vec::with_capacity(done.len());
        for (key, worker, result) in done {
            self.in_flight[worker] = self.in_flight[worker].saturating_sub(1);
            let t0 = web_time::Instant::now();
            let result = match result {
                Ok(data) => decode(&data),
                Err(e) => Err(anyhow::anyhow!("tile {key:?}: {e}")),
            };
            if !self.pending.finish(&key, result.is_ok()) {
                continue;
            }
            let (n, ms) = self.decoded.get();
            self.decoded.set((n + 1, ms + t0.elapsed().as_secs_f64() * 1e3));
            if let Err(e) = &result {
                web_sys::console::warn_1(&format!("{e:#}").into());
            }
            completed.push((key, result));
        }
        for (key, entry) in requests {
            if self.pending.contains(&key) || completed.iter().any(|(k, _)| *k == key) {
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
                self.pending.start(key);
            }
        }
        // All earlier replies were drained above. Keep pending keys for deduplication
        // until their replies are consumed, independently of the network counters.
        self.net.set(NetStats { inflight: self.pending.len() as u32, ..self.net.get() });
        completed
    }

    fn pending(&self) -> bool {
        !self.pending.is_empty()
    }

    fn retry_pending(&mut self) {
        self.pending.retry_pending();
    }
}
