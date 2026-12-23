//! A map view over a pack: a camera, a cache of uploaded tiles, and a frame
//! function. No windowing; the host supplies the device and the target.

mod availability;
mod cells;
mod loader;
pub mod mercator;
mod wire;

pub use availability::Detail;
pub use cells::CellJob;
pub use loader::{Prepared, prepare};
pub use topo_pack::map_header;
pub use wire::TransferLayout;

use anyhow::Result;
use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use topo_core::geom::{BBox, Pt};
use topo_gpu::{Gpu, GpuTile, PendingTile, Placement, Renderer, View};
use topo_pack::{Entry, Header};

/// A tile address in the pack: overview level, then column and row in that level's grid.
pub type Key = (u8, i32, i32);
/// Most tiles drawn at once. A view that would need more moves to a coarser
/// level, and past the coarsest the zoom stops.
const MAX_VISIBLE: usize = 48;
/// Uploaded tiles kept beyond the visible and prefetched ones.
const CACHE_SPARE: usize = 8;
/// Most tiles loaded ahead of need: the next coarser level, then neighbours.
const AHEAD: usize = 12;
/// GPU memory all uploaded tiles may hold together by default (see
/// `MapView::cache_bytes`). A real tile is a few megabytes; a tile that would
/// take the total past the budget is left blank.
pub const CACHE_BYTES: usize = 512 << 20;
/// Uploads go a slice at a time, for at most about `MapView::upload_time`
/// per frame (at least one slice): a fast device takes a large tile in one
/// frame, a slow one spreads it out.
const UPLOAD_SLICE: usize = 512 << 10;
/// Upload time per frame while the view moves, and while it is still.
pub const UPLOAD_TIME_MOVING: std::time::Duration = std::time::Duration::from_millis(4);
pub const UPLOAD_TIME_STILL: std::time::Duration = std::time::Duration::from_millis(24);
/// Closest zoom, in ground metres per pixel.
const MIN_UNITS_PER_PX: f64 = 0.02;

/// What the last `update` did, for diagnostics.
#[derive(Clone, Copy, Debug, Default)]
pub struct FrameStats {
    /// Tiles that finished uploading, and the milliseconds spent writing slices.
    pub uploads: u32,
    pub upload_ms: f64,
    /// Tiles the view needs that are not uploaded yet.
    pub missing: u32,
}

/// What a view holds, for diagnostics (see `MapView::holding`).
#[derive(Clone, Copy, Debug, Default)]
pub struct Holding {
    /// The level drawn (or wanted, before any tile is in) and its tile edge, ground metres.
    pub level: u8,
    pub tile_size: f64,
    /// Tiles drawn in the last frame.
    pub shown: usize,
    /// Ground area of every uploaded tile, all levels, square metres, and the GPU bytes they hold.
    pub loaded_m2: f64,
    pub gpu_bytes: usize,
}

/// The widest zoom a `w` x `h` pixel view of a pack may have, in ground
/// metres per pixel. The view must touch at most `MAX_VISIBLE` tiles of the
/// coarsest level wherever it sits: a view spanning `a` tiles one way can
/// touch `floor(a) + 2`, so solve `(a + 2)(b + 2) = MAX_VISIBLE`.
pub fn widest(header: &Header, w: f64, h: f64) -> f64 {
    let (w, h) = (w.max(1.0), h.max(1.0));
    let root = ((w + h).powi(2) + w * h * (MAX_VISIBLE as f64 - 4.0)).sqrt();
    let top = header.grid.at(header.top_level());
    let by_tiles = top.tile_size * (root - (w + h)) / (w * h);
    // An overview level is thinned for scales down to one where its tiles are
    // `TILE_PIXELS` wide; drawn much smaller than that it is all sub-pixel work.
    let by_detail = if header.top_level() > 0 { top.tile_size / topo_pack::TILE_PIXELS } else { f64::INFINITY };
    by_tiles.min(by_detail).max(MIN_UNITS_PER_PX)
}

/// Where prepared tiles come from: worker threads over a pack in memory, or
/// whatever a host supplies (a browser streams them over HTTP).
pub trait TileSource {
    /// Start preparing `requests`, most wanted first, as far as capacity allows;
    /// return every tile finished since the last call. Requests still in
    /// flight may be repeated and must be ignored.
    fn load(&mut self, requests: Vec<(Key, Entry)>) -> Vec<(Key, Result<Prepared>)>;
    /// Whether any request is still in flight.
    fn pending(&self) -> bool;
    /// A network source should let a pre-reconnect request finish, but
    /// discard its error so a still-wanted tile can be requested again.
    fn retry_pending(&mut self) {}
}

/// Deduplicate requests while a worker, or its reply, is outstanding. A
/// suspended overview may have replies waiting when connectivity returns.
#[derive(Default)]
pub struct PendingTiles(HashMap<Key, bool>);

impl PendingTiles {
    pub fn len(&self) -> usize {
        self.0.len()
    }

    pub fn is_empty(&self) -> bool {
        self.0.is_empty()
    }

    pub fn contains(&self, key: &Key) -> bool {
        self.0.contains_key(key)
    }

    pub fn start(&mut self, key: Key) {
        self.0.insert(key, false);
    }

    pub fn retry_pending(&mut self) {
        self.0.values_mut().for_each(|retry| *retry = true);
    }

    /// Retire the request. Publish successes and current failures only.
    pub fn finish(&mut self, key: &Key, success: bool) -> bool {
        self.0.remove(key).is_some_and(|retry| success || !retry)
    }
}

/// A source over a whole pack held in memory, prepared on worker threads
/// where the platform has them.
pub fn memory_source(header: Arc<Header>, pack: Vec<u8>) -> Result<Box<dyn TileSource>> {
    Ok(Box::new(loader::Loader::new(header, pack)?))
}

pub struct MapView {
    /// Built on first use, so the first frame asks for tiles before it
    /// spends time on pipelines and patterns.
    renderer: Option<Renderer>,
    output: wgpu::TextureFormat,
    transparent: bool,
    samples: u32,
    /// Whether the renderer's patterns are baked: a frame after its
    /// pipelines, so neither makes one long task of the first frame.
    baked: bool,
    /// Whether the last `update` held back requests for tiles ahead.
    held_back: bool,
    header: Arc<Header>,
    entries: HashMap<Key, Entry>,
    loader: Box<dyn TileSource>,
    /// Tiles on their way to the GPU, most wanted first, and the frame each was last wanted in.
    uploading: Vec<(Key, PendingTile, u64)>,
    /// Uploaded tiles and the frame each was last drawn in.
    tiles: HashMap<Key, (GpuTile, u64)>,
    /// Tiles that failed to decode; skipped rather than retried every frame.
    failed: HashSet<Key>,
    /// Tiles that did not fit beside what was on screen, and the tiles the
    /// view covered then. Retried once the view covers something else.
    crowded: HashSet<Key>,
    covered: Vec<Key>,
    /// Only use this where lookups can be served from local storage.
    pub local_levels: bool,
    /// State of the requested view, excluding any margin requested for panning.
    pub detail: Detail,
    /// One extra frame after a local miss can select a different cached level.
    pub reselect: bool,
    /// The level the last `update` chose.
    level: u8,
    /// See `pin_level`.
    pinned: Option<u8>,
    /// Tiles drawn in the last frame.
    shown: Vec<Key>,
    /// Those of them uploaded, and a count of how often that list has changed.
    drawn: Vec<Key>,
    generation: u64,
    frame: u64,
    pub stats: FrameStats,
    /// How long `update` may spend uploading per frame. A host raises it
    /// while the view is still, when there is no motion to keep smooth
    /// and tiles are wanted sooner.
    pub upload_time: std::time::Duration,
    /// GPU memory all uploaded tiles may hold together; a phone lowers it.
    pub cache_bytes: usize,
    /// Whether to load tiles ahead of need (see `ahead`). A host turns it off
    /// while something more wanted than a guess has the link.
    pub load_ahead: bool,
    /// Ask for no tiles at all, on screen or ahead; those already asked for
    /// still arrive. A host sets it while its view zooms too fast for a tile
    /// to arrive before the view has moved on to another level.
    pub hold_requests: bool,
    /// Ground position at the centre of the view.
    pub center: Pt,
    /// Ground metres per output pixel.
    pub units_per_px: f64,
}

impl MapView {
    /// `pack` is a whole pack file. The view starts centred on its tiles.
    pub fn new(gpu: &Gpu, output: wgpu::TextureFormat, pack: Vec<u8>) -> Result<MapView> {
        let header = Arc::new(topo_pack::read_header(&pack)?);
        let loader = loader::Loader::new(header.clone(), pack)?;
        Ok(Self::with_loader(gpu, output, header, loader))
    }

    /// Desktop viewer: keep the file open and fetch blocks on workers.
    #[cfg(not(target_arch = "wasm32"))]
    pub fn from_file(gpu: &Gpu, output: wgpu::TextureFormat, file: std::fs::File) -> Result<MapView> {
        let (header, file) = topo_pack::PackFile::from_file(file)?;
        let header = Arc::new(header);
        let loader = loader::Loader::from_file(header.clone(), file)?;
        Ok(Self::with_loader(gpu, output, header, loader))
    }

    fn with_loader(gpu: &Gpu, output: wgpu::TextureFormat, header: Arc<Header>, loader: loader::Loader) -> MapView {
        let mut map = Self::with_source(output, header, Box::new(loader));
        Self::renderer(&mut map.renderer, gpu, &map.header, output, false);
        map.bake(gpu);
        map
    }

    /// A view over a pack whose tiles come from `source`. The renderer is
    /// built in the first `update` that needs it, after the first requests.
    pub fn with_source(output: wgpu::TextureFormat, header: Arc<Header>, source: Box<dyn TileSource>) -> MapView {
        let extent = header.tiles.iter().fold(BBox::EMPTY, |b, e| b.union(header.grid.at(e.level).bbox(e.tx, e.ty)));
        let center = Pt::new((extent.min_x + extent.max_x) / 2.0, (extent.min_y + extent.max_y) / 2.0);
        let entries = header.tiles.iter().map(|e| ((e.level, e.tx, e.ty), *e)).collect();
        MapView {
            renderer: None,
            output,
            transparent: false,
            samples: topo_gpu::renderer::SAMPLES,
            baked: false,
            held_back: false,
            header,
            entries,
            loader: source,
            uploading: Vec::new(),
            tiles: HashMap::new(),
            failed: HashSet::new(),
            crowded: HashSet::new(),
            covered: Vec::new(),
            level: 0,
            pinned: None,
            local_levels: false,
            detail: Detail::Normal,
            reselect: false,
            shown: Vec::new(),
            drawn: Vec::new(),
            generation: 0,
            frame: 0,
            stats: FrameStats::default(),
            upload_time: UPLOAD_TIME_MOVING,
            cache_bytes: CACHE_BYTES,
            load_ahead: true,
            hold_requests: false,
            center,
            units_per_px: 4.0,
        }
    }

    fn renderer<'a>(renderer: &'a mut Option<Renderer>, gpu: &Gpu, header: &Header, output: wgpu::TextureFormat, transparent: bool) -> &'a mut Renderer {
        renderer.get_or_insert_with(|| {
            let style_scene = header.style.empty_scene();
            let mut renderer = Renderer::new(gpu, output, &style_scene.inks);
            renderer.transparent = transparent;
            renderer
        })
    }

    fn bake(&mut self, gpu: &Gpu) {
        if let Some(r) = self.renderer.as_mut().filter(|_| !self.baked) {
            r.set_patterns(gpu, &self.header.style.empty_scene());
            self.baked = true;
        }
    }

    /// Whether the next `update` has tiles ahead to ask for, held back while
    /// visible ones loaded, so the host should draw another frame.
    pub fn ahead_pending(&self) -> bool {
        self.held_back
    }

    /// Whether the next `update` has patterns to bake, so the host should draw another frame.
    pub fn patterns_pending(&self) -> bool {
        self.renderer.is_some() && !self.baked
    }

    /// The second half of `draw_area`: draw what `update` chose.
    pub fn render_shown(&mut self, gpu: &Gpu, target: &wgpu::TextureView, size: [u32; 2], scale: f32, place: &dyn Fn(Pt) -> Placement) {
        let renderer = Self::renderer(&mut self.renderer, gpu, &self.header, self.output, self.transparent);
        renderer.samples = self.samples;
        let visible: Vec<&GpuTile> = self.drawn.iter().filter_map(|k| self.tiles.get(k).map(|t| &t.0)).collect();
        renderer.render_placed(gpu, size, scale, place, &visible, target);
    }

    /// Whether tiles are part-way to the GPU, so the next frame has work.
    pub fn uploading(&self) -> bool {
        self.uploading.first().is_some_and(|u| u.2 == self.frame)
    }

    /// Changes whenever the tiles `render_shown` would draw change.
    pub fn shown_generation(&self) -> u64 {
        self.generation
    }

    /// Ground extent of every tile in the pack.
    pub fn extent(&self) -> BBox {
        self.entries.values().fold(BBox::EMPTY, |b, e| b.union(self.header.grid.at(e.level).bbox(e.tx, e.ty)))
    }

    /// Closest and widest zoom for a `w` x `h` pixel view, in ground metres per pixel.
    pub fn zoom_limits(&self, w: f64, h: f64) -> (f64, f64) {
        (MIN_UNITS_PER_PX, self.widest(w, h))
    }

    /// Samples per plate pixel to draw with (see `Renderer::samples`): 1 or
    /// `topo_gpu::renderer::SAMPLES`. Until `prepare_samples` has built
    /// them, frames use the default.
    pub fn set_samples(&mut self, samples: u32) {
        self.samples = samples;
    }

    /// Whether `prepare_samples` has work to do.
    pub fn needs_samples(&self) -> bool {
        self.renderer.as_ref().is_some_and(|r| r.needs_samples(self.samples))
    }

    /// Build the pipelines `set_samples` asked for: as costly as the first
    /// frame's, so a host calls it while the map is idle.
    pub fn prepare_samples(&mut self, gpu: &Gpu) {
        if let Some(r) = &mut self.renderer {
            r.prepare_samples(gpu, self.samples);
        }
    }

    /// Leave the output transparent where there are no tiles (see `Renderer::transparent`).
    pub fn set_transparent(&mut self, on: bool) {
        self.transparent = on;
        if let Some(r) = &mut self.renderer {
            r.transparent = on;
        }
    }

    /// Give back every tile's GPU memory; they load again when a view wants them.
    pub fn drop_tiles(&mut self) {
        self.tiles.clear();
        self.uploading.clear();
        self.shown.clear();
        if !self.drawn.is_empty() {
            self.drawn.clear();
            self.generation += 1;
        }
    }

    /// Try again the tiles given up on: a source that reads over a network
    /// fails for reasons that pass.
    pub fn forget_failed(&mut self) {
        self.failed.clear();
        self.loader.retry_pending();
    }

    /// Failed requests in this view only. A failed guess about where the user
    /// might pan next must not report a hole in the current map.
    pub fn visible_failures(&self) -> usize {
        if self.failed.is_empty() {
            return 0;
        }
        self.covered.iter().filter(|key| self.failed.contains(key)).count()
    }

    /// Tiles currently uploaded, and tiles given up on (bad data or over budget).
    pub fn tile_counts(&self) -> (usize, usize) {
        (self.tiles.len(), self.failed.len())
    }

    /// What the view holds: the level drawn, tiles shown, and the ground and
    /// GPU memory of every tile uploaded.
    pub fn holding(&self) -> Holding {
        let level = self.shown.first().or(self.covered.first()).map_or(0, |k| k.0);
        let edge = |l: u8| self.header.grid.at(l).tile_size;
        Holding {
            level,
            tile_size: edge(level),
            shown: self.drawn.len(),
            loaded_m2: self.tiles.keys().map(|k| edge(k.0).powi(2)).sum(),
            gpu_bytes: self.tiles.values().map(|t| t.0.bytes).sum(),
        }
    }

    /// Tiles drawn in the last frame, and tiles the view still lacks
    /// (loading or part-way to the GPU).
    pub fn shown_and_missing(&self) -> (usize, usize) {
        (self.drawn.len(), self.stats.missing as usize)
    }

    pub fn pan(&mut self, dx_px: f64, dy_px: f64) {
        self.center = Pt::new(self.center.x - dx_px * self.units_per_px, self.center.y + dy_px * self.units_per_px);
    }

    /// Zoom by `factor` (> 1 zooms in), keeping the ground under pixel
    /// (`x`, `y`) fixed. `w`, `h` are the view size in pixels.
    pub fn zoom_at(&mut self, factor: f64, x: f64, y: f64, w: f64, h: f64) {
        if !(factor.is_finite() && factor > 0.0) {
            return;
        }
        let next = (self.units_per_px / factor).clamp(MIN_UNITS_PER_PX, self.widest(w, h));
        // Move the centre by the zoom actually applied, so hitting a limit does not pan.
        let k = next / self.units_per_px;
        let (ox, oy) = ((x - w / 2.0) * self.units_per_px, (h / 2.0 - y) * self.units_per_px);
        self.center = Pt::new(self.center.x + ox * (1.0 - k), self.center.y + oy * (1.0 - k));
        self.units_per_px = next;
    }

    fn widest(&self, w: f64, h: f64) -> f64 {
        widest(&self.header, w, h)
    }

    /// Draw the view into `target`. Returns true while tiles are still loading,
    /// in which case the host should draw another frame. `scale` is the plate
    /// resolution relative to the output (see `View::scale`).
    pub fn draw(&mut self, gpu: &Gpu, target: &wgpu::TextureView, width: u32, height: u32, scale: f32) -> bool {
        // A resize can leave the view wider than the limit `zoom_at` enforced.
        self.units_per_px = self.units_per_px.min(self.widest(width as f64, height as f64));
        let (hw, hh) = (width as f64 / 2.0 * self.units_per_px, height as f64 / 2.0 * self.units_per_px);
        let area = BBox::new(self.center.x - hw, self.center.y - hh, self.center.x + hw, self.center.y + hh);
        let view = View { origin: Pt::new(area.min_x, area.max_y), units_per_px: self.units_per_px, width, height, scale };
        self.draw_area(gpu, target, [width, height], scale, area, self.units_per_px, &|at| view.placement(at))
    }

    /// Draw with the host's camera, in any projection: `area` is the ground
    /// (pack coordinates) the output shows, `units_per_px` the ground metres
    /// per output pixel, and `place` maps ground to output pixels. The camera
    /// in `center` and `units_per_px` is ignored. Returns true while tiles
    /// are still loading. A view wider than `zoom_limits` draws only part.
    #[allow(clippy::too_many_arguments)]
    pub fn draw_area(
        &mut self,
        gpu: &Gpu,
        target: &wgpu::TextureView,
        size: [u32; 2],
        scale: f32,
        area: BBox,
        units_per_px: f64,
        place: &dyn Fn(Pt) -> Placement,
    ) -> bool {
        let loading = self.update(gpu, area, units_per_px);
        self.render_shown(gpu, target, size, scale, place);
        loading
    }

    /// The level to draw `area` at `units_per_px`: the one its scale asks
    /// for, or a coarser one if the area would need too many of its tiles.
    pub fn choose_level(&self, area: &BBox, units_per_px: f64) -> u8 {
        let mut level = self.header.level_for(units_per_px);
        let count = |level: u8| self.header.grid.at(level).cover(area).map_or(usize::MAX, |t| t.len());
        // A large window can need too many tiles of the level its scale asks for.
        for coarser in self.header.levels.iter().copied() {
            if count(level) <= MAX_VISIBLE {
                break;
            }
            if coarser > level {
                level = coarser;
            }
        }
        level
    }

    /// Draw this level whatever the area (`None`: choose per frame, as
    /// `choose_level` does). A host that keeps what it draws pins the level
    /// it started with: a change of level changes every tile, and so
    /// everything it has kept.
    pub fn pin_level(&mut self, level: Option<u8>) {
        self.pinned = level;
    }

    /// The first half of `draw_area`: take in finished tiles, ask for more,
    /// and choose what to show. A host that keeps the last frame can skip
    /// `render_shown` while the camera and `shown_generation` are unchanged.
    pub fn update(&mut self, gpu: &Gpu, area: BBox, units_per_px: f64) -> bool {
        self.update_view(gpu, area, area, units_per_px)
    }

    /// As `update`, with a smaller viewport than the cells being prepared.
    pub fn update_view(&mut self, gpu: &Gpu, area: BBox, view: BBox, units_per_px: f64) -> bool {
        self.frame += 1;
        self.stats = FrameStats::default();
        // Before any upload or draw, so no tile is ever drawn without its patterns.
        self.bake(gpu);
        // The zoom limit keeps this to MAX_VISIBLE tiles; truncating is a backstop.
        let preferred = self.pinned.unwrap_or_else(|| self.choose_level(&area, units_per_px));
        let level = self.local_level(preferred, &view, &area);
        let failures = self.failed.len();
        let tiles = self.header.grid.at(level).cover(&area).unwrap_or_default();
        self.level = level;
        let mut wanted: Vec<Key> = tiles.into_iter().map(|(x, y)| (level, x, y)).collect();
        if wanted != self.covered {
            self.crowded.clear();
            self.covered.clone_from(&wanted);
        }
        let usable = |k: &Key| self.entries.contains_key(k) && !self.failed.contains(k) && !self.crowded.contains(k);
        wanted.retain(usable);
        wanted.truncate(MAX_VISIBLE);
        let mut ahead = if self.load_ahead { self.ahead(level, &area) } else { Vec::new() };
        ahead.retain(|k| usable(k) && !wanted.contains(k));
        ahead.truncate(AHEAD);
        // Most wanted first: on screen, then ahead.
        let rank = |k: &Key| wanted.iter().chain(&ahead).position(|w| w == k);
        // Uploads no longer wanted wait at the back, as spare uploaded tiles do,
        // since views come back; past CACHE_SPARE the longest unwanted go.
        for u in &mut self.uploading {
            if rank(&u.0).is_some() {
                u.2 = self.frame;
            }
        }
        self.uploading.sort_by_key(|u| (rank(&u.0).is_none(), rank(&u.0), std::cmp::Reverse(u.2)));
        let spare = self.uploading.iter().position(|u| rank(&u.0).is_none()).unwrap_or(self.uploading.len());
        self.uploading.truncate(spare + CACHE_SPARE);
        let fetched = |k: &Key| self.tiles.contains_key(k) || self.uploading.iter().any(|u| u.0 == *k);
        // Tiles ahead wait until every visible one has arrived: on a slow link
        // they would share it with, and so delay, what is on screen.
        let ahead_now: &[Key] = if wanted.iter().all(fetched) { &ahead } else { &[] };
        // Held back this frame: the host must come back to ask for them.
        let held_back = ahead_now.is_empty() && ahead.iter().any(|k| !fetched(k));
        self.held_back = held_back;
        let requests = match self.hold_requests {
            true => Vec::new(),
            false => wanted.iter().chain(ahead_now).filter(|k| !fetched(k)).map(|k| (*k, self.entries[k])).collect(),
        };
        for (key, result) in self.loader.load(requests) {
            let needed = wanted.contains(&key);
            let Ok(prepared) = result else {
                self.failed.insert(key);
                continue;
            };
            // Counts bound how many tiles are held; this bounds how much they hold.
            // Spare tiles go first: only what is on screen can crowd out a new tile.
            let prepared = prepared.into_upload();
            let bytes = prepared.bytes();
            let held = |tiles: &HashMap<Key, (GpuTile, u64)>, uploads: &[(Key, PendingTile, u64)]| {
                tiles.values().map(|t| t.0.bytes).sum::<usize>() + uploads.iter().map(|u| u.1.bytes()).sum::<usize>()
            };
            // A tile loaded ahead never evicts anything to make room for itself.
            if needed && held(&self.tiles, &self.uploading) + bytes > self.cache_bytes {
                self.tiles.retain(|k, _| wanted.contains(k) || self.shown.contains(k));
                // A pan can leave most of the budget in part-written buffers.
                if held(&self.tiles, &self.uploading) + bytes > self.cache_bytes {
                    self.uploading.retain(|(k, _, _)| wanted.contains(k));
                }
            }
            if held(&self.tiles, &self.uploading) + bytes > self.cache_bytes {
                // Too big ever to fit, or only too big beside what is on screen now.
                if bytes > self.cache_bytes {
                    self.failed.insert(key)
                } else {
                    self.crowded.insert(key)
                };
                continue;
            }
            if self.renderer.is_none() {
                // A tile before any frame was drawn: no frame comes between to bake in.
                Self::renderer(&mut self.renderer, gpu, &self.header, self.output, self.transparent);
                self.bake(gpu);
            }
            let renderer = self.renderer.as_mut().expect("just built");
            let source = prepared.bulk.expect("into_upload provides the arrays");
            let pending = renderer.begin_upload_from(gpu, &prepared.mesh, &prepared.scene, source);
            // A tile that arrives unwanted waits too, in case the view comes back.
            let at = if rank(&key).is_some() { self.frame } else { 0 };
            self.uploading.push((key, pending, at));
        }
        // Uploads go a slice per frame, most wanted first, so a large tile or
        // several at once never stall a frame for long.
        self.uploading.sort_by_key(|u| (rank(&u.0).is_none(), rank(&u.0), std::cmp::Reverse(u.2)));
        // Slices are sent as they are written, even if nothing is drawn, so the
        // copy is timed here and never piles up behind a later frame.
        let t0 = web_time::Instant::now();
        while t0.elapsed() < self.upload_time && self.uploading.first().is_some_and(|u| rank(&u.0).is_some()) {
            self.uploading[0].1.advance(gpu, UPLOAD_SLICE);
            gpu.queue.submit([]);
            if self.uploading[0].1.is_done() {
                let (key, pending, _) = self.uploading.remove(0);
                self.tiles.insert(key, (pending.finish(), self.frame));
                self.stats.uploads += 1;
            }
        }
        self.stats.upload_ms = t0.elapsed().as_secs_f64() * 1e3;
        // Changing level would flash blank while its tiles load, so the tiles
        // last shown stay up until every tile of the new level is in.
        let ready = wanted.iter().all(|k| self.tiles.contains_key(k));
        let other_level = self.shown.first().is_some_and(|k| k.0 != level);
        let show = if !ready && other_level { self.shown.clone() } else { wanted.clone() };
        // Wanted tiles count as used even while the old level is still shown:
        // otherwise, with more of them than spare slots, those loaded first
        // were evicted before the last arrived, and the level never came in.
        for key in show.iter().chain(&wanted).chain(&ahead) {
            if let Some(t) = self.tiles.get_mut(key) {
                t.1 = self.frame;
            }
        }
        // Keep what is on screen and ahead, plus the most recently used few.
        let frame = self.frame;
        let mut spare: Vec<(Key, u64)> = self.tiles.iter().filter(|(_, t)| t.1 != frame).map(|(k, t)| (*k, t.1)).collect();
        if spare.len() > CACHE_SPARE {
            // Newest first; ties broken by key so exactly CACHE_SPARE survive.
            spare.sort_unstable_by(|a, b| b.1.cmp(&a.1).then(a.0.cmp(&b.0)));
            for (key, _) in &spare[CACHE_SPARE..] {
                self.tiles.remove(key);
            }
        }
        let drawn: Vec<Key> = show.iter().copied().filter(|k| self.tiles.contains_key(k)).collect();
        if drawn != self.drawn {
            self.drawn = drawn;
            self.generation += 1;
        }
        self.shown = show;
        self.stats.missing = wanted.iter().filter(|k| !self.tiles.contains_key(k)).count() as u32;
        self.detail = match self.gaps(level, &view) {
            Detail::Normal if level > preferred => Detail::Reduced,
            other => other,
        };
        self.reselect = self.local_levels && self.failed.len() != failures && self.local_level(preferred, &view, &area) != level;
        // Failed tiles were dropped from `wanted`, so this settles once the rest are in.
        self.reselect
            || self.loader.pending()
            || self.uploading()
            || held_back
            || wanted.iter().any(|k| !self.tiles.contains_key(k) && !self.failed.contains(k) && !self.crowded.contains(k))
    }

    /// Tiles worth loading before they are needed: the next coarser level
    /// over this view, so zooming out never shows a gap, then this level's
    /// tiles within half a view of the edges, nearest first.
    fn ahead(&self, level: u8, area: &BBox) -> Vec<Key> {
        let mut out = Vec::new();
        if let Some(up) = self.header.levels.iter().copied().find(|l| *l > level) {
            let cover = self.header.grid.at(up).cover(area).unwrap_or_default();
            if cover.len() <= AHEAD / 2 {
                out.extend(cover.into_iter().map(|(x, y)| (up, x, y)));
            }
        }
        let (gw, gh) = ((area.max_x - area.min_x) / 2.0, (area.max_y - area.min_y) / 2.0);
        let grown = BBox::new(area.min_x - gw, area.min_y - gh, area.max_x + gw, area.max_y + gh);
        let grid = self.header.grid.at(level);
        let mut ring = grid.cover(&grown).unwrap_or_default();
        let (cx, cy) = ((area.min_x + area.max_x) / 2.0, (area.min_y + area.max_y) / 2.0);
        let distance = |t: &(i32, i32)| {
            let b = grid.bbox(t.0, t.1);
            ((b.min_x + b.max_x) / 2.0 - cx).hypot((b.min_y + b.max_y) / 2.0 - cy)
        };
        ring.sort_by(|a, b| distance(a).total_cmp(&distance(b)));
        out.extend(ring.into_iter().map(|(x, y)| (level, x, y)));
        out
    }
}

#[cfg(all(test, not(target_arch = "wasm32")))]
mod tests;
