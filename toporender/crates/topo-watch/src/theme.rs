//! The watch's colours for each class, for previews. Four colours fill a two by
//! two cell, which makes tints the screen has no colour for. The watch app's
//! tables in `pebble/common` match these.

use crate::class::*;
use crate::raster::Canvas;

type Cell = [u32; 4];

/// Half `a`, half `b`.
const fn half(a: u32, b: u32) -> Cell {
    [b, a, a, b]
}
const fn flat(c: u32) -> Cell {
    [c; 4]
}

/// Chosen on the colours measured from a Pebble Time 2 in sunlight, where pale
/// tints all but vanish, and still a map on a screen that shows them as written.
pub const DAY: [Cell; 16] = {
    let mut t = [flat(0xffffff); 16];
    t[PAPER_SHADE as usize] = half(0xffffff, 0xaaaaaa);
    t[FOREST as usize] = half(0xaaffaa, 0xaaff55);
    t[FOREST_SHADE as usize] = half(0xaaff55, 0x55aa55);
    t[SCRUB as usize] = half(0xffffff, 0xffff55);
    t[SCRUB_SHADE as usize] = half(0xffff55, 0xaaaa55);
    t[WATER as usize] = half(0x55aaff, 0xaaffff);
    t[STREAM as usize] = flat(0x0055aa);
    t[CONTOUR as usize] = flat(0xaa5500);
    t[INDEX as usize] = flat(0x550000);
    t[ROAD as usize] = flat(0xff5500);
    t[TRACK as usize] = flat(0xff0000);
    t[INK as usize] = flat(0x000000);
    t[ROCK as usize] = flat(0x555555);
    t[ICE as usize] = half(0xffffff, 0xaaffff);
    t[URBAN as usize] = half(0xffffff, 0xaaaaaa);
    t
};

pub fn colours(c: &Canvas, theme: &[Cell; 16]) -> Vec<u8> {
    let mut out = Vec::with_capacity(c.px.len() * 3);
    for y in 0..c.h {
        for x in 0..c.w {
            let phase = (((c.gy + y as i64) & 1) * 2 + ((c.gx + x as i64) & 1)) as usize;
            let v = theme[c.px[(y * c.w + x) as usize] as usize][phase];
            out.extend_from_slice(&[(v >> 16) as u8, (v >> 8) as u8, v as u8]);
        }
    }
    out
}
