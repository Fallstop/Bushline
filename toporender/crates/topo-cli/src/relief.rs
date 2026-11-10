//! LINZ's per-sheet Topo50 relief shade rasters (10 m, single band).

use anyhow::{Context, Result, bail};
use std::path::PathBuf;
use topo_core::geom::{BBox, Pt};
use topo_core::scene::{RasterSource, TintData};

pub struct Relief {
    dir: PathBuf,
    /// Each sheet has its own relief; they differ slightly where sheets overlap.
    pub sheet: Option<String>,
}

impl Relief {
    pub fn new(dir: PathBuf) -> Self {
        Self { dir, sheet: None }
    }
}

impl RasterSource for Relief {
    fn load(&mut self, id: &str, _bbox: BBox) -> Result<Option<TintData>> {
        if id != "relief" {
            bail!("unknown raster `{id}`");
        }
        let Some(sheet) = &self.sheet else { return Ok(None) };
        // Part sheets ("BA36ptBA35") have relief files named up to the "pt".
        let short = sheet.find("pt").map_or(sheet.as_str(), |i| &sheet[..i + 2]);
        let Some(path) = [sheet.as_str(), short].iter().map(|n| self.dir.join(format!("{n}_reliefshade.tiff"))).find(|p| p.exists()) else { return Ok(None) };
        let file = std::fs::File::open(&path).with_context(|| format!("opening {}", path.display()))?;
        let mut dec = tiff::decoder::Decoder::new(std::io::BufReader::new(file))?;
        let (w, h) = dec.dimensions()?;
        let scale = dec.get_tag_f64_vec(tiff::tags::Tag::ModelPixelScaleTag)?;
        let tie = dec.get_tag_f64_vec(tiff::tags::Tag::ModelTiepointTag)?;
        let tiff::decoder::DecodingResult::U8(data) = dec.read_image()? else { bail!("{}: expected 8-bit samples", path.display()) };
        if data.len() != w as usize * h as usize {
            bail!("{}: expected a single band", path.display());
        }
        Ok(Some(TintData { origin: Pt::new(tie[3] - tie[0] * scale[0], tie[4] + tie[1] * scale[1]), pixel: scale[0], width: w, height: h, data }))
    }
}
