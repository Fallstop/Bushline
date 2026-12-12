//! A missed fetch ahead of a pan is not a hole in the map. Inspect only the
//! requested sheet inside the screen, independently of any prefetch margin.

use crate::{MAX_VISIBLE, MapView};
use topo_core::geom::BBox;

/// Host display state. Keep values stable for the Android and browser bridges.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
#[repr(u8)]
pub enum Detail {
    #[default]
    Normal,
    Partial,
    Missing,
    Reduced,
}

const MAX_MAP_LEVEL: u8 = 4;

/// Android and web limit the Topo250 overview to level 4 (640 m per
/// pixel). The two wider levels have a seam across Canterbury. Give the
/// downloader, zoom selector and prefetcher the same usable index.
pub fn map_header(head: &[u8]) -> anyhow::Result<topo_pack::Header> {
    let mut header = topo_pack::read_header(head)?;
    header.levels.retain(|&level| level <= MAX_MAP_LEVEL);
    header.tiles.retain(|e| e.level <= MAX_MAP_LEVEL);
    anyhow::ensure!(header.levels.first() == Some(&0), "missing native Topo level");
    Ok(header)
}

impl MapView {
    /// Prefer a different level of the same edition only when every requested
    /// tile on screen has failed. No guessed coastline from a neighbouring tile.
    /// A caller must opt in when its source can check local storage cheaply.
    pub(crate) fn local_level(&self, preferred: u8, view: &BBox, wanted: &BBox) -> u8 {
        if !self.local_levels || self.gaps(preferred, view) != Detail::Missing {
            return preferred;
        }
        self.header
            .levels
            .iter()
            .copied()
            .filter(|&level| level != preferred && level <= MAX_MAP_LEVEL)
            .filter(|&level| {
                // A small screen may already have all the finer tiles from a
                // closer look. Never expand a wide view to hundreds of requests.
                let grid = self.header.grid.at(level);
                let size = grid.tile_size;
                let bound = ((wanted.max_x - wanted.min_x) / size).ceil() * ((wanted.max_y - wanted.min_y) / size).ceil();
                if bound > MAX_VISIBLE as f64 || grid.cover(wanted).is_none_or(|keys| keys.len() > MAX_VISIBLE) {
                    return false;
                }
                grid.cover(view).is_some_and(|tiles| {
                    tiles.into_iter().any(|(x, y)| {
                        let key = (level, x, y);
                        self.entries.contains_key(&key) && !self.failed.contains(&key)
                    })
                })
            })
            .min_by_key(|&level| (level.abs_diff(preferred), level < preferred))
            .unwrap_or(preferred)
    }

    pub(crate) fn gaps(&self, level: u8, view: &BBox) -> Detail {
        if self.failed.is_empty() {
            return Detail::Normal;
        }
        let mut missing = false;
        let mut available = false;
        for (x, y) in self.header.grid.at(level).cover(view).unwrap_or_default() {
            let key = (level, x, y);
            if self.failed.contains(&key) {
                missing = true;
            } else if self.entries.contains_key(&key) {
                available = true;
            }
        }
        match (missing, available) {
            (true, true) => Detail::Partial,
            (true, false) => Detail::Missing,
            _ => Detail::Normal,
        }
    }
}
