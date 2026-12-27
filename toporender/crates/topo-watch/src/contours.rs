//! LINZ stores each contour level as shapes that run half the length of an
//! island, so every window drawn would read most of the file again. This reads
//! them once, in pieces, for every thread.

use anyhow::{Result, ensure};
use std::collections::HashMap;
use std::sync::Arc;
use topo_core::expr::Value;
use topo_core::geom::{BBox, Geometry, Pt};
use topo_core::scene::{Feature, FeatureSource, Table};
use topo_gpkg::GpkgSource;
use topo_watch::line::simplify;

const CELL: f64 = 8000.0;
/// Finer than the finest level can show.
const TOLERANCE: f64 = 1.0;
/// A long line is held in pieces of this many points, so that a window takes only what is near.
const PIECE: usize = 256;

pub struct Contours {
    columns: Vec<String>,
    values: Vec<Vec<Value>>,
    /// Box, row in `values`, points.
    pieces: Vec<(BBox, u32, Vec<Pt>)>,
    cells: HashMap<(i64, i64), Vec<u32>>,
}

fn cells(b: &BBox) -> impl Iterator<Item = (i64, i64)> {
    let c = |v: f64| (v / CELL).floor() as i64;
    let (x0, x1, y0, y1) = (c(b.min_x), c(b.max_x), c(b.min_y), c(b.max_y));
    (x0..=x1).flat_map(move |x| (y0..=y1).map(move |y| (x, y)))
}

impl Contours {
    pub fn load(source: &mut GpkgSource, area: BBox) -> Result<Contours> {
        let t = source.query("contour", "contour", area)?;
        let mut out = Contours { columns: t.columns, values: Vec::new(), pieces: Vec::new(), cells: HashMap::new() };
        for f in t.rows {
            let Geometry::Lines(lines) = f.geom else { continue };
            let row = out.values.len() as u32;
            out.values.push(f.values);
            for l in lines.iter().filter(|l| BBox::of(l.iter().copied()).intersects(&area)) {
                let pts: Vec<(f64, f64)> = l.iter().map(|p| (p.x, p.y)).collect();
                let pts: Vec<Pt> = simplify(&pts, TOLERANCE).into_iter().map(|(x, y)| Pt::new(x, y)).collect();
                // Each piece starts on the last one's end, so the line has no gap.
                let mut from = 0;
                while from + 1 < pts.len() {
                    let to = (from + PIECE).min(pts.len() - 1);
                    let piece = pts[from..=to].to_vec();
                    let b = BBox::of(piece.iter().copied());
                    for c in cells(&b) {
                        out.cells.entry(c).or_default().push(out.pieces.len() as u32);
                    }
                    out.pieces.push((b, row, piece));
                    from = to;
                }
            }
        }
        Ok(out)
    }

    fn query(&self, area: &BBox) -> Table {
        let mut hits: Vec<u32> =
            cells(area).filter_map(|c| self.cells.get(&c)).flatten().copied().filter(|i| self.pieces[*i as usize].0.intersects(area)).collect();
        hits.sort_unstable();
        hits.dedup();
        let feature = |i: u32| {
            let (_, row, pts) = &self.pieces[i as usize];
            Feature { geom: Geometry::Lines(vec![pts.clone()]), values: self.values[*row as usize].clone() }
        };
        Table { columns: self.columns.clone(), rows: hits.into_iter().map(feature).collect() }
    }
}

/// The GeoPackages, with contours from memory when they have been loaded.
pub struct Vectors {
    pub files: GpkgSource,
    pub contours: Option<Arc<Contours>>,
}

impl FeatureSource for Vectors {
    fn query(&mut self, db: &str, table: &str, area: BBox) -> Result<Table> {
        match &self.contours {
            Some(c) if db == "contour" => {
                ensure!(table == "contour", "only contours are held in memory");
                Ok(c.query(&area))
            }
            _ => self.files.query(db, table, area),
        }
    }
}
