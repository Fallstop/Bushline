//! The layer's state and what each of MapLibre's callbacks does with it. The
//! `engine` is the renderer on MapLibre's device.

use crate::app::App;
use crate::debug::{Timing, number};
use crate::engine::{Engine, Pack};
use crate::host::{Device, FrameInfo};
use crate::{Priority, log};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Instant;

/// Screens this dense (device pixels per dp) draw close views without
/// multisampling: lines are smoothed in the shader, and fill and type edges
/// a third of a dp wide do not show. Closer than this many metres per pixel.
const SINGLE_SAMPLE_DENSITY: f32 = 2.5;
const SINGLE_SAMPLE_UPP: f64 = 4.0;
/// A frame that took longer than this to prepare has a log line of its own, ms.
const SLOW_MS: f64 = 8.0;
/// Frames in a row whose cells found no memory to be placed with, before the layer gives up.
const UNPLACED_MOST: u32 = 120;

/// What the app set once, at creation.
pub(crate) struct Settings {
    pub tile_bytes: u64,
    pub cell_bytes: u64,
    pub density: f32,
    /// Where compiled pipelines are kept between launches.
    pub cache_dir: Option<PathBuf>,
    #[cfg_attr(not(feature = "rust-renderer"), expect(dead_code, reason = "wgpu's Vulkan wants Android's version"))]
    pub sdk: u32,
    /// `debug.bushline.topo.direct`: no cell cache, for comparison.
    pub direct: bool,
    /// `debug.bushline.topo.log`: a line of frame timings to logcat every second or so.
    pub log: bool,
    /// `debug.bushline.topo.gpu`: wait for the GPU after drawing cells and log how long each batch took.
    /// It stalls frames, so it is for measuring a cell's cost, not for pacing.
    pub gpu_time: bool,
}

/// How an engine draws its packs, read from the settings and the debug properties when they are set.
pub(crate) struct Look {
    pub tile_bytes: u64,
    pub cell_bytes: u64,
    pub single_sample_upp: f64,
    pub direct: bool,
    /// The renderer's cost of a cell to draw in one frame, and how many times that a blank cell gets; 0 for the usual.
    pub slice: u64,
    pub urgent: u64,
    pub ahead: bool,
}

impl Settings {
    fn look(&self) -> Look {
        Look {
            tile_bytes: self.tile_bytes,
            cell_bytes: self.cell_bytes,
            single_sample_upp: match number(c"debug.bushline.topo.single") {
                0 if self.density >= SINGLE_SAMPLE_DENSITY => SINGLE_SAMPLE_UPP,
                0 => 0.0,
                // For measurements: single-sampled closer than this many metres per pixel.
                upp => upp as f64,
            },
            direct: self.direct,
            slice: number(c"debug.bushline.topo.slice") as u64 * 1000,
            urgent: number(c"debug.bushline.topo.urgent") as u64,
            ahead: number(c"debug.bushline.topo.noahead") == 0,
        }
    }
}

/// Widest metres per pixel and app-side source identity. A retired worker
/// must never apply the offsets of its old pack to a newer one.
#[derive(Clone)]
pub(crate) struct PackInfo {
    pub pack: Pack,
    pub max_upp: f64,
    pub source: i32,
}

/// The main pack and the overview.
pub(crate) type Packs = [Option<PackInfo>; 2];

/// Host display state. The app knows the values: `TopoDetail`.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
#[repr(u8)]
pub enum Detail {
    #[default]
    Normal,
    Partial,
    Missing,
    Reduced,
}

/// What a frame is asked besides its camera.
#[derive(Clone, Copy)]
pub(crate) struct Ask {
    pub moving: bool,
    /// Tiles come from local storage only.
    pub offline: bool,
    /// Ask again for tiles that could not be read.
    pub retry: bool,
}

/// What a frame came to.
#[derive(Clone, Copy, Default)]
pub(crate) struct Drawn {
    pub tile_bytes: u64,
    pub cell_bytes: u64,
    pub work: u64,
    pub generations: u64,
    pub quads: u32,
    pub rendered: u32,
    pub redrawn: u32,
    pub missing: u32,
    pub blank: u32,
    pub detail: Detail,
    /// A cell on screen waits for tiles rather than for its turn.
    pub waiting: bool,
    pub more: bool,
    pub overview: bool,
    pub too_wide: bool,
    /// The device had no memory for all that is owed. The renderer makes do and tries again.
    pub short: bool,
}

/// Numbers for the app: see `TopoNative.stats`.
#[derive(Clone, Copy, Debug, Default)]
pub struct Stats {
    pub frames: u64,
    pub cells: u64,
    pub prepare_ms: f64,
    pub worst_prepare_ms: f64,
    pub quads: u32,
    pub missing: u32,
    pub tile_bytes: u64,
    pub cell_bytes: u64,
    pub overview: bool,
    pub too_wide: bool,
    pub failed: bool,
    pub detail: Detail,
}

/// The render thread's state; `prepare` holds it for a whole frame.
#[derive(Default)]
struct Inner {
    packs: Packs,
    /// Whether the engine draws `packs`.
    built: bool,
    live: Option<Engine>,
}

/// What the app has asked for since the last frame. Its own lock, so the app's thread never waits on a frame.
#[derive(Default)]
struct Pending {
    packs: Option<Packs>,
    /// The packs as last set, to change one slot of.
    current: Packs,
    retry: bool,
}

/// A lock that outlives a panic elsewhere: a frame that panicked has already stopped the layer
/// (`Shared::fail`), and the app's later calls must not abort the process over the poisoned lock.
pub(crate) fn lock<T>(mutex: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(std::sync::PoisonError::into_inner)
}

pub(crate) struct Shared {
    app: Arc<dyn App>,
    settings: Settings,
    pub moving: AtomicBool,
    pub offline: AtomicBool,
    failed: AtomicBool,
    short: AtomicBool,
    unplaced: AtomicU32,
    stats: Mutex<Stats>,
    timing: Mutex<Timing>,
    inner: Mutex<Inner>,
    pending: Mutex<Pending>,
}

impl Shared {
    pub fn new(app: Arc<dyn App>, settings: Settings) -> Shared {
        Shared {
            app,
            settings,
            moving: AtomicBool::new(false),
            offline: AtomicBool::new(false),
            failed: AtomicBool::new(false),
            short: AtomicBool::new(false),
            unplaced: AtomicU32::new(0),
            stats: Mutex::default(),
            timing: Mutex::default(),
            inner: Mutex::default(),
            pending: Mutex::default(),
        }
    }

    /// Stop drawing for good, and say why once.
    pub fn fail(&self, why: &str) {
        if !self.failed.swap(true, Ordering::Relaxed) {
            log(Priority::Error, why);
            lock(&self.stats).failed = true;
            self.app.detail(Detail::Missing);
        }
    }

    pub fn set_pack(&self, slot: usize, pack: Option<PackInfo>) {
        let mut pending = lock(&self.pending);
        pending.current[slot] = pack;
        pending.packs = Some(pending.current.clone());
    }

    /// Ask again for tiles that could not be read, as when the network returns.
    pub fn retry(&self) {
        lock(&self.pending).retry = true;
    }

    /// The numbers so far. The worst frame is the worst since the last call.
    pub fn stats(&self) -> Stats {
        let mut stats = lock(&self.stats);
        let copy = *stats;
        stats.worst_prepare_ms = 0.0;
        copy
    }

    pub fn initialize(&self, device: &Device) {
        let mut inner = lock(&self.inner);
        if inner.live.is_some() || self.failed.load(Ordering::Relaxed) {
            return;
        }
        let t0 = Instant::now();
        // SAFETY: the handles are MapLibre's live instance and device, which outlive the layer.
        match unsafe { Engine::open(device, &self.settings) } {
            Ok(engine) => {
                if self.settings.log {
                    log(Priority::Info, &format!("opened in {:.1} ms", t0.elapsed().as_secs_f64() * 1e3));
                }
                inner.live = Some(engine);
                inner.built = false;
            }
            Err(e) => {
                drop(inner);
                self.fail(&format!("cannot draw on MapLibre's device: {e}"));
            }
        }
    }

    /// Before MapLibre's render pass: draw the cells this frame owes.
    pub fn prepare(&self, frame: &FrameInfo) {
        if self.failed.load(Ordering::Relaxed) {
            return;
        }
        let t0 = Instant::now();
        let ask = Ask { moving: self.moving.load(Ordering::Relaxed), offline: self.offline.load(Ordering::Relaxed), retry: false };
        let out = match self.draw(frame, ask, t0) {
            Ok(Some(out)) => out,
            Ok(None) => return,
            Err(e) => return self.fail(&format!("cannot draw cells: {e}")),
        };
        let ms = t0.elapsed().as_secs_f64() * 1e3;
        let changed = {
            let mut s = lock(&self.stats);
            s.frames += 1;
            s.cells += out.rendered as u64;
            s.prepare_ms = ms;
            s.worst_prepare_ms = s.worst_prepare_ms.max(ms);
            s.quads = out.quads;
            s.missing = out.missing;
            (s.tile_bytes, s.cell_bytes) = (out.tile_bytes, out.cell_bytes);
            s.overview = out.overview;
            s.too_wide = out.too_wide;
            let changed = !ask.moving && !out.more && s.detail != out.detail;
            if changed {
                s.detail = out.detail;
            }
            changed
        };
        if changed {
            self.app.detail(out.detail);
        }
        if out.short && !self.short.swap(true, Ordering::Relaxed) {
            log(Priority::Warn, "out of GPU memory: drawing only what shows, and trying again");
        } else if !out.short && !out.more {
            self.short.store(false, Ordering::Relaxed);
        }
        if self.settings.log {
            if ms > SLOW_MS && !self.settings.gpu_time {
                log(Priority::Info, &format!("slow frame: {ms:.1} ms, {} cell(s), missing {}, moving {}", out.rendered, out.missing, ask.moving));
            }
            lock(&self.timing).frame(t0, ms, ask.moving, &out);
        }
        if out.more {
            self.app.repaint();
        }
    }

    /// Nothing without an engine and a pack.
    fn draw(&self, frame: &FrameInfo, ask: Ask, t0: Instant) -> Result<Option<Drawn>, String> {
        let mut guard = lock(&self.inner);
        let inner = &mut *guard;
        let Some(engine) = &mut inner.live else { return Ok(None) };
        let (packs, retry) = {
            let mut pending = lock(&self.pending);
            (pending.packs.take(), std::mem::take(&mut pending.retry))
        };
        if let Some(packs) = packs {
            inner.packs = packs;
            inner.built = false;
        }
        if !inner.built {
            inner.built = true;
            engine.set_packs(&self.app, &inner.packs, &self.settings.look())?;
        }
        let Some(out) = engine.frame(frame, Ask { retry, ..ask })? else { return Ok(None) };
        if self.settings.gpu_time && (out.rendered > 0 || out.work > 0) {
            let (cpu_ms, t) = (t0.elapsed().as_secs_f64() * 1e3, Instant::now());
            engine.wait();
            let gpu_ms = t.elapsed().as_secs_f64() * 1e3;
            log(Priority::Info, &format!("{} cell(s), work {}: cpu {cpu_ms:.1} ms, gpu {gpu_ms:.1} ms, moving {}", out.rendered, out.work, ask.moving));
        }
        if !out.more && !ask.moving {
            engine.rest();
        }
        Ok(Some(out))
    }

    /// Inside MapLibre's render pass: place the cells.
    pub fn render(&self, frame: &FrameInfo) {
        if self.failed.load(Ordering::Relaxed) {
            return;
        }
        let t0 = Instant::now();
        // SAFETY: MapLibre is recording the frame's command buffer inside its render pass.
        let result = match &mut lock(&self.inner).live {
            Some(engine) => unsafe { engine.place(frame) },
            None => return,
        };
        if self.settings.log {
            let mut t = lock(&self.timing);
            t.worst_render_ms = t.worst_render_ms.max(t0.elapsed().as_secs_f64() * 1e3);
        }
        match result {
            Ok(true) => self.unplaced.store(0, Ordering::Relaxed),
            Ok(false) if self.unplaced.fetch_add(1, Ordering::Relaxed) < UNPLACED_MOST => self.app.repaint(),
            Ok(false) => self.fail("cannot place cells: out of memory"),
            Err(e) => self.fail(&format!("cannot place cells: {e}")),
        }
    }

    /// The layer is leaving the map (`lost`: with its device already gone).
    pub fn release(&self, lost: bool) {
        let Some(engine) = lock(&self.inner).live.take() else { return };
        if lost {
            engine.abandon();
        } else {
            // SAFETY: MapLibre calls this on its render thread with its device alive.
            unsafe { engine.close() };
        }
    }

    #[cfg(all(feature = "harness", not(feature = "rust-renderer")))]
    pub fn sabotage(&self) {
        if let Some(engine) = &lock(&self.inner).live {
            engine.sabotage();
        }
    }
}
