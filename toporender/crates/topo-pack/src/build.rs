//! Building a pack too large to hold in memory. The builder writes each
//! finished block of tiles to its own file, then `assemble` joins the blocks
//! into one pack. The pack format is the same as `write` produces; only the
//! order of the tile index differs.

use crate::{Grid, TileKey, codec, header, wire};
use anyhow::{Context, Result, bail, ensure};
use codec::StyleBlock;
use std::collections::BTreeMap;
use std::fs::File;
use std::io::{BufWriter, Read, Write};
use std::os::unix::fs::FileExt;
use std::path::{Path, PathBuf};

/// zstd level for every block of a pack.
const ZSTD_LEVEL: i32 = 19;
const BLOCK_MAGIC: &[u8; 8] = b"TOPOBLK1";

pub fn compress(raw: &[u8]) -> Result<Vec<u8>> {
    Ok(zstd::bulk::compress(raw, ZSTD_LEVEL)?)
}

/// Write one finished block: the style its tiles were built with (carrying
/// the glyph outlines they use) and its tiles, already compressed. The file
/// is written under a temporary name, synced and renamed, so it is either
/// complete or absent.
pub fn write_block(path: &Path, style: &StyleBlock, tiles: &[(TileKey, Vec<u8>)]) -> Result<()> {
    let mut w = wire::Writer::default();
    w.bytes(&compress(&codec::encode_style(style))?);
    w.uint(tiles.len() as u64);
    for ((level, tx, ty), blob) in tiles {
        w.uint(*level as u64);
        w.int(*tx as i64);
        w.int(*ty as i64);
        w.uint(blob.len() as u64);
    }
    let tmp = path.with_extension("part");
    let mut f = BufWriter::new(File::create(&tmp).with_context(|| format!("creating {}", tmp.display()))?);
    f.write_all(BLOCK_MAGIC)?;
    f.write_all(&(w.buf.len() as u64).to_le_bytes())?;
    f.write_all(&w.buf)?;
    for (_, blob) in tiles {
        f.write_all(blob)?;
    }
    f.into_inner().map_err(|e| e.into_error())?.sync_all()?;
    std::fs::rename(&tmp, path)?;
    Ok(())
}

struct BlockIndex {
    style: StyleBlock,
    /// Key, offset in the block file and length of each tile.
    tiles: Vec<(TileKey, u64, u64)>,
}

fn read_block(path: &Path) -> Result<BlockIndex> {
    let mut f = File::open(path).with_context(|| format!("opening {}", path.display()))?;
    let mut prefix = [0u8; 16];
    f.read_exact(&mut prefix)?;
    ensure!(&prefix[..8] == BLOCK_MAGIC, "{} is not a block file", path.display());
    let len = u64::from_le_bytes(prefix[8..].try_into()?);
    let mut head = vec![0u8; usize::try_from(len)?];
    f.read_exact(&mut head)?;
    let mut r = wire::Reader::new(&head, usize::MAX);
    let style = codec::decode_style(&zstd::decode_all(r.bytes()?)?)?;
    let mut at = 16 + len;
    let mut tiles = Vec::new();
    for _ in 0..r.uint()? {
        let key = (u8::try_from(r.uint()?)?, i32::try_from(r.int()?)?, i32::try_from(r.int()?)?);
        let len = r.uint()?;
        tiles.push((key, at, len));
        at += len;
    }
    ensure!(f.metadata()?.len() == at, "{} is truncated", path.display());
    Ok(BlockIndex { style, tiles })
}

/// The style and the decoded tiles of one level in a block file.
pub fn read_level(path: &Path, level: u8) -> Result<(StyleBlock, Vec<(TileKey, topo_core::scene::Scene)>)> {
    let block = read_block(path)?;
    let file = File::open(path)?;
    let mut tiles = Vec::new();
    for (key, at, len) in block.tiles.into_iter().filter(|(k, ..)| k.0 == level) {
        let mut buf = vec![0u8; usize::try_from(len)?];
        file.read_exact_at(&mut buf, at)?;
        tiles.push((key, codec::decode_tile(&block.style, &zstd::decode_all(&buf[..])?)?));
    }
    Ok((block.style, tiles))
}

/// What `assemble` wrote.
pub struct Assembled {
    pub bytes: u64,
    pub header: u64,
    /// Tiles and compressed bytes per level.
    pub levels: BTreeMap<u8, (usize, u64)>,
}

/// Join finished blocks into the pack `out`, tiles in level, row, column
/// order. Every block must have been built with the same style; the pack's
/// glyph outlines are the union of theirs.
pub fn assemble(out: &Path, grid: Grid, blocks: &[PathBuf]) -> Result<Assembled> {
    let without_glyphs = |s: &StyleBlock| codec::encode_style(&StyleBlock { glyph_sets: Default::default(), ..s.clone() });
    let mut style: Option<(StyleBlock, Vec<u8>)> = None;
    let mut glyphs: Vec<topo_core::scene::GlyphSet> = Vec::new();
    let mut tiles = Vec::new();
    for (i, path) in blocks.iter().enumerate() {
        let block = read_block(path)?;
        let bare = without_glyphs(&block.style);
        match &style {
            None => {
                glyphs = block.style.glyph_sets.as_ref().clone();
                style = Some((block.style.clone(), bare));
            }
            Some((_, first)) => ensure!(*first == bare, "{} was built with a different style", path.display()),
        }
        for (all, set) in glyphs.iter_mut().zip(block.style.glyph_sets.iter()) {
            all.glyphs.extend(set.glyphs.iter().map(|(id, p)| (*id, p.clone())));
        }
        tiles.extend(block.tiles.into_iter().map(|(key, at, len)| (key, i, at, len)));
    }
    let Some((style, _)) = style else { bail!("no tiles in the requested area") };
    tiles.sort_by_key(|((level, tx, ty), ..)| (*level, *ty, *tx));
    if let Some(w) = tiles.windows(2).find(|w| w[0].0 == w[1].0) {
        bail!("tile {:?} is in two blocks", w[0].0);
    }
    let style = compress(&codec::encode_style(&StyleBlock { glyph_sets: std::sync::Arc::new(glyphs), ..style }))?;
    let index: Vec<(TileKey, u64)> = tiles.iter().map(|(key, _, _, len)| (*key, *len)).collect();
    let head = header(grid, &style, &index)?;
    let tmp = out.with_extension("part");
    let mut f = BufWriter::with_capacity(1 << 20, File::create(&tmp).with_context(|| format!("creating {}", tmp.display()))?);
    f.write_all(&head)?;
    let mut files: Vec<Option<File>> = (0..blocks.len()).map(|_| None).collect();
    let (mut buf, mut levels) = (Vec::new(), BTreeMap::new());
    for ((level, ..), i, at, len) in &tiles {
        let file = match &mut files[*i] {
            Some(file) => file,
            slot => slot.insert(File::open(&blocks[*i])?),
        };
        buf.resize(usize::try_from(*len)?, 0);
        file.read_exact_at(&mut buf, *at)?;
        f.write_all(&buf)?;
        let entry = levels.entry(*level).or_insert((0, 0));
        entry.0 += 1;
        entry.1 += len;
    }
    let file = f.into_inner().map_err(|e| e.into_error())?;
    file.sync_all()?;
    let bytes = file.metadata()?.len();
    std::fs::rename(&tmp, out)?;
    Ok(Assembled { bytes, header: head.len() as u64, levels })
}
