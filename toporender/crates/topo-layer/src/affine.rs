//! Plane affine maps: `x' = a[0] x + a[1] y + a[2]`, `y' = a[3] x + a[4] y + a[5]`.

pub type Affine = [f64; 6];

/// `a` after `b`.
pub fn compose(a: &Affine, b: &Affine) -> Affine {
    [
        a[0] * b[0] + a[1] * b[3],
        a[0] * b[1] + a[1] * b[4],
        a[0] * b[2] + a[1] * b[5] + a[2],
        a[3] * b[0] + a[4] * b[3],
        a[3] * b[1] + a[4] * b[4],
        a[3] * b[2] + a[4] * b[5] + a[5],
    ]
}

/// The inverse, or `None` for a map that flattens the plane.
pub fn invert(a: &Affine) -> Option<Affine> {
    let det = a[0] * a[4] - a[1] * a[3];
    if !det.is_finite() || det == 0.0 {
        return None;
    }
    let (p, q, r, s) = (a[4] / det, -a[1] / det, -a[3] / det, a[0] / det);
    Some([p, q, -(p * a[2] + q * a[5]), r, s, -(r * a[2] + s * a[5])])
}

pub fn apply(a: &Affine, p: [f64; 2]) -> [f64; 2] {
    [a[0] * p[0] + a[1] * p[1] + a[2], a[3] * p[0] + a[4] * p[1] + a[5]]
}

pub fn translate(x: f64, y: f64) -> Affine {
    [1.0, 0.0, x, 0.0, 1.0, y]
}

/// Lengths grow by this factor (for a map that keeps shape).
pub fn scale(a: &Affine) -> f64 {
    (a[0] * a[4] - a[1] * a[3]).abs().sqrt()
}

/// The turn, radians.
pub fn rotation(a: &Affine) -> f64 {
    a[3].atan2(a[0])
}

/// `a` followed by a zoom of `k` about the point `c` of its output.
pub fn zoom_about(a: &Affine, k: f64, c: [f64; 2]) -> Affine {
    compose(&[k, 0.0, c[0] * (1.0 - k), 0.0, k, c[1] * (1.0 - k)], a)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn inverse_and_composition_round_trip() {
        let a = [3.0, -1.5, 40.0, 1.5, 3.0, -7.0];
        let back = compose(&invert(&a).unwrap(), &a);
        for (got, want) in back.iter().zip([1.0, 0.0, 0.0, 0.0, 1.0, 0.0]) {
            assert!((got - want).abs() < 1e-12, "{back:?}");
        }
        assert!((scale(&a) - (3.0f64 * 3.0 + 1.5 * 1.5).sqrt()).abs() < 1e-12);
        assert!((rotation(&a) - 1.5f64.atan2(3.0)).abs() < 1e-12);
        let z = zoom_about(&a, 2.0, [10.0, 20.0]);
        let p = apply(&invert(&a).unwrap(), [10.0, 20.0]);
        let q = apply(&z, p);
        assert!((q[0] - 10.0).abs() < 1e-9 && (q[1] - 20.0).abs() < 1e-9);
        assert!(invert(&[1.0, 2.0, 0.0, 2.0, 4.0, 0.0]).is_none());
    }
}
