//! One grid per tile. The bounds include the ends of clipped strokes so
//! one very long grid line cannot coarsen the grid for the entire tile.

use crate::buffers::{TileMesh, TriVertex};
use topo_core::geom::{BBox, Pt};

#[derive(Clone, Copy)]
pub(crate) struct Grid {
    offset: [f32; 2],
    scale: f32,
}

impl Grid {
    /// 65536 steps a side, each a power of two. A level-0 tile normally
    /// gets a quarter-metre step, exact for the pack's half-metre positions.
    pub fn quantise(out: &mut TileMesh, verts: &[([f32; 2], u32)], lines: BBox) -> Self {
        let (mut lo, mut hi) = ([f32::MAX; 2], [f32::MIN; 2]);
        let local = |x, y| [(x - out.origin.x) as f32, (y - out.origin.y) as f32];
        if lines.min_x <= lines.max_x {
            lo = local(lines.min_x, lines.min_y);
            hi = local(lines.max_x, lines.max_y);
        }
        for &(p, _) in verts {
            for i in 0..2 {
                lo[i] = lo[i].min(p[i]);
                hi[i] = hi[i].max(p[i]);
            }
        }
        if lo[0] > hi[0] {
            out.quant = [1.0, 0.0, 0.0];
            return Self { offset: [0.0; 2], scale: 1.0 };
        }
        // One step to spare for rounding the offset down onto the grid.
        let span = (hi[0] - lo[0]).max(hi[1] - lo[1]).max(1e-3);
        let step = 2f32.powi((span / 65534.0).log2().ceil() as i32);
        let offset = lo.map(|v| (v / step).floor() * step);
        let grid = Self { offset, scale: step.recip() };
        out.quant = [step, offset[0], offset[1]];
        out.verts = verts.iter().map(|&(p, ink)| TriVertex { pos: grid.point(p), ink }).collect();
        grid
    }

    pub fn point(self, p: [f32; 2]) -> [u16; 2] {
        // The saturating cast also clamps to the grid. Add in f64 so the
        // f32 immediately below 0.5 cannot round up to 1 in the addition.
        [0, 1].map(|i| (f64::from((p[i] - self.offset[i]) * self.scale) + 0.5) as u16)
    }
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn saturating_round_preserves_grid_ties_and_neighbours() {
        for step in [1.0 / 1024.0, 0.25, 1.0, 32.0] {
            let grid = Grid { offset: [0.0, -127.0], scale: 1.0 / step };
            for q in [-5.0f32, 0.0, 0.5, 1.5, 243.5, 65534.5, 65535.0, 70000.0] {
                for v in [q.next_down(), q, q.next_up()] {
                    let p = grid.offset.map(|o| o + v * step);
                    let expected = [0, 1].map(|i| ((p[i] - grid.offset[i]) / step).round().clamp(0.0, 65535.0) as u16);
                    assert_eq!(grid.point(p), expected);
                }
            }
        }
    }
}
