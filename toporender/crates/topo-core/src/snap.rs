//! Labels laid along the nearest line of another table: a river's name along
//! the river. The data gives the named point; the printed map runs the name
//! along the feature through it.

use crate::expr::Expr;
use crate::geom::{Geometry, Pt, line_length};
use crate::scene::Table;
use crate::style::SnapDef;
use anyhow::Result;

/// Replace each point of `tbl` that has a line of `other` within `def.radius`
/// mm with the stretch of that line centred on the point's foot, `def.length`
/// mm long, running left to right. Points with no line near stay points.
pub fn snap(tbl: &mut Table, other: &Table, def: &SnapDef, mpm: f64) -> Result<()> {
    let filter = def.filter.as_deref().map(|f| Expr::parse(f, &other.columns)).transpose()?;
    let length = Expr::parse(&def.length, &tbl.columns)?;
    let radius = def.radius * mpm;
    let lines: Vec<&Vec<Pt>> = other
        .rows
        .iter()
        .filter(|f| filter.as_ref().is_none_or(|e| e.matches(&f.values)))
        .filter_map(|f| if let Geometry::Lines(l) = &f.geom { Some(l) } else { None })
        .flatten()
        .filter(|l| l.len() >= 2)
        .collect();
    for row in &mut tbl.rows {
        let Geometry::Points(pts) = &row.geom else { continue };
        let [p] = pts.as_slice() else { continue };
        let Some((line, at)) = lines
            .iter()
            .filter_map(|l| foot(*p, l).filter(|(d, _)| *d <= radius).map(|(d, at)| (d, l, at)))
            .min_by(|a, b| a.0.total_cmp(&b.0))
            .map(|(_, l, at)| (l, at))
        else {
            continue;
        };
        let want = length.eval(&row.values).as_f64().unwrap_or(0.0) * mpm;
        let total = line_length(line);
        let start = (at - want / 2.0).clamp(0.0, (total - want).max(0.0));
        let mut part = stretch(line, start, start + want);
        if part.first().zip(part.last()).is_some_and(|(a, b)| a.x > b.x) {
            part.reverse();
        }
        if part.len() >= 2 {
            row.geom = Geometry::Lines(vec![part]);
        }
    }
    Ok(())
}

/// Distance from `p` to `line` and how far along the line its foot is.
fn foot(p: Pt, line: &[Pt]) -> Option<(f64, f64)> {
    let mut best: Option<(f64, f64)> = None;
    let mut along = 0.0;
    for w in line.windows(2) {
        let (a, b) = (w[0], w[1]);
        let len = a.dist(b);
        let t = if len > 0.0 { (((p.x - a.x) * (b.x - a.x) + (p.y - a.y) * (b.y - a.y)) / (len * len)).clamp(0.0, 1.0) } else { 0.0 };
        let d = p.dist(a.lerp(b, t));
        if best.is_none_or(|(bd, _)| d < bd) {
            best = Some((d, along + t * len));
        }
        along += len;
    }
    best
}

/// The part of `line` from `from` to `to` metres along it.
fn stretch(line: &[Pt], from: f64, to: f64) -> Vec<Pt> {
    let mut out = Vec::new();
    let mut along = 0.0;
    for w in line.windows(2) {
        let len = w[0].dist(w[1]);
        let (s, e) = (along, along + len);
        if e >= from && s <= to && len > 0.0 {
            if out.is_empty() {
                out.push(w[0].lerp(w[1], ((from - s) / len).clamp(0.0, 1.0)));
            }
            out.push(w[0].lerp(w[1], ((to - s) / len).clamp(0.0, 1.0)));
        }
        along = e;
    }
    out.dedup();
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::expr::Value;
    use crate::scene::Feature;

    #[test]
    fn a_name_runs_along_its_river_left_to_right() {
        let river = Feature { geom: Geometry::Lines(vec![vec![Pt::new(100.0, 0.0), Pt::new(0.0, 0.0)]]), values: vec![] };
        let other = Table { columns: vec![], rows: vec![river] };
        let near = Feature { geom: Geometry::Points(vec![Pt::new(50.0, 3.0)]), values: vec![Value::Num(20.0)] };
        let far = Feature { geom: Geometry::Points(vec![Pt::new(50.0, 90.0)]), values: vec![Value::Num(20.0)] };
        let mut tbl = Table { columns: vec!["len".into()], rows: vec![near, far] };
        let def = SnapDef { source: "x.y".into(), filter: None, radius: 5.0, length: "len".into() };
        snap(&mut tbl, &other, &def, 1.0).unwrap();
        assert_eq!(tbl.rows[0].geom, Geometry::Lines(vec![vec![Pt::new(40.0, 0.0), Pt::new(60.0, 0.0)]]));
        assert!(matches!(tbl.rows[1].geom, Geometry::Points(_)));
    }
}
