//! Plain geometry types. Coordinates are NZTM2000 metres unless stated.

#[derive(Clone, Copy, Debug, PartialEq, Default)]
pub struct Pt {
    pub x: f64,
    pub y: f64,
}

impl Pt {
    pub const fn new(x: f64, y: f64) -> Self {
        Self { x, y }
    }
    pub fn dist(self, o: Pt) -> f64 {
        (self.x - o.x).hypot(self.y - o.y)
    }
    pub fn lerp(self, o: Pt, t: f64) -> Pt {
        Pt::new(self.x + (o.x - self.x) * t, self.y + (o.y - self.y) * t)
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct BBox {
    pub min_x: f64,
    pub min_y: f64,
    pub max_x: f64,
    pub max_y: f64,
}

impl BBox {
    pub const EMPTY: BBox = BBox { min_x: f64::INFINITY, min_y: f64::INFINITY, max_x: f64::NEG_INFINITY, max_y: f64::NEG_INFINITY };
    pub fn new(min_x: f64, min_y: f64, max_x: f64, max_y: f64) -> Self {
        Self { min_x, min_y, max_x, max_y }
    }
    pub fn add(&mut self, p: Pt) {
        self.min_x = self.min_x.min(p.x);
        self.min_y = self.min_y.min(p.y);
        self.max_x = self.max_x.max(p.x);
        self.max_y = self.max_y.max(p.y);
    }
    pub fn of(pts: impl IntoIterator<Item = Pt>) -> Self {
        let mut b = Self::EMPTY;
        pts.into_iter().for_each(|p| b.add(p));
        b
    }
    pub fn union(self, o: BBox) -> BBox {
        BBox::new(self.min_x.min(o.min_x), self.min_y.min(o.min_y), self.max_x.max(o.max_x), self.max_y.max(o.max_y))
    }
    pub fn grow(self, d: f64) -> BBox {
        BBox::new(self.min_x - d, self.min_y - d, self.max_x + d, self.max_y + d)
    }
    pub fn intersects(&self, o: &BBox) -> bool {
        self.min_x <= o.max_x && self.max_x >= o.min_x && self.min_y <= o.max_y && self.max_y >= o.min_y
    }
    /// Shares some area, not just an edge.
    pub fn overlaps(&self, o: &BBox) -> bool {
        self.min_x < o.max_x && self.max_x > o.min_x && self.min_y < o.max_y && self.max_y > o.min_y
    }
    pub fn width(&self) -> f64 {
        self.max_x - self.min_x
    }
    pub fn height(&self) -> f64 {
        self.max_y - self.min_y
    }
}

/// Multi-geometries are flattened: every variant holds all of its parts.
#[derive(Clone, Debug, PartialEq)]
pub enum Geometry {
    Points(Vec<Pt>),
    Lines(Vec<Vec<Pt>>),
    /// Polygons, each a list of rings (outer first, then holes).
    Polygons(Vec<Vec<Vec<Pt>>>),
}

impl Geometry {
    pub fn bbox(&self) -> BBox {
        match self {
            Geometry::Points(p) => BBox::of(p.iter().copied()),
            Geometry::Lines(l) => BBox::of(l.iter().flatten().copied()),
            Geometry::Polygons(p) => BBox::of(p.iter().flatten().flatten().copied()),
        }
    }
    pub fn map_points(&mut self, mut f: impl FnMut(Pt) -> Pt) {
        match self {
            Geometry::Points(p) => p.iter_mut().for_each(|q| *q = f(*q)),
            Geometry::Lines(l) => l.iter_mut().flatten().for_each(|q| *q = f(*q)),
            Geometry::Polygons(p) => p.iter_mut().flatten().flatten().for_each(|q| *q = f(*q)),
        }
    }
}

pub fn line_length(line: &[Pt]) -> f64 {
    line.windows(2).map(|w| w[0].dist(w[1])).sum()
}

/// Point and unit tangent at distance `d` along `line`.
pub fn point_at(line: &[Pt], d: f64) -> Option<(Pt, Pt)> {
    let mut acc = 0.0;
    for w in line.windows(2) {
        let len = w[0].dist(w[1]);
        if len > 0.0 && d <= acc + len {
            let t = ((d - acc) / len).clamp(0.0, 1.0);
            let tan = Pt::new((w[1].x - w[0].x) / len, (w[1].y - w[0].y) / len);
            return Some((w[0].lerp(w[1], t), tan));
        }
        acc += len;
    }
    None
}

/// Parallel offset of a polyline by `d` (positive = left of travel direction,
/// with y pointing north). Mitre joins; past a mitre of 4 offsets (turns
/// sharper than about 151 degrees) the corner is held at that distance.
/// Repeated vertices are dropped. A ring (first point equal to last) is
/// offset as a ring, so its closing corner is mitred like the others.
pub fn offset_line(line: &[Pt], d: f64) -> Vec<Pt> {
    let mut pts: Vec<Pt> = Vec::with_capacity(line.len());
    for p in line {
        if pts.last().is_none_or(|q| q.dist(*p) > 1e-9) {
            pts.push(*p);
        }
    }
    let n = pts.len();
    if n < 2 || d == 0.0 {
        return line.to_vec();
    }
    let ring = n > 3 && line[0].dist(line[line.len() - 1]) <= 1e-9;
    let normal = |a: Pt, b: Pt| {
        let len = a.dist(b);
        Pt::new(-(b.y - a.y) / len, (b.x - a.x) / len)
    };
    // Segment normals; for a ring the last point repeats the first, so skip it.
    let m = if ring { n - 1 } else { n };
    let mut out = Vec::with_capacity(n);
    for i in 0..m {
        let prev = if i > 0 {
            Some(normal(pts[i - 1], pts[i]))
        } else if ring {
            Some(normal(pts[m - 1], pts[0]))
        } else {
            None
        };
        let next = if i + 1 < n { Some(normal(pts[i], pts[i + 1])) } else { None };
        let (nx, ny) = match (prev, next) {
            (Some(a), Some(b)) => {
                let (mx, my) = (a.x + b.x, a.y + b.y);
                let m2 = mx * mx + my * my;
                // The mitre vector is m * 2 / |m|^2, of length 2 / |m|.
                if m2 < 0.25 {
                    // A hairpin: keep the direction, hold the length at 4.
                    let len = m2.sqrt();
                    if len < 1e-9 { (a.x, a.y) } else { (mx / len * 4.0, my / len * 4.0) }
                } else {
                    (mx * 2.0 / m2, my * 2.0 / m2)
                }
            }
            (Some(a), None) | (None, Some(a)) => (a.x, a.y),
            (None, None) => (0.0, 0.0),
        };
        out.push(Pt::new(pts[i].x + nx * d, pts[i].y + ny * d));
    }
    if ring {
        out.push(out[0]);
    }
    out
}

/// Centroid of a ring (the area-weighted mean), or its first point when it
/// has no area.
pub fn centroid(ring: &[Pt]) -> Pt {
    let (mut a, mut cx, mut cy) = (0.0, 0.0, 0.0);
    for w in ring.windows(2) {
        let cross = w[0].x * w[1].y - w[1].x * w[0].y;
        a += cross;
        cx += (w[0].x + w[1].x) * cross;
        cy += (w[0].y + w[1].y) * cross;
    }
    if a.abs() < 1e-9 {
        return ring.first().copied().unwrap_or_default();
    }
    Pt::new(cx / (3.0 * a), cy / (3.0 * a))
}

/// Twice the signed area of a ring: positive anticlockwise (y north).
pub fn ring_area2(ring: &[Pt]) -> f64 {
    ring.windows(2).map(|w| w[0].x * w[1].y - w[1].x * w[0].y).sum()
}

/// The rings of some polygons, each turned to run with the polygon's inside
/// on its right (outer rings clockwise, holes anticlockwise, y north).
pub fn inward_rings(polys: &[Vec<Vec<Pt>>]) -> Vec<Vec<Pt>> {
    polys
        .iter()
        .flat_map(|rings| {
            rings.iter().enumerate().map(|(i, r)| {
                let clockwise = ring_area2(r) < 0.0;
                if clockwise == (i == 0) { r.clone() } else { r.iter().rev().copied().collect() }
            })
        })
        .collect()
}

/// Segments of some lines, bucketed on a square grid, for nearest-crossing
/// queries along short rays.
pub struct SegmentGrid {
    cell: f64,
    segs: Vec<(Pt, Pt)>,
    cells: std::collections::HashMap<(i64, i64), Vec<u32>>,
}

impl SegmentGrid {
    /// `cell` should be about the longest ray asked about.
    pub fn new<'a>(lines: impl IntoIterator<Item = &'a [Pt]>, cell: f64) -> SegmentGrid {
        let mut g = SegmentGrid { cell, segs: Vec::new(), cells: Default::default() };
        for line in lines {
            for w in line.windows(2) {
                let i = g.segs.len() as u32;
                g.segs.push((w[0], w[1]));
                let (x0, y0) = g.key(Pt::new(w[0].x.min(w[1].x), w[0].y.min(w[1].y)));
                let (x1, y1) = g.key(Pt::new(w[0].x.max(w[1].x), w[0].y.max(w[1].y)));
                for x in x0..=x1 {
                    for y in y0..=y1 {
                        g.cells.entry((x, y)).or_default().push(i);
                    }
                }
            }
        }
        g
    }

    fn key(&self, p: Pt) -> (i64, i64) {
        ((p.x / self.cell).floor() as i64, (p.y / self.cell).floor() as i64)
    }

    /// Distance from `p` along the unit vector `dir` to the nearest segment
    /// crossed beyond `skip` and within `reach`, or `reach` when none is.
    pub fn ray(&self, p: Pt, dir: Pt, skip: f64, reach: f64) -> f64 {
        self.hit(p, dir, skip, reach).0
    }

    /// As `ray`, with the unit direction of the segment crossed.
    pub fn hit(&self, p: Pt, dir: Pt, skip: f64, reach: f64) -> (f64, Option<Pt>) {
        let end = Pt::new(p.x + dir.x * reach, p.y + dir.y * reach);
        let (x0, y0) = self.key(Pt::new(p.x.min(end.x), p.y.min(end.y)));
        let (x1, y1) = self.key(Pt::new(p.x.max(end.x), p.y.max(end.y)));
        let mut best = reach;
        let mut along = None;
        let mut seen = Vec::new();
        for x in x0..=x1 {
            for y in y0..=y1 {
                for &i in self.cells.get(&(x, y)).into_iter().flatten() {
                    if seen.contains(&i) {
                        continue;
                    }
                    seen.push(i);
                    let (a, b) = self.segs[i as usize];
                    let e = Pt::new(b.x - a.x, b.y - a.y);
                    let denom = dir.x * e.y - dir.y * e.x;
                    if denom.abs() < 1e-12 {
                        continue;
                    }
                    let w = Pt::new(a.x - p.x, a.y - p.y);
                    let u = (w.x * e.y - w.y * e.x) / denom;
                    let v = (w.x * dir.y - w.y * dir.x) / denom;
                    if u > skip && u < best && (0.0..=1.0).contains(&v) {
                        best = u;
                        let len = e.x.hypot(e.y);
                        along = Some(Pt::new(e.x / len, e.y / len));
                    }
                }
            }
        }
        (best, along)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn inward_rings_put_the_inside_on_the_right_and_rays_find_the_far_side() {
        // A 10 x 2 box with a hole, both digitised anticlockwise.
        let outer = vec![Pt::new(0.0, 0.0), Pt::new(10.0, 0.0), Pt::new(10.0, 2.0), Pt::new(0.0, 2.0), Pt::new(0.0, 0.0)];
        let hole = vec![Pt::new(4.0, 0.5), Pt::new(6.0, 0.5), Pt::new(6.0, 1.5), Pt::new(4.0, 1.5), Pt::new(4.0, 0.5)];
        let rings = inward_rings(&[vec![outer.clone(), hole.clone()]]);
        assert!(ring_area2(&rings[0]) < 0.0 && ring_area2(&rings[1]) > 0.0);
        // Right of travel along the outer ring's first edge points inside.
        let (a, b) = (rings[0][0], rings[0][1]);
        let t = Pt::new((b.x - a.x) / a.dist(b), (b.y - a.y) / a.dist(b));
        let inside = Pt::new(a.x + t.x * 0.5 + t.y * 0.1, a.y + t.y * 0.5 - t.x * 0.1);
        assert!(inside.x > 0.0 && inside.y > 0.0 && inside.y < 2.0, "{inside:?}");
        let grid = SegmentGrid::new(rings.iter().map(|r| &r[..]), 1.0);
        // From the bottom edge straight up: the top edge, 2 away.
        assert!((grid.ray(Pt::new(1.0, 0.0), Pt::new(0.0, 1.0), 0.01, 5.0) - 2.0).abs() < 1e-9);
        // Under the hole the hole's edge comes first.
        assert!((grid.ray(Pt::new(5.0, 0.0), Pt::new(0.0, 1.0), 0.01, 5.0) - 0.5).abs() < 1e-9);
        // Nothing within reach: the reach.
        assert_eq!(grid.ray(Pt::new(1.0, 0.0), Pt::new(0.0, 1.0), 0.01, 1.5), 1.5);
    }

    #[test]
    fn offset_handles_repeats_hairpins_and_rings() {
        let p = Pt::new;
        // A repeated vertex must not spike.
        let o = offset_line(&[p(0.0, 0.0), p(10.0, 0.0), p(10.0, 0.0), p(20.0, 0.0)], 1.0);
        assert!(o.iter().all(|q| (q.y - 1.0).abs() < 1e-9), "{o:?}");
        // A right-angle corner is mitred to sqrt(2) offsets.
        let o = offset_line(&[p(0.0, 0.0), p(10.0, 0.0), p(10.0, 10.0)], 1.0);
        assert!((o[1].x - 9.0).abs() < 1e-9 && (o[1].y - 1.0).abs() < 1e-9, "{o:?}");
        // A hairpin is held at four offsets from its vertex, never collapsing inwards.
        let o = offset_line(&[p(0.0, 0.0), p(10.0, 0.0), p(0.0, 0.5)], 1.0);
        assert!((o[1].dist(p(10.0, 0.0)) - 4.0).abs() < 1e-6, "{o:?}");
        // A square ring grown outwards (clockwise ring, left is outside) stays closed and square.
        let o = offset_line(&[p(0.0, 0.0), p(0.0, 10.0), p(10.0, 10.0), p(10.0, 0.0), p(0.0, 0.0)], 1.0);
        assert_eq!(o.first(), o.last());
        assert!((o[0].x + 1.0).abs() < 1e-9 && (o[0].y + 1.0).abs() < 1e-9, "{o:?}");
    }
}
