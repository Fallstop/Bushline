//! Tile-local positions onto a compact grid: line segments are cut to near
//! the tile first, so one long line cannot coarsen the grid for all the rest.

use crate::buffers::{LineInst, TileMesh, TriVertex};
use topo_core::geom::{BBox, Pt};

/// A line segment before its ends are put on the tile's grid.
#[derive(Clone, Copy)]
pub(crate) struct DraftLine {
    pub p0: [f32; 2],
    pub p1: [f32; 2],
    pub dist0: f32,
    pub width: f32,
    pub style: u32,
}

/// The part of segment `p0`-`p1` inside `b`, as a range of the parameter
/// along it (Liang-Barsky), or `None` if it misses.
pub(crate) fn cut_segment(p0: Pt, p1: Pt, b: &BBox) -> Option<(f64, f64)> {
    let (dx, dy) = (p1.x - p0.x, p1.y - p0.y);
    let (mut t0, mut t1) = (0.0f64, 1.0f64);
    for (p, q) in [(-dx, p0.x - b.min_x), (dx, b.max_x - p0.x), (-dy, p0.y - b.min_y), (dy, b.max_y - p0.y)] {
        if p == 0.0 {
            if q < 0.0 {
                return None;
            }
        } else if p < 0.0 {
            t0 = t0.max(q / p);
        } else {
            t1 = t1.min(q / p);
        }
    }
    (t0 <= t1).then_some((t0, t1))
}

/// Put every position on one grid of 65536 steps a side, its step a power of
/// two: a quarter metre for a level-0 tile, on which the pack's half-metre
/// coordinates are exact, and finer still for anything smaller.
pub(crate) fn quantise(out: &mut TileMesh, verts: &[([f32; 2], u32)], lines: &[DraftLine]) {
    let (mut lo, mut hi) = ([f32::MAX; 2], [f32::MIN; 2]);
    for p in verts.iter().map(|v| v.0).chain(lines.iter().flat_map(|l| [l.p0, l.p1])) {
        for i in 0..2 {
            lo[i] = lo[i].min(p[i]);
            hi[i] = hi[i].max(p[i]);
        }
    }
    if lo[0] > hi[0] {
        out.quant = [1.0, 0.0, 0.0];
        return;
    }
    // One step to spare for rounding the offset down onto the grid.
    let span = (hi[0] - lo[0]).max(hi[1] - lo[1]).max(1e-3);
    let step = 2f32.powi((span / 65534.0).log2().ceil() as i32);
    let o = lo.map(|v| (v / step).floor() * step);
    let q = |p: [f32; 2]| [0, 1].map(|i| ((p[i] - o[i]) / step).round().clamp(0.0, 65535.0) as u16);
    out.quant = [step, o[0], o[1]];
    out.verts = verts.iter().map(|&(p, ink)| TriVertex { pos: q(p), ink }).collect();
    out.lines = lines.iter().map(|l| LineInst { p0: q(l.p0), p1: q(l.p1), dist0: l.dist0, width: l.width, style: l.style }).collect();
}
