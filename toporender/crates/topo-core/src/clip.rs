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

    /// Split `line` into the runs inside and outside the mask.
    pub fn split(&self, line: &[Pt]) -> (Vec<Vec<Pt>>, Vec<Vec<Pt>>) {
        let (mut inside, mut outside) = (Vec::new(), Vec::new());
        if line.len() < 2 || !self.bbox.intersects(&BBox::of(line.iter().copied())) {
            outside.push(line.to_vec());
            return (inside, outside);
        }
        let mut run: Vec<Pt> = Vec::new();
        let mut run_inside = false;
        let mut ts = Vec::new();
        for w in line.windows(2) {
            let (a, b) = (w[0], w[1]);
            ts.clear();
            if self.bbox.intersects(&BBox::of([a, b])) {
                self.crossings(a, b, &mut ts);
                ts.sort_by(|x, y| x.total_cmp(y));
            }
            let mut prev = 0.0;
            for &t in ts.iter().chain(std::iter::once(&1.0)) {
                if t - prev < 1e-9 {
                    continue;
                }
                let (p, q) = (a.lerp(b, prev), a.lerp(b, t));
                let is_in = self.contains(p.lerp(q, 0.5));
                if run.is_empty() {
                    run.push(p);
                    run_inside = is_in;
                } else if is_in != run_inside {
                    let done = std::mem::replace(&mut run, vec![p]);
                    if run_inside { &mut inside } else { &mut outside }.push(done);
                    run_inside = is_in;
                }
                run.push(q);
                prev = t;
            }
        }
        if run.len() >= 2 {
            if run_inside { &mut inside } else { &mut outside }.push(run);
        }
        (inside, outside)
    }
}

/// Parts of `lines` outside every mask in `cut` and, when `within` is given,
/// inside at least one of its masks (so `Some(&[])` keeps nothing).
pub fn apply(lines: Vec<Vec<Pt>>, cut: &[Mask], within: Option<&[Mask]>) -> Vec<Vec<Pt>> {
    let mut cur = lines;
    if let Some(within) = within {
        cur = cur.iter().flat_map(|l| within.iter().flat_map(|m| m.split(l).0).collect::<Vec<_>>()).collect();
    }
    for m in cut {
        cur = cur.iter().flat_map(|l| m.split(l).1).collect();
    }
    cur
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

/// Runs of consecutive segments that touch `reach`, each with the distance
/// (metres) from the start of the line to the start of the run.
pub fn line_runs(line: &[Pt], closed: bool, reach: &BBox) -> Vec<(Vec<Pt>, f64)> {
    let n = line.len();
    if n < 2 {
        return Vec::new();
    }
    if BBox::of(line.iter().copied()).grow(0.0).intersects(reach) && n <= 16 {
        return vec![(line.to_vec(), 0.0)];
    }
    let mut out: Vec<(Vec<Pt>, f64)> = Vec::new();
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
                out.push((std::mem::take(&mut run), run_start));
            }
            run.clear();
        }
        dist += a.dist(b);
    }
    if all {
        // Untouched closed rings go back whole so the caller can close the path.
        return vec![(line.to_vec(), 0.0)];
    }
    if run.len() >= 2 {
        out.push((run, run_start));
    }
    // A ring whose start vertex is in view comes out as a run ending there and
    // a run starting there; join them so the corner gets a join, not two caps.
    if closed && out.len() >= 2 && out[0].1 == 0.0 && out.last().is_some_and(|l| l.0.last() == Some(&line[0])) {
        let (mut tail, start) = out.pop().expect("checked");
        let (head, _) = out.remove(0);
        tail.extend_from_slice(&head[1..]);
        out.push((tail, start));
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
        let (inside, outside) = sq.split(&line);
        assert_eq!(inside, vec![vec![Pt::new(4.0, 0.0), Pt::new(5.0, 0.0), Pt::new(6.0, 0.0)]]);
        assert_eq!(outside.len(), 2);
        assert_eq!(outside[0], vec![Pt::new(0.0, 0.0), Pt::new(4.0, 0.0)]);
        assert_eq!(outside[1], vec![Pt::new(6.0, 0.0), Pt::new(10.0, 0.0)]);
        assert_eq!(apply(vec![line.clone()], std::slice::from_ref(&sq), None).len(), 2);
        // A 20-gon ring whose first vertex is in view, with the far side out of
        // reach, comes back as one run through that vertex.
        let ring: Vec<Pt> = (0..20).map(|i| (i as f64 / 20.0 * std::f64::consts::TAU).sin_cos()).map(|(s, c)| Pt::new(100.0 * c, 100.0 * s)).collect();
        let runs = line_runs(&ring, true, &BBox::new(50.0, -60.0, 120.0, 60.0));
        assert_eq!(runs.len(), 1, "{runs:?}");
        assert!(runs[0].0.contains(&ring[0]) && runs[0].0.first() != Some(&ring[0]));
        assert!(apply(vec![line], &[], Some(&[])).is_empty(), "an empty `within` keeps nothing");
    }
}
