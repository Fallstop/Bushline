//! Sheet unions used to select pack tiles and measure coverage.
use crate::{Session, Target, view_for};
use anyhow::{Context, Result};
use clap::Args;
use topo_core::geom::BBox;

#[derive(Args)]
pub(crate) struct PackTarget {
    #[arg(long, required_unless_present = "sheets", conflicts_with = "sheets")]
    sheet: Option<String>,
    /// Comma-separated sheet codes; covers their union.
    #[arg(long, value_delimiter = ',', required_unless_present = "sheet", conflicts_with_all = ["sheet", "window"])]
    sheets: Vec<String>,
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
        let codes: Vec<_> = self.sheet.iter().chain(self.sheets.iter()).collect();
        let mut boxes = Vec::new();
        for code in codes {
            let target = Target { sheet: code.clone(), ..self.scene_target() };
            let (sheet, win) = ses.sheet(&target)?;
            anyhow::ensure!(win[2] > 0 && win[3] > 0, "pack window must have positive dimensions");
            let mpm = ses.style.metres_per_mm();
            boxes.push(view_for(&sheet, win, 1.0, mpm).ground_bbox(mpm));
        }
        Ok(Coverage(boxes))
    }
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
        for args in [
            vec!["topo", "pack", "-o", "x"],
            vec!["topo", "pack", "--sheets", "BP25,BP26", "--sheet", "BP25", "-o", "x"],
            vec!["topo", "pack", "--sheets", "BP25,BP26", "--window", "0,0,20,20", "-o", "x"],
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
