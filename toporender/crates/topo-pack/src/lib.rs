//! The pack: Topo50 vectors with the style already applied, cut into tiles
//! and compressed. A device reads a pack, never a GeoPackage.
//!
//! Layout: magic, version, grid, a zstd style block, a tile index, then one
//! zstd tile block per tile. Everything is addressed by byte range, so a
//! pack can be read from a file or over HTTP range requests.

pub mod codec;
pub mod tile;
pub mod wire;

use anyhow::{Context, Result, bail};
use codec::StyleBlock;
use std::io::Read;
use topo_core::geom::{BBox, Pt};
use topo_core::scene::Scene;

const MAGIC: &[u8; 8] = b"TOPOPACK";
const VERSION: u32 = 1;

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
    /// Tiles touching `b`.
    pub fn cover(&self, b: &BBox) -> Vec<(i32, i32)> {
        let f = |v: f64, o: f64| ((v - o) / self.tile_size).floor() as i32;
        let (x0, x1) = (f(b.min_x, self.origin.x), f(b.max_x, self.origin.x));
        let (y0, y1) = (f(b.min_y, self.origin.y), f(b.max_y, self.origin.y));
        (y0..=y1).flat_map(|y| (x0..=x1).map(move |x| (x, y))).collect()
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
    ruzstd::decoding::StreamingDecoder::new(bytes).map_err(|e| anyhow::anyhow!("zstd: {e}"))?.read_to_end(&mut out).context("zstd stream")?;
    Ok(out)
}

/// Parse the header from the start of a pack. `head` must hold at least
/// `header_len(head)` bytes.
pub fn read_header(head: &[u8]) -> Result<Header> {
    if head.get(0..8) != Some(MAGIC) {
        bail!("not a topo pack");
    }
    let mut r = wire::Reader::new(&head[8..]);
    let version = r.uint()? as u32;
    if version != VERSION {
        bail!("pack version {version} is not supported (expected {VERSION})");
    }
    let grid = Grid { origin: Pt::new(r.f64()?, r.f64()?), tile_size: r.f64()? };
    let style = codec::decode_style(&unzstd(r.bytes()?)?)?;
    let mut tiles = Vec::new();
    for _ in 0..r.count()? {
        tiles.push(Entry { tx: r.int()? as i32, ty: r.int()? as i32, offset: r.uint()?, len: r.uint()? as u32 });
    }
    Ok(Header { grid, style, tiles })
}

impl Header {
    pub fn entry(&self, tx: i32, ty: i32) -> Option<&Entry> {
        self.tiles.iter().find(|e| e.tx == tx && e.ty == ty)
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
    let mut out = build(base);
    blobs.iter().for_each(|b| out.extend_from_slice(b));
    Ok(out)
}
