//! Splitting lines by mask polygons: contour gaps under their numbers, ice
//! contours inside ice, and so on.

use crate::geom::{BBox, Pt};

/// One polygon (rings, even-odd). Its edges are bucketed into horizontal
/// rows so tests against big polygons (ice fields, sea) touch few edges.
pub struct Mask {
    pub bbox: BBox,
    edges: Vec<(Pt, Pt)>,
    rows: Vec<Vec<u32>>,
}

impl Mask {
    pub fn new(rings: Vec<Vec<Pt>>) -> Mask {
        let bbox = BBox::of(rings.iter().flatten().copied());
        let edges: Vec<(Pt, Pt)> = rings.iter().flat_map(|r| (0..r.len()).map(move |i| (r[i], r[(i + 1) % r.len()]))).collect();
        let mut m = Mask { bbox, rows: vec![Vec::new(); (edges.len() / 8).clamp(1, 2048)], edges };
        for (i, (a, b)) in m.edges.iter().enumerate() {
            for row in m.row(a.y.min(b.y))..=m.row(a.y.max(b.y)) {
                m.rows[row].push(i as u32);
            }
        }
        m
    }

    fn row(&self, y: f64) -> usize {
        let t = (y - self.bbox.min_y) / self.bbox.height().max(1e-9);
        ((t * self.rows.len() as f64) as isize).clamp(0, self.rows.len() as isize - 1) as usize
    }

    pub fn contains(&self, p: Pt) -> bool {
        if p.y < self.bbox.min_y || p.y > self.bbox.max_y {
            return false;
        }
        let mut inside = false;
        for &i in &self.rows[self.row(p.y)] {
            let (a, b) = self.edges[i as usize];
            if (a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x {
                inside = !inside;
            }
        }
        inside
    }

    /// Parameters in (0, 1) where segment a->b crosses the mask boundary.
    fn crossings(&self, a: Pt, b: Pt, out: &mut Vec<f64>) {
        let (dx, dy) = (b.x - a.x, b.y - a.y);
        let first = self.row(a.y.min(b.y));
        for row in first..=self.row(a.y.max(b.y)) {
            for &i in &self.rows[row] {
                let (c, d) = self.edges[i as usize];
                // An edge spanning several rows is handled in the first one it shares with the segment.
                if row != first.max(self.row(c.y.min(d.y))) {
                    continue;
                }
                let (ex, ey) = (d.x - c.x, d.y - c.y);
                let den = dx * ey - dy * ex;
                if den.abs() < 1e-12 {
                    continue;
                }
                let t = ((c.x - a.x) * ey - (c.y - a.y) * ex) / den;
                let u = ((c.x - a.x) * dy - (c.y - a.y) * dx) / den;
                if t > 0.0 && t < 1.0 && (0.0..=1.0).contains(&u) {
                    out.push(t);
                }
            }
        }
    }

    /// Split `line` into the runs inside and outside the mask. `base` is the
    /// distance along the original line at which `line` starts; each piece
    /// records where it starts on that original line.
    pub fn split(&self, line: &[Pt], base: f64) -> (Vec<Piece>, Vec<Piece>) {
        self.split_measured(line, &lengths(line), base)
    }

    /// `split` with the line's segment lengths already measured.
    fn split_measured(&self, line: &[Pt], lens: &[f64], base: f64) -> (Vec<Piece>, Vec<Piece>) {
        let (mut inside, mut outside) = (Vec::new(), Vec::new());
        if line.len() < 2 || !self.bbox.intersects(&BBox::of(line.iter().copied())) {
            outside.push(Piece { points: line.to_vec(), start: base });
            return (inside, outside);
        }
        let mut run: Vec<Pt> = Vec::new();
        let (mut run_inside, mut run_start, mut dist) = (false, base, base);
        let mut ts = Vec::new();
        for (w, &len) in line.windows(2).zip(lens) {
            let (a, b) = (w[0], w[1]);
            ts.clear();
            // A segment clear of the mask's box is outside it: skip the
            // point-in-polygon test, which dominates on long lines.
            let near = self.bbox.intersects(&BBox::of([a, b]));
            if near {
                self.crossings(a, b, &mut ts);
                ts.sort_by(|x, y| x.total_cmp(y));
            }
            let mut prev = 0.0;
            for &t in ts.iter().chain(std::iter::once(&1.0)) {
                if t - prev < 1e-9 {
                    continue;
                }
                let (p, q) = (a.lerp(b, prev), a.lerp(b, t));
                let is_in = near && self.contains(p.lerp(q, 0.5));
                if run.is_empty() {
                    run.push(p);
                    (run_inside, run_start) = (is_in, dist + prev * len);
                } else if is_in != run_inside {
                    let done = Piece { points: std::mem::replace(&mut run, vec![p]), start: run_start };
                    if run_inside { &mut inside } else { &mut outside }.push(done);
                    (run_inside, run_start) = (is_in, dist + prev * len);
                }
                run.push(q);
                prev = t;
            }
            dist += len;
        }
        if run.len() >= 2 {
            if run_inside { &mut inside } else { &mut outside }.push(Piece { points: run, start: run_start });
        }
        (inside, outside)
    }
}

/// A stretch of a masked line.
#[derive(Clone, Debug, PartialEq)]
pub struct Piece {
    pub points: Vec<Pt>,
    /// Distance (metres) along the original line at which the piece starts,
    /// so a dash pattern carries on across the gaps a mask cuts.
    pub start: f64,
}

/// Parts of `lines` inside `bounds` (when given), outside every mask in `cut`
/// and, when `within` is given, inside at least one of its masks (so
/// `Some(&[])` keeps nothing). Pieces cut at `bounds` keep their `start`, but
/// anything placed relative to a piece's own ends moves, so only plain
/// strokes may be bounded.
pub fn apply(lines: Vec<Vec<Pt>>, bounds: Option<BBox>, cut: &[Mask], within: Option<&[Mask]>) -> Vec<Piece> {
    // Each piece keeps its box and segment lengths: most masks miss most
    // pieces, and a piece a mask misses passes through unchanged.
    let measured = |p: Piece| (BBox::of(p.points.iter().copied()), lengths(&p.points), p);
    // A contour can run for hundreds of kilometres; cut it to the area being
    // built first, so the masks' work is proportional to that area.
    let b = bounds.unwrap_or(BBox::new(f64::NEG_INFINITY, f64::NEG_INFINITY, f64::INFINITY, f64::INFINITY));
    let frame = Mask::new(vec![vec![Pt::new(b.min_x, b.min_y), Pt::new(b.max_x, b.min_y), Pt::new(b.max_x, b.max_y), Pt::new(b.min_x, b.max_y)]]);
    let mut cur: Vec<(BBox, Vec<f64>, Piece)> = lines
        .into_iter()
        .flat_map(|points| {
            let lens = lengths(&points);
            let inside = BBox::of(points.iter().copied());
            if inside.min_x >= b.min_x && inside.max_x <= b.max_x && inside.min_y >= b.min_y && inside.max_y <= b.max_y {
                vec![(inside, lens, Piece { points, start: 0.0 })]
            } else {
                frame.split_measured(&points, &lens, 0.0).0.into_iter().map(measured).collect()
            }
        })
        .collect();
    if let Some(within) = within {
        cur = cur
            .iter()
            .flat_map(|(b, lens, l)| {
                within.iter().filter(|m| m.bbox.intersects(b)).flat_map(|m| m.split_measured(&l.points, lens, l.start).0).collect::<Vec<_>>()
            })
            .map(measured)
            .collect();
    }
    for m in cut {
        let mut next = Vec::with_capacity(cur.len());
        for (b, lens, l) in cur {
            if l.points.len() < 2 || !m.bbox.intersects(&b) {
                next.push((b, lens, l));
            } else {
                next.extend(m.split_measured(&l.points, &lens, l.start).1.into_iter().map(measured));
            }
        }
        cur = next;
    }
    cur.into_iter().map(|(_, _, p)| p).collect()
}

fn lengths(line: &[Pt]) -> Vec<f64> {
    line.windows(2).map(|w| w[0].dist(w[1])).collect()
}

/// Sutherland-Hodgman clip of a ring to a box. The result may run along the box
/// edges, which is harmless for filling.
pub fn ring_to_box(ring: &[Pt], b: &BBox) -> Vec<Pt> {
    if ring.iter().all(|p| p.x >= b.min_x && p.x <= b.max_x && p.y >= b.min_y && p.y <= b.max_y) {
        return ring.to_vec();
    }
    let mut cur = ring.to_vec();
    // (axis is x, limit, keep the side below the limit)
    for (is_x, limit, below) in [(true, b.min_x, false), (true, b.max_x, true), (false, b.min_y, false), (false, b.max_y, true)] {
        if cur.is_empty() {
            break;
        }
        let coord = |p: Pt| if is_x { p.x } else { p.y };
        let inside = |p: Pt| if below { coord(p) <= limit } else { coord(p) >= limit };
        let mut out = Vec::with_capacity(cur.len() + 4);
        for i in 0..cur.len() {
            let (a, c) = (cur[i], cur[(i + 1) % cur.len()]);
            if inside(a) != inside(c) {
                let t = (limit - coord(a)) / (coord(c) - coord(a));
                let cross = a.lerp(c, t);
                if inside(a) {
                    out.push(a);
                }
                out.push(cross);
            } else if inside(a) {
                out.push(a);
            }
        }
        cur = out;
    }
    cur
}

/// A stretch of a line kept for drawing.
#[derive(Clone, Debug, PartialEq)]
pub struct Run {
    pub points: Vec<Pt>,
    /// Distance (metres) from the start of the line to the start of the run,
    /// which keeps dashes in phase.
    pub start: f64,
    /// The run is the whole of a closed ring and should be drawn closed.
    pub whole_ring: bool,
}

/// Runs of consecutive segments that touch `reach`. `join_ring` lets a run
/// continue through a ring's start vertex, so the corner there gets a join
/// rather than two caps; leave it off for dashed strokes, whose pattern
/// restarts at that vertex.
pub fn line_runs(line: &[Pt], closed: bool, join_ring: bool, reach: &BBox) -> Vec<Run> {
    let n = line.len();
    if n < 2 {
        return Vec::new();
    }
    let whole = || vec![Run { points: line.to_vec(), start: 0.0, whole_ring: closed }];
    if BBox::of(line.iter().copied()).intersects(reach) && n <= 16 {
        return whole();
    }
    let mut out: Vec<Run> = Vec::new();
    let mut run: Vec<Pt> = Vec::new();
    let (mut dist, mut run_start, mut all) = (0.0, 0.0, true);
    let segs = if closed { n } else { n - 1 };
    for i in 0..segs {
        let (a, b) = (line[i], line[(i + 1) % n]);
        if BBox::of([a, b]).intersects(reach) {
            if run.is_empty() {
                run.push(a);
                run_start = dist;
            }
            run.push(b);
        } else {
            all = false;
            if run.len() >= 2 {
                out.push(Run { points: std::mem::take(&mut run), start: run_start, whole_ring: false });
            }
            run.clear();
        }
        dist += a.dist(b);
    }
    if all {
        return whole();
    }
    if run.len() >= 2 {
        out.push(Run { points: run, start: run_start, whole_ring: false });
    }
    // A ring whose start vertex is in view comes out as a run ending there and
    // a run starting there.
    if closed && join_ring && out.len() >= 2 && out[0].start == 0.0 && out.last().is_some_and(|l| l.points.last() == Some(&line[0])) {
        let mut tail = out.pop().expect("checked");
        let head = out.remove(0);
        tail.points.extend_from_slice(&head.points[1..]);
        out.push(tail);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cuts_a_gap() {
        let sq = Mask::new(vec![vec![Pt::new(4.0, -1.0), Pt::new(6.0, -1.0), Pt::new(6.0, 1.0), Pt::new(4.0, 1.0)]]);
        let line = vec![Pt::new(0.0, 0.0), Pt::new(5.0, 0.0), Pt::new(10.0, 0.0)];
        let (inside, outside) = sq.split(&line, 0.0);
        assert_eq!(inside, vec![Piece { points: vec![Pt::new(4.0, 0.0), Pt::new(5.0, 0.0), Pt::new(6.0, 0.0)], start: 4.0 }]);
        assert_eq!(outside.len(), 2);
        assert_eq!(outside[0], Piece { points: vec![Pt::new(0.0, 0.0), Pt::new(4.0, 0.0)], start: 0.0 });
        // The far side of the gap remembers how far along the line it starts.
        assert_eq!(outside[1], Piece { points: vec![Pt::new(6.0, 0.0), Pt::new(10.0, 0.0)], start: 6.0 });
        assert_eq!(apply(vec![line.clone()], None, std::slice::from_ref(&sq), None).len(), 2);
        // Bounds cut the line first; the gap's far side still knows where it is.
        let pieces = apply(vec![line.clone()], Some(BBox::new(2.0, -5.0, 8.0, 5.0)), std::slice::from_ref(&sq), None);
        assert_eq!(
            pieces,
            vec![
                Piece { points: vec![Pt::new(2.0, 0.0), Pt::new(4.0, 0.0)], start: 2.0 },
                Piece { points: vec![Pt::new(6.0, 0.0), Pt::new(8.0, 0.0)], start: 6.0 }
            ]
        );
        // A 20-gon ring whose first vertex is in view, with the far side out of
        // reach, comes back as one run through that vertex.
        let ring: Vec<Pt> = (0..20).map(|i| (i as f64 / 20.0 * std::f64::consts::TAU).sin_cos()).map(|(s, c)| Pt::new(100.0 * c, 100.0 * s)).collect();
        let reach = BBox::new(50.0, -60.0, 120.0, 60.0);
        let runs = line_runs(&ring, true, true, &reach);
        assert_eq!(runs.len(), 1, "{runs:?}");
        assert!(runs[0].points.contains(&ring[0]) && runs[0].points.first() != Some(&ring[0]) && !runs[0].whole_ring);
        // Dashed strokes keep the two runs: the dash pattern restarts at the ring's start.
        let runs = line_runs(&ring, true, false, &reach);
        assert_eq!(runs.len(), 2);
        assert_eq!((runs[0].start, runs[0].points[0]), (0.0, ring[0]));
        // A ring with a single segment out of reach is not mistaken for the whole ring.
        let mut far = ring.clone();
        far[10] = Pt::new(-5000.0, 0.0);
        far[11] = Pt::new(-5000.0, -10.0);
        let runs = line_runs(&far, true, true, &BBox::new(-200.0, -200.0, 200.0, 200.0));
        assert!(runs.iter().all(|r| !r.whole_ring), "{runs:?}");
        assert!(apply(vec![line], None, &[], Some(&[])).is_empty(), "an empty `within` keeps nothing");
    }
}
