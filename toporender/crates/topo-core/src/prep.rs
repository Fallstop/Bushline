//! Feature preparation before styling: joining attributes from a neighbouring
//! table, stretching very short lines to a printable length, and turning
//! lines and points into mask shapes.

use crate::clip::Mask;
use crate::expr::{Expr, Value};
use crate::geom::{Geometry, Pt, line_length, point_at};
use crate::scene::Table;
use crate::style::JoinDef;
use anyhow::{Result, anyhow};

/// Lengthen `line` about its middle until it is `min` metres long.
pub fn extend_min(line: &[Pt], min: f64) -> Vec<Pt> {
    let len = line_length(line);
    if line.len() < 2 || len >= min || len <= 0.0 {
        return line.to_vec();
    }
    let grow = (min - len) / 2.0;
    let push = |from: Pt, to: Pt| {
        let d = from.dist(to).max(1e-9);
        Pt::new(to.x + (to.x - from.x) / d * grow, to.y + (to.y - from.y) / d * grow)
    };
    let n = line.len();
    let mut out = line.to_vec();
    out[0] = push(line[1], line[0]);
    out[n - 1] = push(line[n - 2], line[n - 1]);
    out
}

/// The same for every line of `tbl`.
pub fn extend_all(tbl: &mut Table, min: f64) {
    for f in &mut tbl.rows {
        if let Geometry::Lines(lines) = &mut f.geom {
            lines.iter_mut().for_each(|l| *l = extend_min(l, min));
        }
    }
}

/// A band of half-width `r` along `line`: a box per segment and a disc at each
/// interior vertex, so cutting with all of them removes the whole band.
pub fn band(line: &[Pt], r: f64, out: &mut Vec<Mask>) {
    for w in line.windows(2) {
        let d = w[0].dist(w[1]);
        if d <= 0.0 {
            continue;
        }
        let (nx, ny) = (-(w[1].y - w[0].y) / d * r, (w[1].x - w[0].x) / d * r);
        out.push(Mask::new(vec![vec![
            Pt::new(w[0].x + nx, w[0].y + ny),
            Pt::new(w[1].x + nx, w[1].y + ny),
            Pt::new(w[1].x - nx, w[1].y - ny),
            Pt::new(w[0].x - nx, w[0].y - ny),
        ]]));
    }
    for p in line.iter().take(line.len().saturating_sub(1)).skip(1) {
        out.push(disc(*p, r));
    }
}

pub fn disc(p: Pt, r: f64) -> Mask {
    let ring = (0..16).map(|i| (i as f64 / 16.0 * std::f64::consts::TAU).sin_cos()).map(|(s, c)| Pt::new(p.x + c * r, p.y + s * r)).collect();
    Mask::new(vec![ring])
}

fn anchor(g: &Geometry) -> Option<Pt> {
    match g {
        Geometry::Points(p) => p.first().copied(),
        Geometry::Lines(l) => l.first().and_then(|l| point_at(l, line_length(l) / 2.0).map(|t| t.0).or(l.first().copied())),
        Geometry::Polygons(p) => p.first().and_then(|r| r.first()).and_then(|r| r.first()).copied(),
    }
}

fn seg_dist(p: Pt, a: Pt, b: Pt) -> f64 {
    let (dx, dy) = (b.x - a.x, b.y - a.y);
    let len2 = dx * dx + dy * dy;
    let t = if len2 > 0.0 { (((p.x - a.x) * dx + (p.y - a.y) * dy) / len2).clamp(0.0, 1.0) } else { 0.0 };
    p.dist(Pt::new(a.x + dx * t, a.y + dy * t))
}

fn distance(p: Pt, g: &Geometry) -> f64 {
    let along = |l: &[Pt]| l.windows(2).map(|w| seg_dist(p, w[0], w[1])).fold(f64::INFINITY, f64::min);
    match g {
        Geometry::Points(pts) => pts.iter().map(|q| p.dist(*q)).fold(f64::INFINITY, f64::min),
        Geometry::Lines(l) => l.iter().map(|l| along(l)).fold(f64::INFINITY, f64::min),
        Geometry::Polygons(polys) => {
            if polys.iter().any(|rings| Mask::new(rings.clone()).contains(p)) {
                return 0.0;
            }
            polys.iter().flatten().map(|r| along(r)).fold(f64::INFINITY, f64::min)
        }
    }
}

/// Add `def.columns` of the nearest `other` feature (within `def.radius` mm of
/// this feature's middle) to every row of `tbl`, as `<prefix><column>`.
pub fn join(tbl: &mut Table, other: &Table, def: &JoinDef, mpm: f64) -> Result<()> {
    let filter = def.filter.as_deref().map(|f| Expr::parse(f, &other.columns)).transpose()?;
    let cols: Vec<usize> = def
        .columns
        .iter()
        .map(|c| other.columns.iter().position(|o| o == c).ok_or_else(|| anyhow!("join: `{}` has no column `{c}`", def.source)))
        .collect::<Result<_>>()?;
    let candidates: Vec<_> =
        other.rows.iter().filter(|f| filter.as_ref().is_none_or(|e| e.matches(&f.values))).map(|f| (f.geom.bbox().grow(def.radius * mpm), f)).collect();
    tbl.columns.extend(def.columns.iter().map(|c| format!("{}{c}", def.prefix)));
    for row in &mut tbl.rows {
        let best = anchor(&row.geom).and_then(|p| {
            candidates
                .iter()
                .filter(|(b, _)| p.x >= b.min_x && p.x <= b.max_x && p.y >= b.min_y && p.y <= b.max_y)
                .map(|(_, f)| (distance(p, &f.geom), f))
                .filter(|(d, _)| *d <= def.radius * mpm)
                .min_by(|a, b| a.0.total_cmp(&b.0))
        });
        row.values.extend(cols.iter().map(|c| best.map_or(Value::Null, |(_, f)| f.values[*c].clone())));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn short_lines_stretch_about_their_middle() {
        let l = extend_min(&[Pt::new(10.0, 0.0), Pt::new(20.0, 0.0)], 50.0);
        assert_eq!(l, vec![Pt::new(-10.0, 0.0), Pt::new(40.0, 0.0)]);
    }
}
