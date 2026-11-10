//! Spatial relief catalogue with a bounded decoded-sheet cache per worker.
use crate::packarea::overlaps;
use anyhow::{Context, Result, bail};
use std::collections::VecDeque;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use topo_core::geom::{BBox, Pt};
use topo_core::scene::{RasterSource, TintData};

type Decoder = tiff::decoder::Decoder<std::io::BufReader<std::fs::File>>;
const CACHE_SIZE: usize = 4;

#[derive(Clone)]
struct Entry {
    path: PathBuf,
    origin: Pt,
    pixel: f64,
    width: u32,
    height: u32,
}
impl Entry {
    fn bbox(&self) -> BBox {
        BBox {
            min_x: self.origin.x,
            max_y: self.origin.y,
            max_x: self.origin.x + self.width as f64 * self.pixel,
            min_y: self.origin.y - self.height as f64 * self.pixel,
        }
    }
}

#[derive(Clone)]
pub struct Relief {
    dir: PathBuf,
    entries: Option<Arc<Vec<Entry>>>,
    cache: VecDeque<(usize, Arc<TintData>)>,
}

fn decoder(path: &Path) -> Result<Decoder> {
    let file = std::fs::File::open(path).with_context(|| format!("opening {}", path.display()))?;
    Ok(Decoder::new(std::io::BufReader::new(file))?)
}

impl Relief {
    pub fn new(dir: PathBuf) -> Self {
        Self { dir, entries: None, cache: VecDeque::new() }
    }

    pub fn index(&mut self) -> Result<()> {
        if self.entries.is_some() {
            return Ok(());
        }
        let mut paths = Vec::new();
        match std::fs::read_dir(&self.dir) {
            Ok(files) => {
                for file in files {
                    let path = file?.path();
                    if path.file_name().is_some_and(|s| s.to_string_lossy().ends_with("_reliefshade.tiff")) {
                        paths.push(path);
                    }
                }
            }
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
            Err(e) => return Err(e.into()),
        }
        paths.sort();
        let mut entries = Vec::new();
        for path in paths {
            let mut dec = decoder(&path)?;
            let (width, height) = dec.dimensions()?;
            let scale = dec.get_tag_f64_vec(tiff::tags::Tag::ModelPixelScaleTag)?;
            let tie = dec.get_tag_f64_vec(tiff::tags::Tag::ModelTiepointTag)?;
            anyhow::ensure!(scale.len() >= 2 && tie.len() >= 6, "invalid relief georeferencing: {}", path.display());
            anyhow::ensure!(
                scale[0].is_finite() && scale[0] > 0.0 && scale[0] == scale[1] && tie.iter().all(|v| v.is_finite()),
                "invalid relief pixel grid: {}",
                path.display()
            );
            entries.push(Entry { path, origin: Pt::new(tie[3] - tie[0] * scale[0], tie[4] + tie[1] * scale[1]), pixel: scale[0], width, height });
        }
        self.entries = Some(Arc::new(entries));
        Ok(())
    }

    fn decoded(&mut self, i: usize, entry: &Entry) -> Result<Arc<TintData>> {
        if let Some(at) = self.cache.iter().position(|(id, _)| *id == i) {
            let hit = self.cache.remove(at).unwrap();
            let data = hit.1.clone();
            self.cache.push_back(hit);
            return Ok(data);
        }
        let tiff::decoder::DecodingResult::U8(data) = decoder(&entry.path)?.read_image()? else {
            bail!("{}: expected 8-bit samples", entry.path.display());
        };
        anyhow::ensure!(data.len() == entry.width as usize * entry.height as usize, "{}: expected a single band", entry.path.display());
        let data = Arc::new(TintData { origin: entry.origin, pixel: entry.pixel, width: entry.width, height: entry.height, data });
        if self.cache.len() == CACHE_SIZE {
            self.cache.pop_front();
        }
        self.cache.push_back((i, data.clone()));
        Ok(data)
    }
}

impl RasterSource for Relief {
    fn load(&mut self, id: &str, bbox: BBox) -> Result<Option<TintData>> {
        if id != "relief" {
            bail!("unknown raster `{id}`");
        }
        self.index()?;
        let entries = self.entries.as_ref().unwrap().clone();
        let hits: Vec<_> = entries.iter().enumerate().filter(|(_, e)| overlaps(&e.bbox(), &bbox)).collect();
        let Some((_, first)) = hits.first() else {
            return Ok(None);
        };
        // Use a world-aligned grid so adjacent tile requests sample the same pixels.
        let pixel = first.pixel;
        let origin = Pt::new((bbox.min_x / pixel).floor() * pixel, (bbox.max_y / pixel).ceil() * pixel);
        let width = ((bbox.max_x - origin.x) / pixel).ceil() as u32;
        let height = ((origin.y - bbox.min_y) / pixel).ceil() as u32;
        let len = (width as usize).checked_mul(height as usize).context("relief request too large")?;
        anyhow::ensure!(len <= 64 * 1024 * 1024, "relief request exceeds 64 million samples");
        let mut out = TintData { origin, pixel, width, height, data: vec![255; len] };
        for (i, entry) in hits {
            let source = self.decoded(i, entry)?;
            mosaic(&mut out, &source);
        }
        Ok(Some(out))
    }
}

fn mosaic(out: &mut TintData, source: &TintData) {
    for y in 0..out.height {
        let sy = ((source.origin.y - (out.origin.y - (y as f64 + 0.5) * out.pixel)) / source.pixel).floor();
        if sy < 0.0 || sy >= source.height as f64 {
            continue;
        }
        for x in 0..out.width {
            let sx = ((out.origin.x + (x as f64 + 0.5) * out.pixel - source.origin.x) / source.pixel).floor();
            if sx >= 0.0 && sx < source.width as f64 {
                out.data[(y * out.width + x) as usize] = source.data[sy as usize * source.width as usize + sx as usize];
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn raster(x: f64, width: u32, data: Vec<u8>) -> TintData {
        TintData { origin: Pt::new(x, 10.0), pixel: 10.0, width, height: 1, data }
    }
    #[test]
    fn mosaic_crosses_sheet_edge_and_leaves_missing_coverage_clear() {
        let mut out = raster(0.0, 5, vec![255; 5]);
        mosaic(&mut out, &raster(0.0, 2, vec![100, 110]));
        mosaic(&mut out, &raster(20.0, 2, vec![120, 130]));
        assert_eq!(out.data, [100, 110, 120, 130, 255]);
    }
    #[test]
    fn indexed_files_mosaic_across_names_and_evict_decoded_sheets() -> Result<()> {
        use tiff::{
            encoder::{TiffEncoder, colortype::Gray8},
            tags::Tag,
        };
        let dir = std::env::temp_dir().join(format!("topo-relief-test-{}", std::process::id()));
        std::fs::create_dir_all(&dir)?;
        for i in 0..6 {
            let file = std::fs::File::create(dir.join(format!("combined{i}pt_other_reliefshade.tiff")))?;
            let mut enc = TiffEncoder::new(file)?;
            let mut image = enc.new_image::<Gray8>(2, 1)?;
            image.encoder().write_tag(Tag::ModelPixelScaleTag, &[10.0f64, 10.0, 0.0][..])?;
            image.encoder().write_tag(Tag::ModelTiepointTag, &[0.0f64, 0.0, 0.0, i as f64 * 20.0, 10.0, 0.0][..])?;
            image.write_data(&[100 + i, 100 + i])?;
        }
        let mut relief = Relief::new(dir.clone());
        let area = BBox { min_x: 10.0, max_x: 130.0, min_y: 0.0, max_y: 10.0 };
        let result = relief.load("relief", area)?.unwrap();
        assert_eq!(result.data, [100, 101, 101, 102, 102, 103, 103, 104, 104, 105, 105, 255]);
        assert_eq!(relief.cache.len(), CACHE_SIZE);
        assert_eq!(relief.cache.front().unwrap().0, 2);
        let right = relief.load("relief", BBox { min_x: 20.0, max_x: 40.0, ..area })?.unwrap();
        assert_eq!(right.data, [101, 101]);
        assert_eq!(relief.cache.back().unwrap().0, 1);
        assert!(relief.load("relief", BBox { min_x: 200.0, max_x: 220.0, ..area })?.is_none());
        std::fs::remove_dir_all(dir)?;
        Ok(())
    }
}
