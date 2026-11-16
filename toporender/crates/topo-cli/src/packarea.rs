//! Sheet unions used to select pack tiles and measure coverage.
use crate::{Session, Target, view_for};
use anyhow::{Context, Result};
use clap::Args;
use topo_core::geom::BBox;

#[derive(Args)]
pub(crate) struct PackTarget {
    #[arg(long, required_unless_present_any = ["sheets", "all_sheets"], conflicts_with_all = ["sheets", "all_sheets"])]
    sheet: Option<String>,
    /// Comma-separated sheet codes; covers their union.
    #[arg(long, value_delimiter = ',', required_unless_present_any = ["sheet", "all_sheets"], conflicts_with_all = ["sheet", "window", "all_sheets"])]
    sheets: Vec<String>,
    /// Every sheet in the raster directory: the whole country.
    #[arg(long, conflicts_with = "window")]
    all_sheets: bool,
    /// More areas to cover, in NZTM metres: minx,miny,maxx,maxy, repeated
    /// for each area (for land no sheet covers in NZTM, such as the Chatham
    /// Islands on Topo250's Chatham sheet).
    #[arg(long, value_delimiter = ',', allow_hyphen_values = true, conflicts_with = "window")]
    extents: Vec<f64>,
    /// Window in pixels of a single --sheet: x,y,width,height.
    #[arg(long, value_delimiter = ',')]
    window: Vec<u32>,
    #[arg(long, value_delimiter = ',')]
    layers: Vec<String>,
}

impl PackTarget {
    pub fn scene_target(&self) -> Target {
        Target { sheet: self.sheet.clone().unwrap_or_default(), window: self.window.clone(), layers: self.layers.clone() }
    }

    pub fn coverage(&self, ses: &Session) -> Result<Coverage> {
        let mut codes: Vec<String> = self.sheet.iter().chain(self.sheets.iter()).cloned().collect();
        if self.all_sheets {
            codes = all_sheets(&ses.rasters)?;
        }
        let mut boxes = Vec::new();
        for code in codes {
            let target = Target { sheet: code, ..self.scene_target() };
            let (sheet, win) = ses.sheet(&target)?;
            anyhow::ensure!(win[2] > 0 && win[3] > 0, "pack window must have positive dimensions");
            let mpm = ses.style.metres_per_mm();
            boxes.push(view_for(&sheet, win, 1.0, mpm).ground_bbox(mpm));
        }
        anyhow::ensure!(self.extents.len().is_multiple_of(4), "--extents takes four numbers per area");
        boxes.extend(self.extents.chunks(4).map(|e| BBox::new(e[0], e[1], e[2], e[3])));
        Ok(Coverage(boxes))
    }
}

/// Sheet codes of every raster sheet in `dir`, e.g. BP25 or BP26ptBP27.
fn all_sheets(dir: &std::path::Path) -> Result<Vec<String>> {
    let mut codes = Vec::new();
    for entry in std::fs::read_dir(dir).with_context(|| format!("reading {}", dir.display()))? {
        let name = entry?.file_name().to_string_lossy().into_owned();
        if let Some((code, _)) = name.strip_suffix(".tif").and_then(|n| n.split_once("_GeoTif")) {
            codes.push(code.to_string());
        }
    }
    codes.sort();
    anyhow::ensure!(!codes.is_empty(), "no raster sheets in {}", dir.display());
    Ok(codes)
}

pub(crate) struct Coverage(Vec<BBox>);

pub(crate) fn overlaps(a: &BBox, b: &BBox) -> bool {
    a.min_x < b.max_x && a.max_x > b.min_x && a.min_y < b.max_y && a.max_y > b.min_y
}

impl Coverage {
    pub fn tiles(&self, grid: topo_pack::Grid) -> Result<Vec<(i32, i32)>> {
        let mut keys = std::collections::BTreeSet::new();
        for area in &self.0 {
            for (x, y) in grid.cover(area).context("a sheet needs too many tiles; use a larger --tile-size")? {
                if overlaps(area, &grid.bbox(x, y)) {
                    keys.insert((y, x));
                }
            }
        }
        Ok(keys.into_iter().map(|(y, x)| (x, y)).collect())
    }

    pub fn sheets(&self) -> usize {
        self.0.len()
    }

    /// The bounding box of every sheet.
    pub fn extent(&self) -> BBox {
        self.0.iter().fold(BBox::EMPTY, |a, b| a.union(*b))
    }

    pub fn area(&self) -> f64 {
        let mut xs: Vec<_> = self.0.iter().flat_map(|b| [b.min_x, b.max_x]).collect();
        xs.sort_by(f64::total_cmp);
        xs.dedup();
        xs.windows(2)
            .map(|x| {
                let mut ys: Vec<_> = self.0.iter().filter(|b| b.min_x < x[1] && b.max_x > x[0]).map(|b| (b.min_y, b.max_y)).collect();
                ys.sort_by(|a, b| a.0.total_cmp(&b.0));
                let (mut length, mut end) = (0.0, f64::NEG_INFINITY);
                for (lo, hi) in ys {
                    length += (hi - lo.max(end)).max(0.0);
                    end = end.max(hi);
                }
                (x[1] - x[0]) * length
            })
            .sum()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn rect(x: f64, y: f64) -> BBox {
        BBox { min_x: x, min_y: y, max_x: x + 2.0, max_y: y + 2.0 }
    }
    #[test]
    fn union_counts_overlap_once_and_excludes_gaps() {
        let c = Coverage(vec![rect(0.0, 0.0), rect(1.0, 0.0), rect(5.0, 5.0)]);
        assert_eq!(c.area(), 10.0);
        let keys = c.tiles(topo_pack::Grid { origin: topo_core::geom::Pt::new(0.0, 0.0), tile_size: 1.0 }).unwrap();
        assert_eq!(keys.len(), 10);
        assert!(!keys.contains(&(3, 0)));
        assert!(keys.contains(&(5, 5)));
    }
    #[test]
    fn duplicate_sheet_does_not_add_area() {
        assert_eq!(Coverage(vec![rect(0.0, 0.0), rect(0.0, 0.0)]).area(), 4.0);
    }
    #[test]
    fn cli_requires_one_target_and_limits_window_to_single_sheet() {
        use clap::Parser;
        assert!(crate::Cli::try_parse_from(["topo", "pack", "--sheets", "BP25,BP26,BQ25,BQ26", "-o", "x"]).is_ok());
        assert!(crate::Cli::try_parse_from(["topo", "pack", "--sheet", "BP25", "--window", "0,0,20,20", "-o", "x"]).is_ok());
        assert!(crate::Cli::try_parse_from(["topo", "pack", "--all-sheets", "-o", "x"]).is_ok());
        for args in [
            vec!["topo", "pack", "-o", "x"],
            vec!["topo", "pack", "--sheets", "BP25,BP26", "--sheet", "BP25", "-o", "x"],
            vec!["topo", "pack", "--sheets", "BP25,BP26", "--window", "0,0,20,20", "-o", "x"],
            vec!["topo", "pack", "--all-sheets", "--sheets", "BP25", "-o", "x"],
            vec!["topo", "pack", "--all-sheets", "--sheet", "BP25", "-o", "x"],
        ] {
            assert!(crate::Cli::try_parse_from(args).is_err());
        }
    }
    #[test]
    fn distant_sheets_do_not_enumerate_the_union_bounding_box() {
        let keys =
            Coverage(vec![rect(0.0, 0.0), rect(1e6, 1e6)]).tiles(topo_pack::Grid { origin: topo_core::geom::Pt::new(0.0, 0.0), tile_size: 1.0 }).unwrap();
        assert_eq!(keys.len(), 8);
    }
}
