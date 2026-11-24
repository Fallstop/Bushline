//! Finding the junctions: where lines end on each other, and where they cross
//! on the ground.

use crate::segs::{SegIndex, along, cell, on_segment};
use crate::{Line, Options};
use rayon::prelude::*;
use topo_core::geom::Pt;

/// A place on a line where a junction sits.
#[derive(Clone, Copy)]
pub struct Cut {
    pub line: u32,
    pub along: f64,
    pub site: u32,
}

pub struct Sites {
    pub at: Vec<Pt>,
    pub cuts: Vec<Cut>,
    /// Crossings left apart because a bridge or tunnel is there.
    pub separated: usize,
    pub crossings: usize,
}

/// Site `2 * line` is the line's first point, `2 * line + 1` its last; crossings follow.
pub fn sites(lines: &[Line], index: &SegIndex, barriers: &[Vec<Pt>], opts: &Options) -> Sites {
    let mut at: Vec<Pt> = lines.iter().flat_map(|l| [l.pts[0], l.pts[l.pts.len() - 1]]).collect();
    // An end joins every other line it touches, at the nearest place on each.
    let mut cuts: Vec<Cut> = lines
        .par_iter()
        .enumerate()
        .flat_map_iter(|(li, l)| {
            let mut found: Vec<Cut> = Vec::new();
            for (e, p) in [(0u32, l.pts[0]), (1, l.pts[l.pts.len() - 1])] {
                let mut best: Vec<(u32, u32, f64, f64)> = Vec::new();
                index.near(p, l.tol.max(opts.tol), |m, s| {
                    if m as usize == li {
                        return;
                    }
                    let other = &lines[m as usize];
                    let (t, d2) = on_segment(p, other.pts[s as usize], other.pts[s as usize + 1]);
                    let r = l.tol.max(other.tol);
                    if d2 > r * r {
                        return;
                    }
                    match best.iter_mut().find(|b| b.0 == m) {
                        Some(b) if d2 < b.3 => *b = (m, s, t, d2),
                        Some(_) => {}
                        None => best.push((m, s, t, d2)),
                    }
                });
                found.extend(best.into_iter().map(|(m, s, t, _)| Cut { line: m, along: along(&lines[m as usize].pts, s, t), site: 2 * li as u32 + e }));
            }
            found
        })
        .collect();

    let barrier_lines: Vec<Line> = barriers.iter().map(|b| Line { pts: b.clone(), ..Line::default() }).collect();
    let barrier_index = SegIndex::new(&barrier_lines);
    let mut found: Vec<(u32, u32, u32, u32, Pt)> = index
        .cells()
        .flat_map_iter(|run| {
            let mut out = Vec::new();
            for (i, &(key, la, sa)) in run.iter().enumerate() {
                for &(_, lb, sb) in &run[i + 1..] {
                    if la == lb {
                        continue;
                    }
                    let (a, b) = (&lines[la as usize].pts, &lines[lb as usize].pts);
                    if let Some(p) = meet(a[sa as usize], a[sa as usize + 1], b[sb as usize], b[sb as usize + 1]) {
                        // A line's own end is already a site. A segment pair can share
                        // several cells; count it in the one holding the crossing.
                        let ends = |l: &[Pt]| p.dist(l[0]) <= opts.tol || p.dist(l[l.len() - 1]) <= opts.tol;
                        if cell(p.x, p.y) == key && !ends(a) && !ends(b) {
                            out.push((la, sa, lb, sb, p));
                        }
                    }
                }
            }
            out
        })
        .collect();
    // Two lines sharing a vertex meet in up to four segment pairs; that is one crossing.
    let place = |f: &(u32, u32, u32, u32, Pt)| (f.0.min(f.2), f.0.max(f.2), (f.4.x * 10.0).round() as i64, (f.4.y * 10.0).round() as i64);
    found.sort_by_key(place);
    found.dedup_by_key(|f| place(f));
    let (mut separated, mut crossings) = (0, 0);
    for (la, sa, lb, sb, p) in found {
        if barrier_index.nearest(&barrier_lines, p, opts.clearance, |_, _| true).is_some() {
            separated += 1;
            continue;
        }
        crossings += 1;
        let site = at.len() as u32;
        at.push(p);
        for (l, s) in [(la, sa), (lb, sb)] {
            let pts = &lines[l as usize].pts;
            cuts.push(Cut { line: l, along: along(pts, s, on_segment(p, pts[s as usize], pts[s as usize + 1]).0), site });
        }
    }
    Sites { at, cuts, separated, crossings }
}

/// Where two segments meet, ends included; `None` if they are apart or parallel.
fn meet(a0: Pt, a1: Pt, b0: Pt, b1: Pt) -> Option<Pt> {
    let (r, s) = ((a1.x - a0.x, a1.y - a0.y), (b1.x - b0.x, b1.y - b0.y));
    let det = r.0 * s.1 - r.1 * s.0;
    if det.abs() < 1e-9 {
        return None;
    }
    let d = (b0.x - a0.x, b0.y - a0.y);
    let (t, u) = ((d.0 * s.1 - d.1 * s.0) / det, (d.0 * r.1 - d.1 * r.0) / det);
    ((0.0..=1.0).contains(&t) && (0.0..=1.0).contains(&u)).then(|| Pt::new(a0.x + r.0 * t, a0.y + r.1 * t))
}

/// Disjoint sets over sites.
pub struct Sets(Vec<u32>);

impl Sets {
    pub fn new(n: usize) -> Sets {
        Sets((0..n as u32).collect())
    }
    pub fn find(&mut self, mut i: u32) -> u32 {
        while self.0[i as usize] != i {
            self.0[i as usize] = self.0[self.0[i as usize] as usize];
            i = self.0[i as usize];
        }
        i
    }
    /// The lower-numbered site leads, so a line's end gives the junction its position.
    pub fn union(&mut self, a: u32, b: u32) {
        let (a, b) = (self.find(a), self.find(b));
        self.0[a.max(b) as usize] = a.min(b);
    }
}
