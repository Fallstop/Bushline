//! Keep strokes as references into the scene until the grid is known.
//! Only the counts and clipped bounds are needed to plan the draws. A
//! dense overview can have over half a million segments.

use crate::buffers::LineInst;
use crate::quant::{Grid, cut_segment};
use topo_core::geom::{BBox, Pt};
use topo_core::scene::StrokeStyle;
use topo_core::style::Cap;

pub(crate) struct Strokes<'a> {
    batches: Vec<Batch<'a>>,
    pub bounds: BBox,
    pub count: usize,
}

struct Batch<'a> {
    lines: &'a [Vec<Pt>],
    closed: bool,
    stroke: &'a StrokeStyle,
    style: u32,
    clip: Option<BBox>,
}

impl<'a> Strokes<'a> {
    pub fn new() -> Self {
        Self { batches: Vec::new(), bounds: BBox::EMPTY, count: 0 }
    }

    pub fn add(&mut self, lines: &'a [Vec<Pt>], closed: bool, stroke: &'a StrokeStyle, style: u32, reach: Option<BBox>) {
        let mut bounds = BBox::EMPTY;
        let mut count = 0;
        for line in lines {
            let n = line.len().saturating_sub(usize::from(!closed));
            if n > 0 {
                count += n;
                for &p in line {
                    bounds.add(p);
                }
            }
        }
        // Packs already cut most lines well within reach. Only remeasure
        // a batch if a segment can run off the grid (e.g. a national grid line).
        let clip = reach.filter(|r| bounds.min_x < r.min_x || bounds.min_y < r.min_y || bounds.max_x > r.max_x || bounds.max_y > r.max_y);
        let batch = Batch { lines, closed, stroke, style, clip };
        if clip.is_some() {
            bounds = BBox::EMPTY;
            count = 0;
            batch.segments(0.0, |a, b, _, _| {
                bounds.add(a);
                bounds.add(b);
                count += 1;
            });
        }
        if count > 0 {
            self.bounds = self.bounds.union(bounds);
            self.count += count;
            self.batches.push(batch);
        }
    }

    pub fn finish(self, grid: Grid, origin: Pt, mpm: f64) -> Vec<LineInst> {
        let q = |p: Pt| grid.point([(p.x - origin.x) as f32, (p.y - origin.y) as f32]);
        let mut out = Vec::with_capacity(self.count);
        for batch in self.batches {
            let width = batch.stroke.width as f32;
            let style = batch.style;
            if batch.clip.is_some() || style >> 18 != 0 {
                batch.segments(mpm, |a, b, dist0, caps| out.push(LineInst { p0: q(a), p1: q(b), dist0, width, style: style | caps << 16 }));
                continue;
            }
            // Solid linework (especially contours): no dash phase, no
            // clipping, quantise a shared end only once.
            for line in batch.lines {
                let Some((&p, rest)) = line.split_first() else { continue };
                let first = q(p);
                let mut p0 = first;
                let start = out.len();
                for &p in rest {
                    let p1 = q(p);
                    out.push(LineInst { p0, p1, dist0: 0.0, width, style });
                    p0 = p1;
                }
                if batch.closed {
                    out.push(LineInst { p0, p1: first, dist0: 0.0, width, style });
                } else if batch.stroke.cap == Cap::Butt && !rest.is_empty() {
                    out[start].style |= 1 << 16;
                    out.last_mut().unwrap().style |= 1 << 17;
                }
            }
        }
        debug_assert_eq!(out.len(), self.count);
        out
    }
}

impl Batch<'_> {
    /// Visit the visible parts in order, measuring dash phase along the
    /// original line, including invisible segments. Zero mpm measures bounds only.
    fn segments(&self, mpm: f64, mut emit: impl FnMut(Pt, Pt, f32, u32)) {
        let butt = self.stroke.cap == Cap::Butt && !self.closed;
        let dashed = mpm != 0.0 && self.style >> 18 != 0;
        for line in self.lines {
            let n = line.len();
            let segs = if self.closed { n } else { n.saturating_sub(1) };
            let mut dist = if dashed { self.stroke.dash_offset } else { 0.0 };
            for i in 0..segs {
                let (a, b) = (line[i], line[if i + 1 == n { 0 } else { i + 1 }]);
                let len = if dashed { a.dist(b) / mpm } else { 0.0 };
                if let Some((t0, t1)) = self.clip.map_or(Some((0.0, 1.0)), |r| cut_segment(a, b, &r)) {
                    let at = |t| {
                        if t == 0.0 {
                            a
                        } else if t == 1.0 {
                            b
                        } else {
                            a.lerp(b, t)
                        }
                    };
                    let caps = (butt && i == 0 && t0 == 0.0) as u32 | ((butt && i + 1 == segs && t1 == 1.0) as u32) << 1;
                    emit(at(t0), at(t1), (dist + t0 * len) as f32, caps);
                }
                dist += len;
            }
        }
    }
}
