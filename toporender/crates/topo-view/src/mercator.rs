//! MapLibre's camera in pack (NZTM) terms. MapLibre draws Web Mercator, which
//! (without pitch) is an exact affine map from Mercator world units to
//! screen pixels; NZTM to Mercator is smooth and conformal, so each tile is
//! drawn through a local affine fitted at its centre.

use topo_core::geom::{BBox, Pt};
use topo_core::proj::{from_nztm, to_nztm};
use topo_gpu::Placement;

/// Mercator world units (0..1, y down) to output pixels:
/// `x = a[0] mx + a[1] my + a[2]`, `y = a[3] mx + a[4] my + a[5]`.
#[derive(Clone, Copy, Debug)]
pub struct Mercator {
    pub a: [f64; 6],
}

/// Ground steps, metres, for the finite differences of a placement: first
/// and second derivatives.
const STEP: f64 = 50.0;
const CURVE_STEP: f64 = 2000.0;
/// Points sampled along each screen edge to bound the ground it shows.
const EDGE_SAMPLES: usize = 8;

fn merc(lon: f64, lat: f64) -> (f64, f64) {
    let phi = lat.to_radians();
    ((lon + 180.0) / 360.0, (1.0 - (std::f64::consts::FRAC_PI_4 + phi / 2.0).tan().ln() / std::f64::consts::PI) / 2.0)
}

fn merc_inv(x: f64, y: f64) -> (f64, f64) {
    let lat = (std::f64::consts::PI * (1.0 - 2.0 * y)).sinh().atan().to_degrees();
    (x * 360.0 - 180.0, lat)
}

/// NZTM to Mercator world units near one ground point, to second order:
/// with `d = ground - at`, Mercator is `m0 + dx d.x + dy d.y` plus, per axis
/// `i`, `(h[i][0] d.x² + 2 h[i][1] d.x d.y + h[i][2] d.y²) / 2`. It does not
/// depend on the camera, so a tile needs it only once.
#[derive(Clone, Copy, Debug)]
pub struct Fit {
    m0: [f64; 2],
    dx: [f64; 2],
    dy: [f64; 2],
    h: [[f64; 3]; 2],
}

impl Fit {
    pub fn at(at: Pt) -> Fit {
        let m = |dx: f64, dy: f64| {
            let (lon, lat) = from_nztm(Pt::new(at.x + dx, at.y + dy));
            let (x, y) = merc(lon, lat);
            [x, y]
        };
        let d = |dx: f64, dy: f64| {
            let (p, q) = (m(dx, dy), m(-dx, -dy));
            [(p[0] - q[0]) / (2.0 * STEP), (p[1] - q[1]) / (2.0 * STEP)]
        };
        let m0 = m(0.0, 0.0);
        let c = CURVE_STEP;
        let (xp, xm, yp, ym) = (m(c, 0.0), m(-c, 0.0), m(0.0, c), m(0.0, -c));
        let (pp, pm, mp, mm) = (m(c, c), m(c, -c), m(-c, c), m(-c, -c));
        let h2 = c * c;
        let h = [0, 1].map(|i| [(xp[i] - 2.0 * m0[i] + xm[i]) / h2, (pp[i] - pm[i] - mp[i] + mm[i]) / (4.0 * h2), (yp[i] - 2.0 * m0[i] + ym[i]) / h2]);
        Fit { m0, dx: d(STEP, 0.0), dy: d(0.0, STEP), h }
    }
}

impl Mercator {
    pub fn pixel(&self, g: Pt) -> [f64; 2] {
        let (lon, lat) = from_nztm(g);
        let (x, y) = merc(lon, lat);
        let a = &self.a;
        [a[0] * x + a[1] * y + a[2], a[3] * x + a[4] * y + a[5]]
    }

    pub fn ground(&self, p: [f64; 2]) -> Pt {
        let a = &self.a;
        let det = a[0] * a[4] - a[1] * a[3];
        let (qx, qy) = (p[0] - a[2], p[1] - a[5]);
        let (x, y) = ((a[4] * qx - a[1] * qy) / det, (a[0] * qy - a[3] * qx) / det);
        let (lon, lat) = merc_inv(x, y);
        to_nztm(lon, lat)
    }

    pub fn placement(&self, at: Pt) -> Placement {
        self.apply(&Fit::at(at))
    }

    /// A placement from a fit made once for the point: the camera is affine
    /// in Mercator, so it carries the fit's expansion through unchanged.
    pub fn apply(&self, fit: &Fit) -> Placement {
        let a = &self.a;
        let lin = |v: [f64; 2]| [a[0] * v[0] + a[1] * v[1], a[3] * v[0] + a[4] * v[1]];
        let px = lin(fit.m0);
        let (ex, ey) = (lin(fit.dx), lin(fit.dy));
        let q = [0, 1].map(|i| [0, 1, 2].map(|k| a[3 * i] * fit.h[0][k] + a[3 * i + 1] * fit.h[1][k]));
        Placement { m: [[ex[0], ey[0]], [ex[1], ey[1]]], px: [px[0] + a[2], px[1] + a[5]], q }
    }

    /// The ground a `w` x `h` pixel output shows, padded slightly for the
    /// curvature of its edges, and ground metres per pixel at its centre.
    pub fn view(&self, w: f64, h: f64) -> (BBox, f64) {
        let mut b = BBox::EMPTY;
        for i in 0..=EDGE_SAMPLES {
            let t = i as f64 / EDGE_SAMPLES as f64;
            for p in [[t * w, 0.0], [t * w, h], [0.0, t * h], [w, t * h]] {
                let g = self.ground(p);
                b = b.union(BBox::new(g.x, g.y, g.x, g.y));
            }
        }
        let centre = self.ground([w / 2.0, h / 2.0]);
        let m = self.placement(centre).m;
        let upp = 1.0 / m[0][0].hypot(m[1][0]);
        let pad = 2.0 * upp;
        (BBox::new(b.min_x - pad, b.min_y - pad, b.max_x + pad, b.max_y + pad), upp)
    }

    /// The ground under the pixel rectangle `x0, y0, x1, y1`, padded like `view`'s.
    pub fn ground_bounds(&self, rect: [f64; 4]) -> BBox {
        let [x0, y0, x1, y1] = rect;
        let mut b = BBox::EMPTY;
        for i in 0..=EDGE_SAMPLES {
            let t = i as f64 / EDGE_SAMPLES as f64;
            let (x, y) = (x0 + t * (x1 - x0), y0 + t * (y1 - y0));
            for p in [[x, y0], [x, y1], [x0, y], [x1, y]] {
                let g = self.ground(p);
                b = b.union(BBox::new(g.x, g.y, g.x, g.y));
            }
        }
        let m = self.placement(self.ground([(x0 + x1) / 2.0, (y0 + y1) / 2.0])).m;
        let pad = 2.0 / m[0][0].hypot(m[1][0]);
        BBox::new(b.min_x - pad, b.min_y - pad, b.max_x + pad, b.max_y + pad)
    }

    /// Longitude and latitude bounds of a ground box: west, south, east, north.
    pub fn lnglat_bounds(b: &BBox) -> [f64; 4] {
        let corners = [(b.min_x, b.min_y), (b.max_x, b.min_y), (b.min_x, b.max_y), (b.max_x, b.max_y)].map(|(x, y)| from_nztm(Pt::new(x, y)));
        let f = |sel: fn(&(f64, f64)) -> f64, pick: fn(f64, f64) -> f64| corners.iter().map(sel).fold(f64::NAN, pick);
        [f(|c| c.0, f64::min), f(|c| c.1, f64::min), f(|c| c.0, f64::max), f(|c| c.1, f64::max)]
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// MapLibre at zoom `z` (512 px tiles), centred on `lon`, `lat`, rotated by `bearing` degrees.
    fn camera(lon: f64, lat: f64, z: f64, bearing: f64, w: f64, h: f64) -> Mercator {
        let world = 512.0 * 2f64.powf(z);
        let (cx, cy) = merc(lon, lat);
        let (s, c) = (-bearing.to_radians()).sin_cos();
        let (a, b, d, e) = (world * c, -world * s, world * s, world * c);
        Mercator { a: [a, b, w / 2.0 - a * cx - b * cy, d, e, h / 2.0 - d * cx - e * cy] }
    }

    #[test]
    fn local_placements_match_the_projection_across_a_tile() {
        // Level 3 tiles (64 km) are drawn from about 40 m per pixel (z11 here), level 0 (8 km) below 20.
        for (z, bearing, half_tile) in [(11.0, 0.0, 32_000.0), (11.5, 45.0, 32_000.0), (13.0, 30.0, 4_000.0), (16.0, -75.0, 4_000.0)] {
            let cam = camera(174.78, -41.29, z, bearing, 1600.0, 1000.0);
            let centre = to_nztm(174.78, -41.29);
            let p = cam.placement(centre);
            let mut worst: f64 = 0.0;
            for (dx, dy) in [(1.0, 1.0), (-1.0, 1.0), (1.0, -1.0), (-1.0, -1.0), (1.0, 0.0), (0.0, 1.0)] {
                let g = Pt::new(centre.x + dx * half_tile, centre.y + dy * half_tile);
                let exact = cam.pixel(g);
                let (gx, gy) = (g.x - centre.x, g.y - centre.y);
                let curve = |q: [f64; 3]| (q[0] * gx * gx + 2.0 * q[1] * gx * gy + q[2] * gy * gy) / 2.0;
                let approx = [p.px[0] + p.m[0][0] * gx + p.m[0][1] * gy + curve(p.q[0]), p.px[1] + p.m[1][0] * gx + p.m[1][1] * gy + curve(p.q[1])];
                worst = worst.max((exact[0] - approx[0]).hypot(exact[1] - approx[1]));
            }
            // A pixel is about 76 m at z11 and 2.4 m at z16 here.
            let upp = cam.view(1600.0, 1000.0).1;
            eprintln!("z{z} bearing {bearing}: worst {worst:.3} px over a {} km tile, {upp:.2} m/px", 2.0 * half_tile / 1000.0);
            assert!(worst < 0.1, "second-order fit is {worst} px out at z{z}");
        }
    }

    #[test]
    fn view_bounds_contain_the_screen_and_round_trip() {
        let cam = camera(175.57, -39.28, 12.5, 20.0, 1200.0, 800.0);
        let (b, upp) = cam.view(1200.0, 800.0);
        for p in [[0.0, 0.0], [1200.0, 0.0], [0.0, 800.0], [1200.0, 800.0], [600.0, 400.0]] {
            let g = cam.ground(p);
            assert!(b.min_x <= g.x && g.x <= b.max_x && b.min_y <= g.y && g.y <= b.max_y);
            let back = cam.pixel(g);
            assert!((back[0] - p[0]).abs() < 1e-3 && (back[1] - p[1]).abs() < 1e-3);
        }
        assert!(upp > 10.0 && upp < 30.0, "{upp}");
    }
}
