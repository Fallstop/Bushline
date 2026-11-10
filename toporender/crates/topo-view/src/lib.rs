//! A map view over a pack: a camera, a cache of uploaded tiles, and a frame
//! function. No windowing; the host supplies the device and the target.

use anyhow::Result;
use std::collections::{HashMap, HashSet};
use topo_core::geom::{BBox, Pt};
use topo_gpu::{Gpu, GpuTile, Renderer, View};
use topo_pack::{Entry, Header};

/// Tiles decoded and uploaded per frame at most, so a pan never stalls.
const LOADS_PER_FRAME: usize = 2;
/// Most tiles drawn at once. A view that would need more moves to a coarser
/// level, and past the coarsest the zoom stops.
const MAX_VISIBLE: usize = 48;
/// Uploaded tiles kept beyond the visible ones.
const CACHE_SPARE: usize = 8;
/// GPU memory all uploaded tiles may hold together. A real tile is a few
/// megabytes; a tile that would take the total past this is left blank.
const CACHE_BYTES: usize = 512 << 20;
/// Closest zoom, in ground metres per pixel.
const MIN_UNITS_PER_PX: f64 = 0.02;

/// A tile: overview level, then column and row in that level's grid.
pub type Key = (u8, i32, i32);

pub struct MapView {
    renderer: Renderer,
    header: Header,
    entries: HashMap<Key, Entry>,
    pack: Vec<u8>,
    /// Uploaded tiles and the frame each was last drawn in.
    tiles: HashMap<Key, (GpuTile, u64)>,
    /// Tiles that failed to decode; skipped rather than retried every frame.
    failed: HashSet<Key>,
    /// Tiles that did not fit beside what was on screen, and the tiles the
    /// view covered then. Retried once the view covers something else.
    crowded: HashSet<Key>,
    covered: Vec<Key>,
    /// Tiles drawn in the last frame.
    shown: Vec<Key>,
    frame: u64,
    /// Ground position at the centre of the view.
    pub center: Pt,
    /// Ground metres per output pixel.
    pub units_per_px: f64,
}

impl MapView {
    /// `pack` is a whole pack file. The view starts centred on its tiles.
    pub fn new(gpu: &Gpu, output: wgpu::TextureFormat, pack: Vec<u8>) -> Result<MapView> {
        let header = topo_pack::read_header(&pack)?;
        let style_scene = header.style.empty_scene();
        let mut renderer = Renderer::new(gpu, output, &style_scene.inks);
        renderer.set_patterns(gpu, &style_scene);
        let extent = header.tiles.iter().fold(BBox::EMPTY, |b, e| b.union(header.grid.at(e.level).bbox(e.tx, e.ty)));
        let center = Pt::new((extent.min_x + extent.max_x) / 2.0, (extent.min_y + extent.max_y) / 2.0);
        let entries = header.tiles.iter().map(|e| ((e.level, e.tx, e.ty), *e)).collect();
        Ok(MapView {
            renderer,
            header,
            entries,
            pack,
            tiles: HashMap::new(),
            failed: HashSet::new(),
            crowded: HashSet::new(),
            covered: Vec::new(),
            shown: Vec::new(),
            frame: 0,
            center,
            units_per_px: 4.0,
        })
    }

    /// Tiles currently uploaded, and tiles given up on (bad data or over budget).
    pub fn tile_counts(&self) -> (usize, usize) {
        (self.tiles.len(), self.failed.len())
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

    /// The coarsest zoom at which a `w` x `h` pixel view touches at most
    /// `MAX_VISIBLE` tiles wherever it sits: a view spanning `a` tiles one way
    /// can touch `floor(a) + 2`, so solve `(a + 2)(b + 2) = MAX_VISIBLE`.
    fn widest(&self, w: f64, h: f64) -> f64 {
        let (w, h) = (w.max(1.0), h.max(1.0));
        let root = ((w + h).powi(2) + w * h * (MAX_VISIBLE as f64 - 4.0)).sqrt();
        (self.header.grid.at(self.header.top_level()).tile_size * (root - (w + h)) / (w * h)).max(MIN_UNITS_PER_PX)
    }

    /// Draw the view into `target`. Returns true while tiles are still loading,
    /// in which case the host should draw another frame. `scale` is the plate
    /// resolution relative to the output (see `View::scale`).
    pub fn draw(&mut self, gpu: &Gpu, target: &wgpu::TextureView, width: u32, height: u32, scale: f32) -> bool {
        self.frame += 1;
        // A resize can leave the view wider than the limit `zoom_at` enforced.
        self.units_per_px = self.units_per_px.min(self.widest(width as f64, height as f64));
        let (hw, hh) = (width as f64 / 2.0 * self.units_per_px, height as f64 / 2.0 * self.units_per_px);
        let area = BBox::new(self.center.x - hw, self.center.y - hh, self.center.x + hw, self.center.y + hh);
        // The zoom limit keeps this to MAX_VISIBLE tiles; truncating is a backstop.
        let mut level = self.header.level_for(self.units_per_px);
        let cover = |level: u8| self.header.grid.at(level).cover(&area).unwrap_or_default();
        let mut tiles = cover(level);
        // A large window can need too many tiles of the level its scale asks for.
        for coarser in self.header.levels.iter().copied() {
            if tiles.len() <= MAX_VISIBLE {
                break;
            }
            if coarser > level {
                (level, tiles) = (coarser, cover(coarser));
            }
        }
        let mut wanted: Vec<Key> = tiles.into_iter().map(|(x, y)| (level, x, y)).collect();
        if wanted != self.covered {
            self.crowded.clear();
            self.covered.clone_from(&wanted);
        }
        wanted.retain(|k| self.entries.contains_key(k) && !self.failed.contains(k) && !self.crowded.contains(k));
        wanted.truncate(MAX_VISIBLE);
        let mut loads = 0;
        for key in &wanted {
            if self.tiles.contains_key(key) {
                continue;
            }
            if loads == LOADS_PER_FRAME {
                break;
            }
            loads += 1;
            let entry = self.entries[key];
            let scene = match self.header.slice(&self.pack, &entry).and_then(|bytes| self.header.tile(bytes)) {
                Ok(scene) => scene,
                // A bad tile is left blank; the rest of the map still draws.
                Err(_) => {
                    self.failed.insert(*key);
                    continue;
                }
            };
            let bbox = self.header.grid.at(key.0).bbox(key.1, key.2);
            let Ok(mesh) = topo_gpu::mesh::build(&scene, Pt::new(bbox.min_x, bbox.min_y), Some(bbox)) else {
                self.failed.insert(*key);
                continue;
            };
            // Counts bound how many tiles are held; this bounds how much they hold.
            // Spare tiles go first: only what is on screen can crowd out a new tile.
            let bytes = mesh.bytes() + scene.rasters.iter().map(|r| r.data.len()).sum::<usize>();
            let held = |tiles: &HashMap<Key, (GpuTile, u64)>| tiles.values().map(|t| t.0.bytes).sum::<usize>();
            if held(&self.tiles) + bytes > CACHE_BYTES {
                self.tiles.retain(|k, _| wanted.contains(k) || self.shown.contains(k));
            }
            if held(&self.tiles) + bytes > CACHE_BYTES {
                // Too big ever to fit, or only too big beside what is on screen now.
                if bytes > CACHE_BYTES {
                    self.failed.insert(*key)
                } else {
                    self.crowded.insert(*key)
                };
                continue;
            }
            let tile = self.renderer.upload(gpu, &mesh, &scene);
            self.tiles.insert(*key, (tile, self.frame));
        }
        // Changing level would flash blank while its tiles load, so the tiles
        // last shown stay up until every tile of the new level is in.
        let ready = wanted.iter().all(|k| self.tiles.contains_key(k));
        let other_level = self.shown.first().is_some_and(|k| k.0 != level);
        let show = if !ready && other_level { self.shown.clone() } else { wanted.clone() };
        for key in &show {
            if let Some(t) = self.tiles.get_mut(key) {
                t.1 = self.frame;
            }
        }
        // Keep what is on screen plus the most recently used few.
        let frame = self.frame;
        let mut spare: Vec<(Key, u64)> = self.tiles.iter().filter(|(_, t)| t.1 != frame).map(|(k, t)| (*k, t.1)).collect();
        if spare.len() > CACHE_SPARE {
            // Newest first; ties broken by key so exactly CACHE_SPARE survive.
            spare.sort_unstable_by(|a, b| b.1.cmp(&a.1).then(a.0.cmp(&b.0)));
            for (key, _) in &spare[CACHE_SPARE..] {
                self.tiles.remove(key);
            }
        }
        let visible: Vec<&GpuTile> = show.iter().filter_map(|k| self.tiles.get(k).map(|t| &t.0)).collect();
        let view = View { origin: Pt::new(area.min_x, area.max_y), units_per_px: self.units_per_px, width, height, scale };
        self.renderer.render(gpu, &view, &visible, target);
        self.shown = show;
        // Failed tiles were dropped from `wanted`, so this settles once the rest are in.
        wanted.iter().any(|k| !self.tiles.contains_key(k) && !self.failed.contains(k))
    }
}
