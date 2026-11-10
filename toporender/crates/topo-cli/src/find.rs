//! Locates examples of a feature class on the published sheets, newest
//! editions first, so a style rule can be checked against real artwork.

use crate::sheet::{self, Sheet};
use anyhow::Result;
use std::path::Path;
use topo_core::expr::Expr;
use topo_core::geom::{BBox, Geometry, Pt};
use topo_core::scene::FeatureSource;

const NZ: BBox = BBox { min_x: 0.0, min_y: 0.0, max_x: 1.0e7, max_y: 1.0e7 };

pub struct Hit {
    pub sheet: String,
    pub year: u32,
    pub window: [u32; 4],
    pub at: Pt,
}

fn year(edition: &str) -> u32 {
    edition.split("Published ").nth(1).and_then(|s| s.get(0..4)).and_then(|y| y.parse().ok()).unwrap_or(0)
}

pub fn find(source: &mut dyn FeatureSource, rasters: &Path, table: &str, filter: Option<&str>, size: [u32; 2], limit: usize) -> Result<Vec<Hit>> {
    let (db, name) = table.split_once('.').ok_or_else(|| anyhow::anyhow!("source must be `db.table`"))?;
    let tbl = source.query(db, name, NZ)?;
    let filter = filter.map(|f| Expr::parse(f, &tbl.columns)).transpose()?;
    let points: Vec<Pt> = tbl
        .rows
        .iter()
        .filter(|f| filter.as_ref().is_none_or(|e| e.matches(&f.values)))
        .filter_map(|f| match &f.geom {
            Geometry::Points(p) => p.first().copied(),
            Geometry::Lines(l) => l.first().and_then(|l| l.get(l.len() / 2)).copied(),
            Geometry::Polygons(p) => {
                p.first().and_then(|r| r.first()).map(|r| BBox::of(r.iter().copied())).map(|b| Pt::new((b.min_x + b.max_x) / 2.0, (b.min_y + b.max_y) / 2.0))
            }
        })
        .collect();
    eprintln!("{} matching features", points.len());
    let sheets = source.query("product", "nztopo50_map_sheet", NZ)?;
    let code_col = sheets.columns.iter().position(|c| c == "sheet_code").ok_or_else(|| anyhow::anyhow!("sheet index has no sheet_code"))?;
    let mut index: Vec<(BBox, Sheet)> = Vec::new();
    for s in &sheets.rows {
        let Some(code) = s.values[code_col].as_str() else { continue };
        let Ok(path) = sheet::find(rasters, &code.replace(['/', ','], "")) else { continue };
        index.push((s.geom.bbox(), Sheet::open(&path)?));
    }
    // Newest editions first: they agree best with current vector data.
    index.sort_by_key(|(_, s)| std::cmp::Reverse(year(&s.edition)));
    let mut hits = Vec::new();
    let mut per_sheet = std::collections::BTreeMap::<String, usize>::new();
    'sheets: for (bbox, s) in &index {
        let code = s.path.file_name().unwrap().to_string_lossy().split("_GeoTif").next().unwrap().to_string();
        for p in points.iter().filter(|p| p.x >= bbox.min_x && p.x <= bbox.max_x && p.y >= bbox.min_y && p.y <= bbox.max_y) {
            // Spread examples over sheets rather than taking them all from one.
            let n = per_sheet.entry(code.clone()).or_default();
            if *n >= 2 {
                continue 'sheets;
            }
            *n += 1;
            let (px, py) = ((p.x - s.origin.x) / s.pixel, (s.origin.y - p.y) / s.pixel);
            let x = (px - size[0] as f64 / 2.0).clamp(0.0, (s.width - size[0]) as f64) as u32;
            let y = (py - size[1] as f64 / 2.0).clamp(0.0, (s.height - size[1]) as f64) as u32;
            hits.push(Hit { sheet: code.clone(), year: year(&s.edition), window: [x, y, size[0], size[1]], at: *p });
            if hits.len() >= limit {
                break 'sheets;
            }
        }
    }
    Ok(hits)
}
