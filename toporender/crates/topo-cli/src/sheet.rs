//! Reads LINZ Topo50 GeoTIFF sheets (uncompressed RGB strips) window by window,
//! without pulling the whole 145 MB file into memory.

use anyhow::{Context, Result, anyhow, bail};
use std::fs::File;
use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use topo_core::geom::Pt;

pub struct Sheet {
    pub path: PathBuf,
    pub width: u32,
    pub height: u32,
    /// Ground metres per pixel.
    pub pixel: f64,
    /// NZTM position of the top-left corner of pixel (0, 0).
    pub origin: Pt,
    /// Edition text LINZ embeds, e.g. "Edition 1.05 Published 2024 ...".
    pub edition: String,
    strip_offsets: Vec<u64>,
    rows_per_strip: u32,
}

pub fn find(dir: &Path, code: &str) -> Result<PathBuf> {
    let prefix = format!("{code}_GeoTif");
    let part = format!("{code}pt");
    let mut hits: Vec<PathBuf> = std::fs::read_dir(dir)
        .with_context(|| format!("reading {}", dir.display()))?
        .filter_map(|e| e.ok().map(|e| e.path()))
        .filter(|p| {
            p.extension().is_some_and(|x| x == "tif")
                && p.file_name().is_some_and(|n| {
                    let name = n.to_string_lossy();
                    name.starts_with(&prefix) || (name.starts_with(&part) && name.contains("_GeoTif"))
                })
        })
        .collect();
    hits.sort_by_key(|p| (p.file_name().is_some_and(|n| n.to_string_lossy().starts_with(&prefix)), p.clone()));
    hits.pop().ok_or_else(|| anyhow!("no GeoTIFF for sheet {code} in {}", dir.display()))
}

impl Sheet {
    pub fn open(path: &Path) -> Result<Sheet> {
        let mut f = File::open(path).with_context(|| format!("opening {}", path.display()))?;
        let mut head = [0u8; 8];
        f.read_exact(&mut head)?;
        if &head[0..4] != b"II*\0" {
            bail!("{}: expected a little-endian classic TIFF", path.display());
        }
        f.seek(SeekFrom::Start(u32::from_le_bytes(head[4..8].try_into()?) as u64))?;
        let mut n = [0u8; 2];
        f.read_exact(&mut n)?;
        let mut dir = vec![0u8; u16::from_le_bytes(n) as usize * 12];
        f.read_exact(&mut dir)?;
        let (mut width, mut height, mut rows_per_strip, mut compression, mut spp) = (0, 0, 0, 1, 0);
        let (mut strip_offsets, mut scale, mut tie, mut ascii) = (Vec::new(), Vec::new(), Vec::new(), String::new());
        for e in dir.chunks(12) {
            let tag = u16::from_le_bytes([e[0], e[1]]);
            let typ = u16::from_le_bytes([e[2], e[3]]);
            let count = u32::from_le_bytes(e[4..8].try_into()?) as usize;
            let size = match typ {
                1 | 2 => 1,
                3 => 2,
                4 => 4,
                12 => 8,
                _ => 0,
            };
            // Values that fit in four bytes are stored inline, otherwise at an offset.
            let data = if size * count <= 4 {
                e[8..8 + size * count].to_vec()
            } else {
                let mut buf = vec![0u8; size * count];
                let back = f.stream_position()?;
                f.seek(SeekFrom::Start(u32::from_le_bytes(e[8..12].try_into()?) as u64))?;
                f.read_exact(&mut buf)?;
                f.seek(SeekFrom::Start(back))?;
                buf
            };
            let ints = || -> Vec<u64> {
                data.chunks(size.max(1))
                    .map(|c| if size == 2 { u16::from_le_bytes([c[0], c[1]]) as u64 } else { u32::from_le_bytes([c[0], c[1], c[2], c[3]]) as u64 })
                    .collect()
            };
            let doubles = || -> Vec<f64> { data.chunks(8).map(|c| f64::from_le_bytes(c.try_into().unwrap())).collect() };
            match tag {
                256 => width = ints()[0] as u32,
                257 => height = ints()[0] as u32,
                259 => compression = ints()[0],
                273 => strip_offsets = ints(),
                277 => spp = ints()[0],
                278 => rows_per_strip = ints()[0] as u32,
                33550 => scale = doubles(),
                33922 => tie = doubles(),
                34737 => ascii = String::from_utf8_lossy(&data).into_owned(),
                _ => {}
            }
        }
        if compression != 1 || spp != 3 || scale.len() < 2 || tie.len() < 6 || rows_per_strip == 0 {
            bail!("{}: unsupported TIFF layout (compression {compression}, {spp} samples)", path.display());
        }
        // The tiepoint maps raster (i, j) to ground; step back to the (0, 0) corner.
        let origin = Pt::new(tie[3] - tie[0] * scale[0], tie[4] + tie[1] * scale[1]);
        let edition = ascii.split('|').next().unwrap_or("").trim().to_string();
        Ok(Sheet { path: path.to_path_buf(), width, height, pixel: scale[0], origin, edition, strip_offsets, rows_per_strip })
    }

    /// RGB bytes of the window, row-major.
    pub fn read_rgb(&self, x: u32, y: u32, w: u32, h: u32) -> Result<Vec<u8>> {
        if x + w > self.width || y + h > self.height {
            bail!("window {x},{y} {w}x{h} is outside the {}x{} sheet", self.width, self.height);
        }
        let mut f = File::open(&self.path)?;
        let mut out = vec![0u8; w as usize * h as usize * 3];
        for row in 0..h {
            let r = y + row;
            let strip = self.strip_offsets[(r / self.rows_per_strip) as usize];
            let at = strip + ((r % self.rows_per_strip) as u64 * self.width as u64 + x as u64) * 3;
            f.seek(SeekFrom::Start(at))?;
            let o = row as usize * w as usize * 3;
            f.read_exact(&mut out[o..o + w as usize * 3])?;
        }
        Ok(out)
    }
}
