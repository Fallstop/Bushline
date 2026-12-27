//! Lines as chains of whole pixels: no anti-aliasing, no doubled corners.

/// A pixel of a chain and how far along the line it lies, in pixels.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Step {
    pub x: i32,
    pub y: i32,
    pub at: f64,
}

/// Drops vertices closer than `tol` to the line through their neighbours, so a
/// digitised line does not jitter once it is only a pixel wide.
pub fn simplify(pts: &[(f64, f64)], tol: f64) -> Vec<(f64, f64)> {
    if pts.len() < 3 {
        return pts.to_vec();
    }
    let mut keep = vec![false; pts.len()];
    keep[0] = true;
    keep[pts.len() - 1] = true;
    let mut stack = vec![(0, pts.len() - 1)];
    while let Some((a, b)) = stack.pop() {
        let (pa, pb) = (pts[a], pts[b]);
        let (dx, dy) = (pb.0 - pa.0, pb.1 - pa.1);
        let len = dx.hypot(dy);
        let mut worst = (0.0, a);
        for (i, p) in pts.iter().enumerate().take(b).skip(a + 1) {
            let (ex, ey) = (p.0 - pa.0, p.1 - pa.1);
            let d = if len > 1e-9 { (ex * dy - ey * dx).abs() / len } else { ex.hypot(ey) };
            if d > worst.0 {
                worst = (d, i);
            }
        }
        if worst.0 > tol {
            keep[worst.1] = true;
            stack.push((a, worst.1));
            stack.push((worst.1, b));
        }
    }
    pts.iter().zip(keep).filter(|(_, k)| *k).map(|(p, _)| *p).collect()
}

/// The pixels a line passes through, eight-connected, one per row or column.
pub fn trace(pts: &[(f64, f64)], start: f64) -> Vec<Step> {
    let mut out: Vec<Step> = Vec::new();
    let mut at = start;
    for w in pts.windows(2) {
        let ((x0, y0), (x1, y1)) = (w[0], w[1]);
        let (dx, dy) = (x1 - x0, y1 - y0);
        let len = dx.hypot(dy);
        let n = dx.abs().max(dy.abs());
        if n < 1e-9 {
            continue;
        }
        // Sample where the line crosses the middle of each column (or row).
        let steep = dy.abs() > dx.abs();
        let (m0, dm) = if steep { (y0, dy) } else { (x0, dx) };
        let (lo, hi) = if dm > 0.0 { (m0, m0 + dm) } else { (m0 + dm, m0) };
        let (first, last) = ((lo - 0.5).ceil() as i64, (hi - 0.5).floor() as i64);
        let mut hit = |c: i64| {
            let t = (c as f64 + 0.5 - m0) / dm;
            let (x, y) = if steep { ((x0 + t * dx).floor() as i32, c as i32) } else { (c as i32, (y0 + t * dy).floor() as i32) };
            join(&mut out, Step { x, y, at: at + t * len });
        };
        if dm > 0.0 {
            (first..=last).for_each(&mut hit)
        } else {
            (first..=last).rev().for_each(&mut hit)
        }
        at += len;
    }
    if out.is_empty()
        && let Some(p) = pts.first()
    {
        out.push(Step { x: p.0.floor() as i32, y: p.1.floor() as i32, at: start });
    }
    thin(out)
}

/// Appends a pixel, filling any gap a change of direction left.
fn join(out: &mut Vec<Step>, s: Step) {
    let Some(&p) = out.last() else {
        out.push(s);
        return;
    };
    let n = (s.x - p.x).abs().max((s.y - p.y).abs());
    for i in 1..n {
        let t = i as f64 / n as f64;
        let lerp = |a: i32, b: i32| (a as f64 + (b - a) as f64 * t).round() as i32;
        out.push(Step { x: lerp(p.x, s.x), y: lerp(p.y, s.y), at: p.at + (s.at - p.at) * t });
    }
    if n > 0 {
        out.push(s);
    }
}

/// Removes the elbow of every L, so a diagonal stays one pixel thick.
fn thin(steps: Vec<Step>) -> Vec<Step> {
    let mut out: Vec<Step> = Vec::with_capacity(steps.len());
    let mut i = 0;
    while i < steps.len() {
        if let (Some(a), Some(c)) = (out.last(), steps.get(i + 1)) {
            let b = steps[i];
            let elbow = (a.x == b.x && b.y == c.y) || (a.y == b.y && b.x == c.x);
            if elbow && (a.x - c.x).abs() == 1 && (a.y - c.y).abs() == 1 {
                i += 1;
                continue;
            }
        }
        out.push(steps[i]);
        i += 1;
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_line_is_one_pixel_thick() {
        let steps = trace(&[(0.2, 0.3), (20.7, 13.1), (3.0, 25.5)], 0.0);
        for w in steps.windows(3) {
            assert!((w[1].x - w[0].x).abs() <= 1 && (w[1].y - w[0].y).abs() <= 1, "gap at {w:?}");
            assert!(
                !((w[0].x == w[1].x && w[1].y == w[2].y) || (w[0].y == w[1].y && w[1].x == w[2].x)) || w[0].x == w[2].x || w[0].y == w[2].y,
                "elbow at {w:?}"
            );
        }
    }

    #[test]
    fn simplify_keeps_corners() {
        let pts = [(0.0, 0.0), (5.0, 0.1), (10.0, 0.0), (10.0, 10.0)];
        assert_eq!(simplify(&pts, 0.4), vec![(0.0, 0.0), (10.0, 0.0), (10.0, 10.0)]);
    }
}
