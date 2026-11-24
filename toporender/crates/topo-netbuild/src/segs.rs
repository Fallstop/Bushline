//! Every segment of every line in a flat grid, for "what is near here".

use crate::Line;
use rayon::prelude::*;
use topo_core::geom::Pt;

pub const CELL: f64 = 64.0;

pub struct SegIndex {
    /// (cell, line, segment), sorted.
    entries: Vec<(u64, u32, u32)>,
}

pub fn cell(x: f64, y: f64) -> u64 {
    (((x / CELL).floor() as i64 as u64) << 32) | ((y / CELL).floor() as i64 as u64 & 0xffff_ffff)
}

/// Nearest point on a segment: how far along it (0 to 1) and the squared distance.
pub fn on_segment(p: Pt, a: Pt, b: Pt) -> (f64, f64) {
    let (dx, dy) = (b.x - a.x, b.y - a.y);
    let len2 = dx * dx + dy * dy;
    let t = if len2 == 0.0 { 0.0 } else { (((p.x - a.x) * dx + (p.y - a.y) * dy) / len2).clamp(0.0, 1.0) };
    (t, (a.x + dx * t - p.x).powi(2) + (a.y + dy * t - p.y).powi(2))
}

impl SegIndex {
    pub fn new(lines: &[Line]) -> SegIndex {
        let mut entries: Vec<(u64, u32, u32)> = lines
            .par_iter()
            .enumerate()
            .flat_map_iter(|(li, l)| {
                l.pts.windows(2).enumerate().flat_map(move |(si, w)| {
                    let (x0, x1) = ((w[0].x.min(w[1].x) / CELL).floor() as i64, (w[0].x.max(w[1].x) / CELL).floor() as i64);
                    let (y0, y1) = ((w[0].y.min(w[1].y) / CELL).floor() as i64, (w[0].y.max(w[1].y) / CELL).floor() as i64);
                    (x0..=x1).flat_map(move |x| (y0..=y1).map(move |y| (((x as u64) << 32) | (y as u64 & 0xffff_ffff), li as u32, si as u32)))
                })
            })
            .collect();
        entries.par_sort_unstable();
        SegIndex { entries }
    }

    fn cell_entries(&self, key: u64) -> &[(u64, u32, u32)] {
        let lo = self.entries.partition_point(|e| e.0 < key);
        let hi = lo + self.entries[lo..].partition_point(|e| e.0 == key);
        &self.entries[lo..hi]
    }

    /// Calls `f(line, segment)` for every segment in a cell within `r` of `p`.
    /// A segment spanning several cells is reported once per cell.
    pub fn near(&self, p: Pt, r: f64, mut f: impl FnMut(u32, u32)) {
        let (x0, x1) = (((p.x - r) / CELL).floor() as i64, ((p.x + r) / CELL).floor() as i64);
        let (y0, y1) = (((p.y - r) / CELL).floor() as i64, ((p.y + r) / CELL).floor() as i64);
        for x in x0..=x1 {
            for y in y0..=y1 {
                for &(_, l, s) in self.cell_entries(((x as u64) << 32) | (y as u64 & 0xffff_ffff)) {
                    f(l, s);
                }
            }
        }
    }

    /// The nearest place on any line within `r` of `p` that `keep` accepts:
    /// (line, segment, fraction along the segment, distance).
    pub fn nearest(&self, lines: &[Line], p: Pt, r: f64, mut keep: impl FnMut(u32, u32) -> bool) -> Option<(u32, u32, f64, f64)> {
        let mut best: Option<(u32, u32, f64, f64)> = None;
        self.near(p, r, |l, s| {
            let pts = &lines[l as usize].pts;
            let (t, d2) = on_segment(p, pts[s as usize], pts[s as usize + 1]);
            if d2 <= r * r && best.is_none_or(|b| d2 < b.3) && keep(l, s) {
                best = Some((l, s, t, d2));
            }
        });
        best.map(|(l, s, t, d2)| (l, s, t, d2.sqrt()))
    }

    /// Runs of entries sharing a cell.
    pub fn cells(&self) -> impl ParallelIterator<Item = &[(u64, u32, u32)]> {
        self.entries.par_chunk_by(|a, b| a.0 == b.0)
    }
}

/// Metres from a line's start to a place on one of its segments.
pub fn along(pts: &[Pt], seg: u32, t: f64) -> f64 {
    let before: f64 = pts[..=seg as usize].windows(2).map(|w| w[0].dist(w[1])).sum();
    before + pts[seg as usize].dist(pts[seg as usize + 1]) * t
}

/// The part of a line between two distances along it, `from` before `to`.
pub fn cut(pts: &[Pt], from: f64, to: f64) -> Vec<Pt> {
    let mut out = Vec::new();
    let mut run = 0.0;
    for w in pts.windows(2) {
        let len = w[0].dist(w[1]);
        let (s, e) = (run, run + len);
        run = e;
        if e < from || s > to || len == 0.0 {
            continue;
        }
        if out.is_empty() {
            out.push(w[0].lerp(w[1], ((from - s) / len).clamp(0.0, 1.0)));
        }
        let p = w[0].lerp(w[1], ((to.min(e) - s) / len).clamp(0.0, 1.0));
        if out.last().is_none_or(|l: &Pt| l.dist(p) > 0.0) {
            out.push(p);
        }
    }
    out
}
