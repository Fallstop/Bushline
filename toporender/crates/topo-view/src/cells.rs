//! Drawing a view in pieces, for a host that keeps what it draws (cached
//! cells): which tiles a piece needs, and drawing them at once or a part
//! per frame.

use crate::{Key, MapView};
use topo_core::geom::{BBox, Pt};
use topo_gpu::{Gpu, GpuTile, Placement};

/// A drawing in progress: see `MapView::begin_cell`.
pub struct CellJob {
    keys: Vec<Key>,
    pub slices: topo_gpu::Slices,
}

impl MapView {
    /// What to draw over `area`, for a host that draws the view in pieces
    /// and keeps them (see `render_keys`): every uploaded tile of the level
    /// the last `update` chose that touches it, and true, once each such tile
    /// is uploaded or given up on. Until then, the tiles on show that touch
    /// it (which may be another level's) and false.
    pub fn region(&self, area: &BBox) -> (Vec<Key>, bool) {
        let cover: Vec<Key> = self.header.grid.at(self.level).cover(area).unwrap_or_default().into_iter().map(|(x, y)| (self.level, x, y)).collect();
        let settled = |k: &Key| self.tiles.contains_key(k) || !self.entries.contains_key(k) || self.failed.contains(k) || self.crowded.contains(k);
        if cover.iter().all(settled) {
            return (cover.into_iter().filter(|k| self.tiles.contains_key(k)).collect(), true);
        }
        let touches = |k: &Key| {
            let b = self.header.grid.at(k.0).bbox(k.1, k.2);
            b.min_x < area.max_x && b.max_x > area.min_x && b.min_y < area.max_y && b.max_y > area.min_y
        };
        (self.drawn.iter().copied().filter(touches).collect(), false)
    }

    /// Draw the uploaded tiles among `keys` into `target`, as `render_shown`
    /// draws every tile on show: for a host that draws the view in pieces.
    pub fn render_keys(&mut self, gpu: &Gpu, target: &wgpu::TextureView, size: [u32; 2], place: &dyn Fn(Pt) -> Placement, keys: &[Key]) {
        let renderer = Self::renderer(&mut self.renderer, gpu, &self.header, self.output, self.transparent);
        renderer.samples = self.samples;
        let tiles: Vec<&GpuTile> = keys.iter().filter_map(|k| self.tiles.get(k).map(|t| &t.0)).collect();
        renderer.render_placed(gpu, size, 1.0, place, &tiles, target);
    }

    /// Start drawing the uploaded tiles among `keys` a part per frame (see
    /// `topo_gpu::Slices`). One such drawing at a time: it owns the plates.
    pub fn begin_cell(&mut self, gpu: &Gpu, size: [u32; 2], place: &dyn Fn(Pt) -> Placement, keys: &[Key]) -> CellJob {
        let keys: Vec<Key> = keys.iter().copied().filter(|k| self.tiles.contains_key(k)).collect();
        let renderer = Self::renderer(&mut self.renderer, gpu, &self.header, self.output, self.transparent);
        renderer.samples = self.samples;
        let tiles: Vec<&GpuTile> = keys.iter().map(|k| &self.tiles[k].0).collect();
        let slices = renderer.begin_slices(gpu, size, place, &tiles);
        CellJob { keys, slices }
    }

    /// Draw about `budget` more of `job` (see `Slices::total`). `Some(true)`
    /// once only `finish_cell` is left; `None` if a tile it draws has been
    /// evicted, which ends it.
    pub fn advance_cell(&mut self, gpu: &Gpu, job: &mut CellJob, budget: u64) -> Option<bool> {
        let frame = self.frame;
        for key in &job.keys {
            // In use: not to be evicted from under the job.
            self.tiles.get_mut(key)?.1 = frame;
        }
        let tiles: Vec<&GpuTile> = job.keys.iter().map(|k| &self.tiles[k].0).collect();
        Some(self.renderer.as_mut()?.advance_slices(gpu, &mut job.slices, &tiles, budget))
    }

    /// Compose a job whose `advance_cell` returned `Some(true)` into `target`.
    pub fn finish_cell(&mut self, gpu: &Gpu, job: CellJob, target: &wgpu::TextureView) {
        if let Some(renderer) = &mut self.renderer {
            renderer.finish_slices(gpu, job.slices, target);
        }
    }

    /// Do one step of what the first frame would otherwise do (build the
    /// pipelines, then bake the patterns); true if there was one. A host
    /// with a pack not yet on show calls this while idle, so the first frame
    /// that shows it is not a long one.
    pub fn warm(&mut self, gpu: &Gpu) -> bool {
        if self.renderer.is_none() {
            Self::renderer(&mut self.renderer, gpu, &self.header, self.output, self.transparent);
            return true;
        }
        if !self.baked {
            self.bake(gpu);
            return true;
        }
        false
    }
}
