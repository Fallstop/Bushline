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

/// Parallel offset of an open polyline by `d` (positive = left of travel direction,
/// with y pointing north). Mitre joins, clamped to 4x the offset.
pub fn offset_line(line: &[Pt], d: f64) -> Vec<Pt> {
    let n = line.len();
    if n < 2 || d == 0.0 {
        return line.to_vec();
    }
    let normal = |a: Pt, b: Pt| {
        let len = a.dist(b).max(1e-12);
        Pt::new(-(b.y - a.y) / len, (b.x - a.x) / len)
    };
    let mut out = Vec::with_capacity(n);
    for i in 0..n {
        let n0 = if i > 0 { Some(normal(line[i - 1], line[i])) } else { None };
        let n1 = if i + 1 < n { Some(normal(line[i], line[i + 1])) } else { None };
        let (nx, ny) = match (n0, n1) {
            (Some(a), Some(b)) => {
                let (mx, my) = (a.x + b.x, a.y + b.y);
                let m2 = mx * mx + my * my;
                if m2 < 1e-9 {
                    (a.x, a.y)
                } else {
                    // Mitre length is 1/cos(half angle); cap it so hairpins stay bounded.
                    let k = (2.0 / m2).min(4.0);
                    (mx * k, my * k)
                }
            }
            (Some(a), None) | (None, Some(a)) => (a.x, a.y),
            (None, None) => (0.0, 0.0),
        };
        out.push(Pt::new(line[i].x + nx * d, line[i].y + ny * d));
    }
    out
}
