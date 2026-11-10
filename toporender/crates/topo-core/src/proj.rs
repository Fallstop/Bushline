//! NZGD2000 geographic <-> NZTM2000 (EPSG:2193), Krüger series to n^3.
//! Sub-millimetre across New Zealand's longitude range.

use crate::geom::Pt;

const A: f64 = 6_378_137.0;
const F: f64 = 1.0 / 298.257_222_101;
const LON0: f64 = 173.0;
const K0: f64 = 0.9996;
const FE: f64 = 1_600_000.0;
const FN: f64 = 10_000_000.0;

struct Consts {
    n: f64,
    big_a: f64,
    alpha: [f64; 3],
    beta: [f64; 3],
    delta: [f64; 3],
}

fn consts() -> Consts {
    let n = F / (2.0 - F);
    let (n2, n3) = (n * n, n * n * n);
    Consts {
        n,
        big_a: A / (1.0 + n) * (1.0 + n2 / 4.0 + n2 * n2 / 64.0),
        alpha: [n / 2.0 - 2.0 * n2 / 3.0 + 5.0 * n3 / 16.0, 13.0 * n2 / 48.0 - 3.0 * n3 / 5.0, 61.0 * n3 / 240.0],
        beta: [n / 2.0 - 2.0 * n2 / 3.0 + 37.0 * n3 / 96.0, n2 / 48.0 + n3 / 15.0, 17.0 * n3 / 480.0],
        delta: [2.0 * n - 2.0 * n2 / 3.0 - 2.0 * n3, 7.0 * n2 / 3.0 - 8.0 * n3 / 5.0, 56.0 * n3 / 15.0],
    }
}

/// (longitude, latitude) in degrees -> (easting, northing) in metres.
pub fn to_nztm(lon: f64, lat: f64) -> Pt {
    let c = consts();
    let phi = lat.to_radians();
    // Wrap so the Chatham Islands (west longitudes) land east of the central meridian.
    let mut dl = lon - LON0;
    if dl < -180.0 {
        dl += 360.0;
    }
    let lam = dl.to_radians();
    let e = 2.0 * c.n.sqrt() / (1.0 + c.n);
    let t = (phi.sin().atanh() - e * (e * phi.sin()).atanh()).sinh();
    let xi = (t / lam.cos()).atan();
    let eta = (lam.sin() / (1.0 + t * t).sqrt()).atanh();
    let (mut x, mut y) = (eta, xi);
    for (j, a) in c.alpha.iter().enumerate() {
        let k = 2.0 * (j as f64 + 1.0);
        x += a * (k * xi).cos() * (k * eta).sinh();
        y += a * (k * xi).sin() * (k * eta).cosh();
    }
    Pt::new(FE + K0 * c.big_a * x, FN + K0 * c.big_a * y)
}

/// (easting, northing) in metres -> (longitude, latitude) in degrees.
pub fn from_nztm(p: Pt) -> (f64, f64) {
    let c = consts();
    let xi = (p.y - FN) / (K0 * c.big_a);
    let eta = (p.x - FE) / (K0 * c.big_a);
    let (mut xi1, mut eta1) = (xi, eta);
    for (j, b) in c.beta.iter().enumerate() {
        let k = 2.0 * (j as f64 + 1.0);
        xi1 -= b * (k * xi).sin() * (k * eta).cosh();
        eta1 -= b * (k * xi).cos() * (k * eta).sinh();
    }
    let chi = (xi1.sin() / eta1.cosh()).asin();
    let mut phi = chi;
    for (j, d) in c.delta.iter().enumerate() {
        phi += d * (2.0 * (j as f64 + 1.0) * chi).sin();
    }
    let lam = (eta1.sinh() / xi1.cos()).atan();
    // Keep longitudes in (-180, 180], as the Chatham Islands are stored.
    let lon = LON0 + lam.to_degrees();
    (if lon > 180.0 { lon - 360.0 } else { lon }, phi.to_degrees())
}

#[cfg(test)]
mod tests {
    use super::*;

    // Reference values from PROJ 9 (EPSG:4167 -> EPSG:2193).
    #[test]
    fn matches_proj() {
        for (lon, lat, e, n) in [
            (173.0, -41.0, 1_600_000.0, 5_461_242.9382),
            (166.5, -46.0, 1_096_728.1030, 4_885_373.7638),
            (178.5, -37.5, 2_086_339.9072, 5_835_423.6595),
            (174.7762, -41.2865, 1_748_735.5531, 5_427_916.4789),
            (-176.4, -44.3, 2_445_653.2199, 5_039_853.1595),
        ] {
            let p = to_nztm(lon, lat);
            assert!((p.x - e).abs() < 0.002 && (p.y - n).abs() < 0.002, "{lon},{lat} -> {p:?}");
            let (lo, la) = from_nztm(p);
            let dlon = (lo - lon).rem_euclid(360.0);
            assert!(dlon.min(360.0 - dlon) < 1e-7 && (la - lat).abs() < 1e-7);
        }
    }
}
