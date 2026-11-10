//! The pack: Topo50 vectors with the style already applied, cut into tiles
//! and compressed. A device reads a pack, never a GeoPackage.
//!
//! Layout: magic, version, grid, a zstd style block, a tile index, then one
//! zstd tile block per tile. Everything is addressed by byte range, so a
//! pack can be read from a file or over HTTP range requests.

mod check;
pub mod codec;
pub mod tile;
mod tilecodec;
pub mod wire;

use anyhow::{Context, Result, bail};
use codec::StyleBlock;
use std::io::Read;
use topo_core::geom::{BBox, Pt};
use topo_core::scene::Scene;

const MAGIC: &[u8; 8] = b"TOPOPACK";
/// 2: glyph outlines replace font files in the style block.
const VERSION: u32 = 2;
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

#[derive(Clone, Copy, Debug)]
pub struct Entry {
    pub tx: i32,
    pub ty: i32,
    pub offset: u64,
    pub len: u32,
}

pub struct Header {
    pub grid: Grid,
    pub style: StyleBlock,
    pub tiles: Vec<Entry>,
}

fn unzstd(bytes: &[u8]) -> Result<Vec<u8>> {
    let mut out = Vec::new();
    let dec = ruzstd::decoding::StreamingDecoder::new(bytes).map_err(|e| anyhow::anyhow!("zstd: {e}"))?;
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

/// Parse the header from the start of a pack. `head` must hold at least
/// `header_len(head)` bytes.
pub fn read_header(head: &[u8]) -> Result<Header> {
    let len = header_len(head)?;
    let Some(body) = head.get(PREFIX..len) else { bail!("pack header is truncated") };
    let mut r = wire::Reader::new(body, MAX_INDEX);
    let version = r.uint()? as u32;
    if version != VERSION {
        bail!("pack version {version} is not supported (expected {VERSION})");
    }
    let grid = Grid { origin: Pt::new(r.f64()?, r.f64()?), tile_size: r.f64()? };
    if !(grid.origin.x.is_finite() && grid.origin.y.is_finite() && grid.tile_size.is_finite() && grid.tile_size >= MIN_TILE) {
        bail!("pack grid is not usable");
    }
    let style = codec::decode_style(&unzstd(r.bytes()?)?)?;
    let mut tiles = Vec::new();
    for _ in 0..r.count::<Entry>()? {
        tiles.push(Entry { tx: r.int()? as i32, ty: r.int()? as i32, offset: r.uint()?, len: r.uint()? as u32 });
    }
    Ok(Header { grid, style, tiles })
}

impl Header {
    pub fn entry(&self, tx: i32, ty: i32) -> Option<&Entry> {
        self.tiles.iter().find(|e| e.tx == tx && e.ty == ty)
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
pub fn write(grid: Grid, style: &StyleBlock, tiles: &[((i32, i32), Vec<u8>)]) -> Result<Vec<u8>> {
    let level = 19;
    let blobs: Vec<Vec<u8>> = tiles.iter().map(|(_, raw)| zstd::bulk::compress(raw, level)).collect::<std::io::Result<_>>()?;
    let style = zstd::bulk::compress(&codec::encode_style(style), level)?;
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
        w.bytes(&style);
        w.uint(tiles.len() as u64);
        let mut at = base;
        for (((tx, ty), _), blob) in tiles.iter().zip(&blobs) {
            w.int(*tx as i64);
            w.int(*ty as i64);
            w.uint(at);
            w.uint(blob.len() as u64);
            at += blob.len() as u64;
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
    let mut out = build(base);
    blobs.iter().for_each(|b| out.extend_from_slice(b));
    Ok(out)
}
