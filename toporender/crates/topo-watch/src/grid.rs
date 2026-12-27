//! The watch's national pixel grid (pebble/docs/formats.md).

use crate::codec::TILE;
use topo_core::geom::BBox;

/// Metres per pixel, by level index.
pub const LEVELS: [u32; 8] = [4, 8, 16, 32, 64, 128, 256, 512];

/// Rows count south from here, so that every level's tiles start on the same line.
pub const NORTH: i64 = 8_192_000;

/// Tiles along a side of a block, and blocks along a side of a page.
pub const BLOCK: i64 = 4;
pub const PAGE: i64 = 32;
pub const BLOCK_PX: i64 = BLOCK * TILE as i64;

/// The three main islands, Stewart Island and their neighbours.
pub const NZ: BBox = BBox { min_x: 1_080_000.0, min_y: 4_740_000.0, max_x: 2_100_000.0, max_y: 6_200_000.0 };

/// The renderer's rows count south from NZTM's own zero.
pub fn renderer_row(py: i64, metres_per_px: u32) -> i64 {
    py - NORTH / metres_per_px as i64
}

/// The blocks that `area` touches: first column and row, then one past the last.
pub fn blocks(area: &BBox, metres_per_px: u32) -> [i64; 4] {
    let m = (metres_per_px as i64 * BLOCK_PX) as f64;
    let row = |n: f64| (NORTH as f64 - n) / m;
    [(area.min_x / m).floor() as i64, row(area.max_y).floor() as i64, (area.max_x / m).ceil() as i64, row(area.min_y).ceil() as i64]
}
