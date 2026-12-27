//! The LINZ data and watch style of one level, ready to draw any window.

use crate::contours::{Contours, Vectors};
use anyhow::Result;
use clap::Args;
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use topo_core::build::{Inputs, build_scene};
use topo_core::geom::BBox;
use topo_core::style::{Style, SymbolDef};
use topo_gpkg::GpkgSource;
use topo_relief::Relief;
use topo_watch::labels::{self, Label};
use topo_watch::raster::Canvas;

#[derive(Args, Clone)]
pub struct Dirs {
    /// Directory of the watch style: common.yaml, close.yaml and one file per level.
    #[arg(long, global = true, default_value = "style/watch")]
    style: PathBuf,
    /// Bushline's data sources. Default: ~/.local/share/bushline/sources.
    #[arg(long, global = true)]
    sources: Option<PathBuf>,
}

impl Dirs {
    pub fn sources(&self) -> PathBuf {
        self.sources.clone().unwrap_or_else(|| PathBuf::from(std::env::var("HOME").unwrap_or_default()).join(".local/share/bushline/sources"))
    }
}

/// Metres along a side of the most relief that is read at once.
const MOST_RELIEF: f64 = 75_000.0;

/// Pixels drawn round a window and thrown away, so that shade is smoothed across its edges.
pub const MARGIN: i32 = 24;

pub struct Source {
    style: Style,
    vectors: Vectors,
    relief: Relief,
    metres_per_px: f64,
}

impl Source {
    pub fn open(dirs: &Dirs, level: u32, contours: Option<Arc<Contours>>) -> Result<Source> {
        let own = format!("{level}m.yaml");
        let files: &[&str] = if level <= 64 { &["common.yaml", "close.yaml", &own] } else { &["common.yaml", &own] };
        let style = Style::load_files(&files.iter().map(|f| dirs.style.join(f)).collect::<Vec<_>>())?;
        let sources = dirs.sources();
        Ok(Source {
            vectors: Vectors { files: GpkgSource::new(&sources.join("topo-vector/work"), &style.databases), contours },
            relief: Relief::new(sources.join("topo-relief")),
            metres_per_px: style.metres_per_mm(),
            style,
        })
    }

    pub fn labels(&mut self, places: Option<&Path>) -> Result<Vec<Label>> {
        labels::candidates(&mut self.vectors.files, places)
    }

    pub fn contours(&mut self, area: BBox) -> Result<Contours> {
        Contours::load(&mut self.vectors.files, area)
    }

    /// Draws `w` by `h` pixels from pixel (`gx`, `gy`) of the level's national grid.
    pub fn draw(&mut self, gx: i64, gy: i64, w: i32, h: i32) -> Result<Canvas> {
        let most = (MOST_RELIEF / self.metres_per_px) as i32;
        if w.max(h) <= most {
            return self.part(gx, gy, w, h);
        }
        let step = most - 2 * MARGIN;
        let mut whole = Canvas::new(gx, gy, w, h);
        for y in (0..h).step_by(step as usize) {
            for x in (0..w).step_by(step as usize) {
                let (wide, high) = (step.min(w - x), step.min(h - y));
                let part = self.part(gx + (x - MARGIN) as i64, gy + (y - MARGIN) as i64, wide + 2 * MARGIN, high + 2 * MARGIN)?;
                for r in 0..high {
                    let from = ((r + MARGIN) * part.w + MARGIN) as usize;
                    whole.px[((y + r) * w + x) as usize..][..wide as usize].copy_from_slice(&part.px[from..][..wide as usize]);
                }
            }
        }
        Ok(whole)
    }

    fn part(&mut self, gx: i64, gy: i64, w: i32, h: i32) -> Result<Canvas> {
        let m = self.metres_per_px;
        let bbox = BBox::new(gx as f64 * m, -(gy as f64 + h as f64) * m, (gx as f64 + w as f64) * m, -(gy as f64) * m);
        let svg = |_: &SymbolDef| anyhow::bail!("watch styles draw their symbols inline");
        let fonts = BTreeMap::new();
        let scene = build_scene(&self.style, bbox, Inputs { source: &mut self.vectors, rasters: &mut self.relief, svg: &svg, fonts: &fonts, only: None })?;
        let mut c = Canvas::new(gx, gy, w, h);
        c.draw(&scene, m);
        Ok(c)
    }
}
