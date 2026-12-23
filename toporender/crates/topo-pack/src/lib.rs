//! The pack: Topo50 vectors with the style already applied, cut into tiles
//! and compressed. A device reads a pack, never a GeoPackage.
//!
//! Layout: magic, version, grid, a zstd style block, a tile index, then one
//! zstd tile block per tile. Tiles come in levels: level 0 is full detail and
//! each level above covers four tiles of the one below with less detail. Everything is addressed by byte range, so a
//! pack can be read from a file or over HTTP range requests.

#[cfg(feature = "encode")]
pub mod build;
mod check;
pub mod codec;
pub mod coverage;
#[cfg(not(target_arch = "wasm32"))]
mod file;
#[cfg(not(target_arch = "wasm32"))]
pub use file::PackFile;
#[cfg(feature = "encode")]
pub mod overview;
mod predict;
pub mod tile;
mod tilecodec;
pub mod wire;

use anyhow::{Context, Result, bail};
use codec::StyleBlock;
use std::io::Read;
use topo_core::geom::{BBox, Pt};
use topo_core::scene::Scene;

const MAGIC: &[u8; 8] = b"TOPOPACK";
/// 2: glyph outlines replace font files in the style block. 3: overview levels.
/// 4: lossless median-edge prediction of raster samples.
const VERSION: u32 = 4;
/// Level 0 serves down to tiles this many pixels wide; level n takes over
/// when level 0's tiles would be `TILE_PIXELS / 2^n` wide.
pub const TILE_PIXELS: f64 = 800.0;
/// Most overview levels: tiles 256 times the base edge.
pub const MAX_LEVEL: u8 = 8;
/// Smallest tile edge accepted, in metres. Packs use kilometres; anything
/// tiny would make a view span an absurd number of tiles.
const MIN_TILE: f64 = 100.0;
/// Most tiles `Grid::cover` will list.
pub const MAX_COVER: usize = 4096;
/// Largest decompressed block accepted: far above any real tile, small enough
/// that a hostile frame cannot exhaust memory.
const MAX_BLOCK: u64 = 64 << 20;
/// Most memory the tile index may decode to: over a million tiles.
const MAX_INDEX: usize = 32 << 20;
/// Bytes of a pack needed to learn the header's length: the magic and a u32.
pub const PREFIX: usize = 12;

/// A square grid in the pack's coordinate system (NZTM metres).
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Grid {
    pub origin: Pt,
    pub tile_size: f64,
}

impl Grid {
    /// The grid of overview level `level`: tiles twice as wide per level.
    pub fn at(&self, level: u8) -> Grid {
        Grid { origin: self.origin, tile_size: self.tile_size * f64::from(1u32 << level.min(MAX_LEVEL)) }
    }
    pub fn bbox(&self, tx: i32, ty: i32) -> BBox {
        let (x, y) = (self.origin.x + tx as f64 * self.tile_size, self.origin.y + ty as f64 * self.tile_size);
        BBox::new(x, y, x + self.tile_size, y + self.tile_size)
    }
    /// Tiles touching `b`, or `None` when there would be more than
    /// `MAX_COVER` of them (the caller is zoomed out too far to draw tiles).
    pub fn cover(&self, b: &BBox) -> Option<Vec<(i32, i32)>> {
        let f = |v: f64, o: f64| ((v - o) / self.tile_size).floor();
        let (x0, x1) = (f(b.min_x, self.origin.x), f(b.max_x, self.origin.x));
        let (y0, y1) = (f(b.min_y, self.origin.y), f(b.max_y, self.origin.y));
        let count = (x1 - x0 + 1.0) * (y1 - y0 + 1.0);
        if !(count.is_finite() && (1.0..=MAX_COVER as f64).contains(&count)) || x0.abs() > 1e9 || y0.abs() > 1e9 {
            return None;
        }
        let (x0, x1, y0, y1) = (x0 as i32, x1 as i32, y0 as i32, y1 as i32);
        Some((y0..=y1).flat_map(|y| (x0..=x1).map(move |x| (x, y))).collect())
    }
}

/// Level, column and row of a tile.
pub type TileKey = (u8, i32, i32);

#[derive(Clone, Copy, Debug)]
pub struct Entry {
    /// 0 is full detail; each level above halves the resolution.
    pub level: u8,
    pub tx: i32,
    pub ty: i32,
    pub offset: u64,
    pub len: u32,
}

pub struct Header {
    pub grid: Grid,
    pub style: StyleBlock,
    pub tiles: Vec<Entry>,
    /// The levels present, ascending.
    pub levels: Vec<u8>,
}

impl Header {
    /// All levels intersecting the geographic bounds of an offline map. Project the
    /// outline, not just two corners, because constant latitude curves in NZTM.
    pub fn tiles_in(&self, [west, south, east, north]: [f64; 4]) -> impl Iterator<Item = &Entry> {
        let mut bounds = BBox::EMPTY;
        for i in 0..=8 {
            let t = i as f64 / 8.0;
            let (lon, lat) = (west + t * (east - west), south + t * (north - south));
            for (x, y) in [(lon, south), (lon, north), (west, lat), (east, lat)] {
                let p = topo_core::proj::to_nztm(x, y);
                bounds = bounds.union(BBox::new(p.x, p.y, p.x, p.y));
            }
        }
        self.tiles.iter().filter(move |e| {
            let tile = self.grid.at(e.level).bbox(e.tx, e.ty);
            tile.min_x < bounds.max_x && tile.max_x > bounds.min_x && tile.min_y < bounds.max_y && tile.max_y > bounds.min_y
        })
    }
}

fn unzstd(bytes: &[u8]) -> Result<Vec<u8>> {
    let dec = ruzstd::decoding::StreamingDecoder::new(bytes).map_err(|e| anyhow::anyhow!("zstd: {e}"))?;
    // A pack made by the writer includes the decompressed size. Treat it
    // only as a bounded hint. A missing or inaccurate hint is harmless, and
    // the extra byte lets read_to_end check EOF without growing the buffer.
    let hint = (dec.decoder.content_size().min(MAX_BLOCK) as usize).min(bytes.len().saturating_mul(16));
    let mut out = Vec::with_capacity(hint + 1);
    dec.take(MAX_BLOCK + 1).read_to_end(&mut out).context("zstd stream")?;
    if out.len() as u64 > MAX_BLOCK {
        bail!("block decompresses to more than {} MB", MAX_BLOCK >> 20);
    }
    Ok(out)
}

/// Length of the header (everything before the first tile block), from the
/// first `PREFIX` bytes of a pack. Fetch that many bytes, then `read_header`.
pub fn header_len(prefix: &[u8]) -> Result<usize> {
    if prefix.get(0..8) != Some(MAGIC) {
        bail!("not a topo pack");
    }
    let Some(len) = prefix.get(8..12) else { bail!("truncated pack") };
    Ok(u32::from_le_bytes(len.try_into()?) as usize)
}

/// The widest level a map draws.
pub const MAX_MAP_LEVEL: u8 = 4;

/// Android and web limit the Topo250 overview to level 4 (640 m per
/// pixel). The two wider levels have a seam across Canterbury. Give the
/// downloader, zoom selector and prefetcher the same usable index.
pub fn map_header(head: &[u8]) -> Result<Header> {
    let mut header = read_header(head)?;
    header.levels.retain(|&level| level <= MAX_MAP_LEVEL);
    header.tiles.retain(|e| e.level <= MAX_MAP_LEVEL);
    if header.levels.first() != Some(&0) {
        bail!("missing native Topo level");
    }
    Ok(header)
}

/// Parse the header from the start of a pack. `head` must hold at least
/// `header_len(head)` bytes.
pub fn read_header(head: &[u8]) -> Result<Header> {
    let len = header_len(head)?;
    let Some(body) = head.get(PREFIX..len) else { bail!("pack header is truncated") };
    let mut r = wire::Reader::new(body, MAX_INDEX);
    let version = u32::try_from(r.uint()?)?;
    if version != VERSION {
        bail!("pack version {version} is not supported (expected {VERSION})");
    }
    let grid = Grid { origin: Pt::new(r.f64()?, r.f64()?), tile_size: r.f64()? };
    if !(grid.origin.x.is_finite() && grid.origin.y.is_finite() && grid.tile_size.is_finite() && grid.tile_size >= MIN_TILE) {
        bail!("pack grid is not usable");
    }
    let style = codec::decode_style(&unzstd(r.bytes()?)?)?;
    let mut tiles = Vec::new();
    let mut next = len as u64;
    for _ in 0..r.count::<Entry>()? {
        let entry = Entry { level: r.uint()?.try_into()?, tx: r.int()?.try_into()?, ty: r.int()?.try_into()?, offset: r.uint()?, len: r.uint()?.try_into()? };
        // Version 4 stores consecutive compressed blocks directly after the index.
        // Reject damaged offsets before they can become HTTP ranges or offline receipts.
        if entry.level > MAX_LEVEL || entry.offset != next || entry.len == 0 {
            bail!("invalid tile in pack index");
        }
        next = next.checked_add(entry.len as u64).context("pack offset overflow")?;
        tiles.push(entry);
    }
    if !r.is_empty() {
        bail!("unexpected data in pack index");
    }
    let mut levels: Vec<u8> = tiles.iter().map(|e| e.level).collect();
    levels.sort_unstable();
    levels.dedup();
    Ok(Header { grid, style, tiles, levels })
}

impl Header {
    pub fn entry(&self, level: u8, tx: i32, ty: i32) -> Option<&Entry> {
        self.tiles.iter().find(|e| e.level == level && e.tx == tx && e.ty == ty)
    }
    /// The coarsest level the pack holds.
    pub fn top_level(&self) -> u8 {
        self.levels.last().copied().unwrap_or(0)
    }
    /// The level to draw at `units_per_px` ground metres per pixel: the
    /// coarsest the pack holds whose detail is still fine enough. A pack need
    /// not hold every level; level 0 serves until the next one it has.
    pub fn level_for(&self, units_per_px: f64) -> u8 {
        let ideal = (units_per_px / (self.grid.tile_size / TILE_PIXELS)).log2().ceil();
        self.levels.iter().rev().copied().find(|l| f64::from(*l) <= ideal).unwrap_or(0)
    }
    /// The compressed bytes of a tile within a whole pack held in memory.
    pub fn slice<'a>(&self, pack: &'a [u8], e: &Entry) -> Result<&'a [u8]> {
        let start = usize::try_from(e.offset).ok();
        let end = start.and_then(|s| s.checked_add(e.len as usize));
        match (start, end) {
            (Some(s), Some(end)) if end <= pack.len() => Ok(&pack[s..end]),
            _ => bail!("tile {},{} lies outside the pack", e.tx, e.ty),
        }
    }
    /// Decode a tile from its compressed bytes (`entry.offset .. + entry.len`).
    pub fn tile(&self, bytes: &[u8]) -> Result<Scene> {
        codec::decode_tile(&self.style, &unzstd(bytes)?)
    }
}

/// Assemble a pack. Tile blocks are raw (uncompressed) `codec::encode_tile` output.
#[cfg(feature = "encode")]
pub fn write(grid: Grid, style: &StyleBlock, tiles: &[(TileKey, Vec<u8>)]) -> Result<Vec<u8>> {
    let blobs: Vec<Vec<u8>> = tiles.iter().map(|(_, raw)| build::compress(raw)).collect::<Result<_>>()?;
    let style = build::compress(&codec::encode_style(style))?;
    let index: Vec<(TileKey, u64)> = tiles.iter().zip(&blobs).map(|((key, _), b)| (*key, b.len() as u64)).collect();
    let mut out = header(grid, &style, &index)?;
    blobs.iter().for_each(|b| out.extend_from_slice(b));
    Ok(out)
}

/// The pack header for a compressed style block and tile blocks of these
/// lengths, stored in this order straight after it.
#[cfg(feature = "encode")]
fn header(grid: Grid, style: &[u8], tiles: &[(TileKey, u64)]) -> Result<Vec<u8>> {
    // The index stores absolute offsets, which depend on its own length, so
    // write it twice: once to measure, once for real.
    let build = |base: u64| {
        let mut w = wire::Writer::default();
        w.buf.extend_from_slice(MAGIC);
        // The header's own length, so a reader knows how much to fetch first.
        w.buf.extend_from_slice(&u32::try_from(base).unwrap_or(u32::MAX).to_le_bytes());
        w.uint(VERSION as u64);
        w.f64(grid.origin.x);
        w.f64(grid.origin.y);
        w.f64(grid.tile_size);
        w.bytes(style);
        w.uint(tiles.len() as u64);
        let mut at = base;
        for ((level, tx, ty), len) in tiles {
            w.uint(*level as u64);
            w.int(*tx as i64);
            w.int(*ty as i64);
            w.uint(at);
            w.uint(*len);
            at += len;
        }
        w.buf
    };
    // Offsets are varints, so iterate until the header length settles.
    let mut base = build(0).len() as u64;
    loop {
        let next = build(base).len() as u64;
        if next == base {
            break;
        }
        base = next;
    }
    if base >= u32::MAX as u64 {
        bail!("pack header is too large");
    }
    Ok(build(base))
}
