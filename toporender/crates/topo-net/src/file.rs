//! The file's header: the lattice, where the data came from, and the tile index.

use crate::Q;
use crate::wire::Reader;
use anyhow::{Result, bail};
use std::collections::HashMap;
use topo_core::geom::Pt;

pub(crate) const MAGIC: &[u8; 8] = b"TOPONETW";
pub(crate) const VERSION: u64 = 1;
/// Bytes of a file needed to learn the header's length: the magic and a u32.
pub const PREFIX: usize = 12;
/// Largest tile block accepted once decompressed.
pub(crate) const MAX_BLOCK: u64 = 64 << 20;

/// The national lattice and the square tiles laid over it, both anchored at the
/// NZTM origin.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Grid {
    /// Metres per lattice step.
    pub quantum: f64,
    /// Tile edge in lattice steps.
    pub tile: i32,
}

impl Grid {
    pub fn q(&self, p: Pt) -> Q {
        ((p.x / self.quantum).round() as i32, (p.y / self.quantum).round() as i32)
    }
    pub fn p(&self, q: Q) -> Pt {
        Pt::new(f64::from(q.0) * self.quantum, f64::from(q.1) * self.quantum)
    }
    pub fn key(&self, q: Q) -> (i32, i32) {
        (q.0.div_euclid(self.tile), q.1.div_euclid(self.tile))
    }
    pub fn origin(&self, key: (i32, i32)) -> Q {
        (key.0 * self.tile, key.1 * self.tile)
    }
    /// Position along a Z-order curve through the tile, which keeps junctions
    /// that are close on the ground close in the file.
    pub fn morton(&self, q: Q) -> u64 {
        let spread = |v: i32| {
            let mut v = v.rem_euclid(self.tile) as u64;
            v = (v | (v << 16)) & 0x0000_ffff_0000_ffff;
            v = (v | (v << 8)) & 0x00ff_00ff_00ff_00ff;
            v = (v | (v << 4)) & 0x0f0f_0f0f_0f0f_0f0f;
            v = (v | (v << 2)) & 0x3333_3333_3333_3333;
            (v | (v << 1)) & 0x5555_5555_5555_5555
        };
        spread(q.0) | (spread(q.1) << 1)
    }
}

/// Inverse of `Grid::morton`, relative to the tile's origin.
pub(crate) fn unmorton(m: u64) -> (i32, i32) {
    let squeeze = |mut v: u64| {
        v &= 0x5555_5555_5555_5555;
        v = (v | (v >> 1)) & 0x3333_3333_3333_3333;
        v = (v | (v >> 2)) & 0x0f0f_0f0f_0f0f_0f0f;
        v = (v | (v >> 4)) & 0x00ff_00ff_00ff_00ff;
        v = (v | (v >> 8)) & 0x0000_ffff_0000_ffff;
        (v | (v >> 16)) as u32 as i32
    };
    (squeeze(m), squeeze(m >> 1))
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct TileEntry {
    pub key: (i32, i32),
    /// Byte range of the tile's block in the file.
    pub offset: u64,
    pub len: u64,
}

#[derive(Clone, Debug)]
pub struct Header {
    pub grid: Grid,
    /// What the data is as of: a date, or empty. Never the time of the build,
    /// so the same data makes the same file.
    pub built: String,
    /// One attribution line per source.
    pub sources: Vec<String>,
    pub tiles: Vec<TileEntry>,
    index: HashMap<(i32, i32), u32>,
}

impl Header {
    pub(crate) fn new(grid: Grid, built: String, sources: Vec<String>, tiles: Vec<TileEntry>) -> Header {
        let index = tiles.iter().enumerate().map(|(i, t)| (t.key, i as u32)).collect();
        Header { grid, built, sources, tiles, index }
    }
    pub fn tile_at(&self, key: (i32, i32)) -> Option<u32> {
        self.index.get(&key).copied()
    }
    /// Tiles that exist and touch the box, in lattice steps.
    pub fn tiles_in(&self, min: Q, max: Q) -> Vec<u32> {
        let (a, b) = (self.grid.key(min), self.grid.key(max));
        let mut out = Vec::new();
        for ty in a.1..=b.1 {
            for tx in a.0..=b.0 {
                out.extend(self.tile_at((tx, ty)));
            }
        }
        out
    }
}

/// Length of the header (everything before the first tile block), from the
/// first `PREFIX` bytes. Fetch that many bytes, then `read_header`.
pub fn header_len(prefix: &[u8]) -> Result<usize> {
    if prefix.get(0..8) != Some(MAGIC) {
        bail!("not a network file");
    }
    let Some(len) = prefix.get(8..PREFIX) else { bail!("network header is truncated") };
    Ok(u32::from_le_bytes(len.try_into()?) as usize)
}

pub fn read_header(head: &[u8]) -> Result<Header> {
    let len = header_len(head)?;
    let Some(body) = head.get(PREFIX..len) else { bail!("network header is truncated") };
    let mut r = Reader::new(body);
    let version = r.uint()?;
    if version != VERSION {
        bail!("network version {version} is not supported (expected {VERSION})");
    }
    let grid = Grid { quantum: r.f64()?, tile: i32::try_from(r.uint()?)? };
    if grid.quantum.is_nan() || grid.quantum <= 0.0 || grid.tile <= 0 {
        bail!("network grid is not usable");
    }
    let built = r.str()?;
    let mut sources = Vec::new();
    for _ in 0..r.count()? {
        sources.push(r.str()?);
    }
    let mut tiles = Vec::new();
    let (mut key, mut offset) = ((0i32, 0i32), len as u64);
    for _ in 0..r.count()? {
        key = (key.0 + i32::try_from(r.int()?)?, key.1 + i32::try_from(r.int()?)?);
        let n = r.uint()?;
        tiles.push(TileEntry { key, offset, len: n });
        offset += n;
    }
    Ok(Header::new(grid, built, sources, tiles))
}
