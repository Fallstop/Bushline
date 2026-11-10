//! Mask shapes for `cut` and `within`: polygons, boxes at points, and bands
//! and discs buffered from lines and points.

use crate::clip::Mask;
use crate::expr::Expr;
use crate::geom::{BBox, Geometry, Pt};
use crate::prep;
use crate::scene::FeatureSource;
use crate::style::MaskDef;
use anyhow::{Result, anyhow};

pub(crate) fn split_source(source: &str) -> Result<(&str, &str)> {
    source.split_once('.').ok_or_else(|| anyhow!("source `{source}` must be `db.table`"))
}

/// Resolve mask definitions to polygons in ground coordinates.
pub(crate) fn masks(defs: &[MaskDef], source: &mut dyn FeatureSource, query: BBox, mpm: f64) -> Result<Vec<Mask>> {
    let mut out = Vec::new();
    for def in defs {
        let (db, table) = split_source(&def.source)?;
        let tbl = source.query(db, table, query)?;
        let filter = def.filter.as_deref().map(|f| Expr::parse(f, &tbl.columns)).transpose()?;
        let rect = match &def.rect {
            Some(r) => Some((Expr::parse(&r.width, &tbl.columns)?, r.height, r.angle.as_deref().map(|a| Expr::parse(a, &tbl.columns)).transpose()?)),
            None => None,
        };
        for f in tbl.rows.iter().filter(|f| filter.as_ref().is_none_or(|e| e.matches(&f.values))) {
            match (&f.geom, &rect) {
                (Geometry::Polygons(polys), _) => out.extend(polys.iter().map(|p| Mask::new(p.clone()))),
                (Geometry::Lines(lines), _) => {
                    let Some(r) = def.buffer else { continue };
                    for l in lines {
                        prep::band(&prep::extend_min(l, def.min_length * mpm), r * mpm, &mut out);
                    }
                }
                (Geometry::Points(pts), None) => {
                    let Some(r) = def.buffer else { continue };
                    out.extend(pts.iter().map(|p| prep::disc(*p, r * mpm)));
                }
                (Geometry::Points(pts), Some((width, height, angle))) => {
                    let w = width.eval(&f.values).as_f64().unwrap_or(0.0) / 2.0 * mpm;
                    let h = height / 2.0 * mpm;
                    let deg = angle.as_ref().and_then(|a| a.eval(&f.values).as_f64()).unwrap_or(0.0);
                    let (s, c) = deg.to_radians().sin_cos();
                    for p in pts {
                        // Clockwise on paper is clockwise on the ground seen from above.
                        let corner = |x: f64, y: f64| Pt::new(p.x + x * c + y * s, p.y - x * s + y * c);
                        out.push(Mask::new(vec![vec![corner(-w, -h), corner(w, -h), corner(w, h), corner(-w, h)]]));
                    }
                }
            }
        }
    }
    Ok(out)
}
