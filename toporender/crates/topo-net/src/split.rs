//! Cutting edges where they leave a tile, so that every edge lies within one
//! tile and is written in it. Without this an edge whose shape strays through
//! a tile holding neither of its junctions could not be found from there.

use crate::Q;
use crate::encode::EdgeIn;
use crate::file::Grid;

/// The tile a stretch between two lattice points lies in: its midpoint's.
fn key_of(grid: &Grid, a: Q, b: Q) -> (i32, i32) {
    let t = 2 * i64::from(grid.tile);
    ((i64::from(a.0) + i64::from(b.0)).div_euclid(t) as i32, (i64::from(a.1) + i64::from(b.1)).div_euclid(t) as i32)
}

/// The edge's points with one added wherever a segment crosses a tile boundary.
fn with_crossings(grid: &Grid, line: &[Q]) -> Vec<Q> {
    let mut out = vec![line[0]];
    for w in line.windows(2) {
        let (a, b) = (w[0], w[1]);
        let mut cuts: Vec<(f64, Q)> = Vec::new();
        for axis in 0..2 {
            let (from, to) = if axis == 0 { (a.0, b.0) } else { (a.1, b.1) };
            let (lo, hi) = (from.min(to), from.max(to));
            // Boundaries strictly between the segment's ends.
            let mut k = lo.div_euclid(grid.tile) + 1;
            while k * grid.tile < hi {
                let v = k * grid.tile;
                let t = f64::from(v - from) / f64::from(to - from);
                let other = |p: i32, q: i32| (f64::from(p) + f64::from(q - p) * t).round() as i32;
                cuts.push((t, if axis == 0 { (v, other(a.1, b.1)) } else { (other(a.0, b.0), v) }));
                k += 1;
            }
        }
        cuts.sort_by(|x, y| x.0.total_cmp(&y.0));
        for (_, p) in cuts {
            if out.last() != Some(&p) && p != b {
                out.push(p);
            }
        }
        if out.last() != Some(&b) {
            out.push(b);
        }
    }
    // A stretch from a tile's right side to its top has both ends in the
    // neighbours those sides belong to; give it a point of the tile's own.
    let mut inside = Vec::with_capacity(out.len());
    for w in out.windows(2) {
        inside.push(w[0]);
        let home = key_of(grid, w[0], w[1]);
        let mid = (((i64::from(w[0].0) + i64::from(w[1].0)) / 2) as i32, ((i64::from(w[0].1) + i64::from(w[1].1)) / 2) as i32);
        if grid.key(w[0]) != home && grid.key(w[1]) != home && grid.key(mid) == home {
            inside.push(mid);
        }
    }
    inside.push(out[out.len() - 1]);
    inside
}

/// Cuts every edge into pieces that each lie in one tile and have a junction
/// in it, adding junctions at the cuts.
pub(crate) fn by_tile(grid: &Grid, nodes: &mut Vec<Q>, edges: &[EdgeIn]) -> Vec<EdgeIn> {
    let mut out = Vec::with_capacity(edges.len());
    for e in edges {
        let mut line = Vec::with_capacity(e.mid.len() + 2);
        line.push(nodes[e.a as usize]);
        line.extend(&e.mid);
        line.push(nodes[e.b as usize]);
        let line = with_crossings(grid, &line);
        if line.len() < 2 {
            // Both junctions on one lattice point: nothing to cut.
            out.push(EdgeIn { a: e.a, b: e.b, class: e.class, flags: e.flags, name: e.name, mid: Vec::new() });
            continue;
        }
        // Cut where the tile changes; then once more inside any piece whose
        // junctions both sit on the tile's far sides and so belong to neighbours.
        let mut cuts: Vec<usize> = (1..line.len() - 1).filter(|&i| key_of(grid, line[i - 1], line[i]) != key_of(grid, line[i], line[i + 1])).collect();
        let bounds: Vec<usize> = std::iter::once(0).chain(cuts.iter().copied()).chain([line.len() - 1]).collect();
        for w in bounds.windows(2) {
            let (i, j) = (w[0], w[1]);
            let home = key_of(grid, line[i], line[i + 1]);
            if grid.key(line[i]) != home && grid.key(line[j]) != home {
                cuts.extend((i + 1..j).find(|&m| grid.key(line[m]) == home));
            }
        }
        cuts.sort_unstable();
        let mut from = (e.a, 0);
        for &c in cuts.iter().chain([&(line.len() - 1)]) {
            let to = if c == line.len() - 1 {
                e.b
            } else {
                nodes.push(line[c]);
                nodes.len() as u32 - 1
            };
            out.push(EdgeIn { a: from.0, b: to, class: e.class, flags: e.flags, name: e.name, mid: line[from.1 + 1..c].to_vec() });
            from = (to, c);
        }
    }
    out
}
