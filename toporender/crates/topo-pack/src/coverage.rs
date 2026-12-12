//! Offline coverage shared by the Android and web apps. Only the small boundary
//! survives a quote. The saved plan never needs the original GPX or recording.
use topo_core::geom::{BBox, Pt};
use topo_core::proj::to_nztm;

use crate::{Entry, Header};

const STRIPS: usize = 160;
const MAX_VERTICES: usize = 512;
const PADDING_METRES: f64 = 500.0;

fn swap(p: Pt, flip: bool) -> Pt {
    if flip { Pt::new(p.y, p.x) } else { p }
}

/// The outer limits of a route in narrow strips along one axis. Both ends of
/// each strip must cover its full limits, including bends and the desired margin.
/// The result is a simple polygon even on loops and routes that double back.
/// A closed circuit deliberately keeps the country enclosed by the track.
fn envelope(xy: &[f64], limits: BBox, margin: Pt, flip: bool) -> (Vec<Pt>, f64) {
    let a = swap(Pt::new(limits.min_x, limits.min_y), flip);
    let b = swap(Pt::new(limits.max_x, limits.max_y), flip);
    let pad = swap(margin, flip);
    let start = a.x - pad.x;
    let span = b.x - a.x + 2.0 * pad.x;
    let count = (span / (0.6 * pad.x)).ceil().clamp(1.0, STRIPS as f64) as usize;
    let step = span / count as f64;
    let bin = |x: f64| (((x - start) / step) as usize).min(count - 1);
    let mut strips = vec![(f64::INFINITY, f64::NEG_INFINITY); count];
    let mut last = None;
    for p in xy.as_chunks::<2>().0 {
        if p[0].is_nan() {
            last = None;
            continue;
        }
        let point = swap(Pt::new(p[0], p[1]), flip);
        let from = last.replace(point).unwrap_or(point);
        let (left, right) = if from.x <= point.x { (from, point) } else { (point, from) };
        let lo = bin(left.x - pad.x);
        let hi = bin(right.x + pad.x);
        // Intersect with the strip expanded along x, then expand the y range.
        // Long, sparsely sampled legs get exactly the same treatment as short ones.
        for (i, (min, max)) in strips[lo..=hi].iter_mut().enumerate() {
            let x = start + (lo + i) as f64 * step;
            let (v, w) = if left.x == right.x {
                (left.y, right.y)
            } else {
                let y = |u: f64| left.y + (right.y - left.y) * ((u - left.x) / (right.x - left.x)).clamp(0.0, 1.0);
                (y(x - pad.x), y(x + step + pad.x))
            };
            *min = min.min(v.min(w) - pad.y);
            *max = max.max(v.max(w) + pad.y);
        }
    }
    let mut low: Vec<Pt> = Vec::with_capacity(count + 1);
    let mut high = Vec::with_capacity(count + 1);
    let mut area = 0.0;
    let mut prev = strips[0];
    let mut prev_x = start;
    let mut prev_width = prev.1 - prev.0;
    for i in 0..=count {
        let next = strips.get(i).copied().unwrap_or(prev);
        let (min, max) = (prev.0.min(next.0), prev.1.max(next.1));
        prev = next;
        // Separate GPX segments may leave empty strips. Span the space between
        // them on the map without ever creating a leg or adding route distance.
        if min > max {
            continue;
        }
        let x = start + i as f64 * step;
        let width = max - min;
        area += (prev_width + width) * 0.5 * (x - prev_x);
        prev_width = width;
        prev_x = x;
        push_corner(&mut low, Pt::new(x, min));
        push_corner(&mut high, Pt::new(x, max));
    }
    low.extend(high.into_iter().rev());
    if flip {
        low.reverse();
        for pt in &mut low {
            *pt = swap(*pt, true);
        }
    }
    (low, area)
}

// Omit collinear vertices. The tolerance is well below a millimetre.
fn push_corner(edge: &mut Vec<Pt>, point: Pt) {
    if let [.., a, b] = edge.as_slice() {
        let t = (b.x - a.x) / (point.x - a.x);
        if (b.y - (a.y + t * (point.y - a.y))).abs() < 1e-10 {
            edge.pop();
        }
    }
    edge.push(point);
}

/// Interleaved longitude and latitude degrees. A NaN pair separates runs.
/// Empty if the route is outside mainland coverage or a rectangle works as well.
pub fn trip_outline(xy: &[f64]) -> Vec<f64> {
    if xy.len() < 4 || !xy.len().is_multiple_of(2) {
        return vec![];
    }
    let mut extent = BBox::EMPTY;
    for v in xy.as_chunks::<2>().0 {
        if v[0].is_nan() && v[1].is_nan() {
            continue;
        }
        if !(160.0..=180.0).contains(&v[0]) || !(-51.0..=-31.0).contains(&v[1]) {
            return vec![];
        }
        extent.add(Pt::new(v[0], v[1]));
    }
    let dy = PADDING_METRES / 110_500.0;
    let dx = dy / extent.min_y.to_radians().cos();
    if extent.width() < dx || extent.height() < dy || extent.max_x + dx > 180.0 {
        return vec![];
    }
    let horizontal = envelope(xy, extent, Pt::new(dx, dy), false);
    let vertical = envelope(xy, extent, Pt::new(dx, dy), true);
    let (points, area) = if horizontal.1 <= vertical.1 { horizontal } else { vertical };
    // Avoid storing a complicated outline that saves almost nothing.
    if area >= 0.97 * (extent.width() + 2.0 * dx) * (extent.height() + 2.0 * dy) {
        return vec![];
    }
    points.into_iter().flat_map(|p| [p.x, p.y]).collect()
}

/// A bounded polygon in NZTM. Split geographic edges at about 4 km so that
/// curved lines of latitude are not treated as long chords at pack boundaries.
pub struct Outline {
    points: Vec<Pt>,
    bounds: BBox,
    geographic: BBox,
}

impl Outline {
    pub fn new(xy: &[f64]) -> Option<Self> {
        if !(6..=MAX_VERTICES * 2).contains(&xy.len()) || !xy.len().is_multiple_of(2) {
            return None;
        }
        let mut points = Vec::new();
        let mut geographic = BBox::EMPTY;
        let mut a = Pt::new(xy[xy.len() - 2], xy[xy.len() - 1]);
        for p in xy.as_chunks::<2>().0 {
            let b = Pt::new(p[0], p[1]);
            geographic.add(b);
            if !(-180.0..=180.0).contains(&b.x) || !(-85.0..=85.0).contains(&b.y) {
                return None;
            }
            let count = ((a.x - b.x).abs().max((a.y - b.y).abs()) * 28.0).ceil().clamp(1.0, 2048.0) as usize;
            if points.len() + count > 8192 {
                return None;
            }
            for i in 1..=count {
                let p = a.lerp(b, i as f64 / count as f64);
                let projected = to_nztm(p.x, p.y);
                if !(projected.x.is_finite() && projected.y.is_finite()) {
                    return None;
                }
                points.push(projected);
            }
            a = b;
        }
        Some(Self { bounds: BBox::of(points.iter().copied()), geographic, points })
    }

    fn touches(&self, tile: BBox) -> bool {
        // Allow for the chord error and projection round-off at the boundary.
        let tile = tile.grow(2.0);
        if !self.bounds.intersects(&tile) {
            return false;
        }
        let mut a = self.points[self.points.len() - 1];
        let mut inside = false;
        for &b in &self.points {
            if (a.y > tile.min_y) != (b.y > tile.min_y) && tile.min_x < a.x + (tile.min_y - a.y) * (b.x - a.x) / (b.y - a.y) {
                inside = !inside;
            }
            if tile.intersects(&BBox::of([a, b])) {
                // The edges already overlap in x and y. The only remaining
                // separating axis is the normal of this line segment.
                let dx = b.x - a.x;
                let dy = b.y - a.y;
                let x = tile.min_x + tile.max_x - 2.0 * a.x;
                let y = tile.min_y + tile.max_y - 2.0 * a.y;
                if (x * dy - y * dx).abs() <= tile.width() * dy.abs() + tile.height() * dx.abs() {
                    return true;
                }
            }
            a = b;
        }
        inside
    }
}

impl Header {
    pub fn tiles_under<'a>(&'a self, outline: &'a Outline) -> impl Iterator<Item = &'a Entry> {
        // Clip to the same candidates as a rectangular download. The allowance
        // for curved edges must never make a smaller map fetch an extra block.
        let b = outline.geographic;
        self.tiles_in([b.min_x, b.min_y, b.max_x, b.max_y]).filter(move |e| outline.touches(self.grid.at(e.level).bbox(e.tx, e.ty)))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{Grid, StyleBlock};
    use topo_core::scene::Scene;

    #[test]
    fn no_outline_for_invalid_or_rectangular_tracks() {
        for line in [
            &[][..],
            &[173.0, -42.0, 174.0],
            &[173.0, -42.0, f64::NAN, -40.0],
            &[f64::NAN; 4],
            &[173.0, -42.0, 180.0, -41.0],
            &[173.0, -42.0, 173.0, -41.0],
            &[173.0, -42.0, 173.2, -42.0, 173.2, -41.8, 173.0, -41.8, 173.0, -42.0],
        ] {
            assert!(trip_outline(line).is_empty(), "{line:?}");
        }
        assert!(Outline::new(&[173.0, -42.0, 173.0, -41.0]).is_none());
        assert!(Outline::new(&[173.0, -42.0, 173.0, -41.0, f64::NAN, -41.0]).is_none());
        assert!(Outline::new(&[0.0; MAX_VERTICES * 2 + 2]).is_none());
    }

    fn at(lon: f64, lat: f64) -> BBox {
        let p = to_nztm(lon, lat);
        BBox::of([p])
    }

    #[test]
    fn sparse_legs_bends_and_separate_runs_keep_the_margin() {
        for line in [
            vec![173.0, -42.0, 173.45, -41.5, 173.25, -41.6, 173.15, -41.35],
            vec![173.0, -41.8, 173.05, -41.9, f64::NAN, f64::NAN, 173.8, -41.15, 173.6, -41.3],
            vec![173.0, -41.8, 173.0, -41.5, 173.5, -41.5, 173.55, -41.2],
        ] {
            let ring = trip_outline(&line);
            assert!(ring.len() <= (STRIPS + 1) * 4);
            let outline = Outline::new(&ring).expect("smaller than a box");
            for p in line.windows(4).step_by(2).filter(|p| p.iter().all(|x| x.is_finite())) {
                for i in 0..=128 {
                    let v = Pt::new(p[0], p[1]).lerp(Pt::new(p[2], p[3]), i as f64 / 128.0);
                    for angle in (0..360).step_by(45) {
                        let (sin, cos) = (angle as f64).to_radians().sin_cos();
                        let d = 500.0 / 111_195.0;
                        assert!(outline.touches(at(v.x + d * cos / v.y.to_radians().cos(), v.y + d * sin)));
                    }
                }
            }
        }
    }

    #[test]
    fn diagonal_includes_edge_crossings_and_contained_tiles_but_skips_corners() {
        let ring = trip_outline(&[173.0, -42.0, 173.5, -41.5]);
        let outline = Outline::new(&ring).unwrap();
        let centre = at(173.25, -41.75);
        assert!(outline.touches(centre.grow(100.0)));
        assert!(outline.touches(centre.grow(2000.0)));
        assert!(outline.touches(centre.grow(50_000.0)));
        assert!(!outline.touches(at(173.05, -41.55).grow(5000.0)));
        let grid = Grid { origin: to_nztm(172.9, -42.1), tile_size: 5000.0 };
        let mut header = Header { grid, style: StyleBlock::of(&Scene::default(), vec![]), tiles: vec![], levels: vec![0, 1, 2] };
        for &level in &header.levels {
            for tx in 0..16 {
                for ty in 0..16 {
                    header.tiles.push(Entry { level, tx, ty, offset: header.tiles.len() as u64, len: 1 });
                }
            }
        }
        let b = outline.geographic;
        let wide: Vec<_> = header.tiles_in([b.min_x, b.min_y, b.max_x, b.max_y]).map(|e| e.offset).collect();
        let narrow: Vec<_> = header.tiles_under(&outline).collect();
        assert!(narrow.len() < wide.len() / 2);
        assert!(narrow.iter().all(|e| wide.contains(&e.offset)));
        for &level in &header.levels {
            assert!(narrow.iter().any(|e| e.level == level && grid.at(level).bbox(e.tx, e.ty).intersects(&centre)));
        }
    }
}
