//! `topo pack`: build a pack in bounded memory. Tiles are built in blocks,
//! each one top-level tile wide; a finished block (its full-detail tiles and
//! the overview tiles above them) goes to its own file in a work directory,
//! and the pack is assembled from those files at the end. A block's overview
//! tiles depend only on the tiles inside it, so they come out exactly as if
//! the whole pack were built at once. An interrupted build resumes from the
//! blocks already written.

use crate::Session;
use crate::packarea::PackTarget;
use anyhow::{Context, Result, anyhow, bail};
use rayon::prelude::*;
use std::collections::{BTreeMap, HashMap};
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::time::Instant;
use topo_core::geom::Pt;
use topo_core::scene::{GlyphSet, Scene};
use topo_pack::{Grid, TileKey, build, codec, tile};

/// Overlap between neighbouring tiles, in metres: wider than any stroke.
const MARGIN: f64 = 60.0;
/// Blocks are one tile of this level (64 full-detail tiles). Levels above it
/// are built from the blocks' tiles of this level once every block is done.
const BLOCK_LEVEL: u8 = 3;

pub struct Options<'a> {
    pub tile_size: f64,
    pub levels: &'a [u8],
    pub out: &'a Path,
    /// Where finished blocks are kept until the pack is assembled.
    pub work: Option<&'a Path>,
    /// Worker threads building full-detail tiles.
    pub jobs: usize,
    /// A JSON summary of the build, for publishing.
    pub summary: Option<&'a Path>,
    /// Cover whole top-level tiles (see `topo pack --whole-top-tiles`).
    pub whole_top_tiles: bool,
}

/// A full-detail tile, built and compressed, waiting for the rest of its block.
struct Built {
    key: (i32, i32),
    scene: Scene,
    glyphs: std::sync::Arc<Vec<GlyphSet>>,
    blob: Vec<u8>,
}

/// Column and row of a tile, or of a block of tiles.
type Cell = (i32, i32);

struct Open {
    remaining: usize,
    tiles: Vec<Built>,
}

pub fn pack(ses: &mut Session, target: &PackTarget, opt: &Options) -> Result<()> {
    let t0 = Instant::now();
    let coverage = target.coverage(ses)?;
    let scene_target = target.scene_target();
    ses.relief.index()?;
    let grid = Grid { origin: Pt::new(0.0, 0.0), tile_size: opt.tile_size };
    let top = opt.levels.iter().copied().max().unwrap_or(0).min(topo_pack::MAX_LEVEL);
    if top > BLOCK_LEVEL && !opt.levels.contains(&BLOCK_LEVEL) {
        bail!("levels above {BLOCK_LEVEL} are built from level {BLOCK_LEVEL}, so it must be stored too");
    }
    let span = 1i32 << BLOCK_LEVEL;
    let mut blocks: BTreeMap<(i32, i32), Vec<(i32, i32)>> = BTreeMap::new();
    let mut keys = coverage.tiles(grid)?;
    if opt.whole_top_tiles {
        let top_span = 1i32 << top;
        // Every top-level tile in the rectangle the area touches, so a zoomed-out
        // view shows no gap between them either.
        let tops: Vec<Cell> = keys.iter().map(|(tx, ty)| (tx.div_euclid(top_span), ty.div_euclid(top_span))).collect();
        let (x0, x1) = (tops.iter().map(|t| t.0).min().unwrap_or(0), tops.iter().map(|t| t.0).max().unwrap_or(-1));
        let (y0, y1) = (tops.iter().map(|t| t.1).min().unwrap_or(0), tops.iter().map(|t| t.1).max().unwrap_or(-1));
        keys = (y0 * top_span..(y1 + 1) * top_span).flat_map(|y| (x0 * top_span..(x1 + 1) * top_span).map(move |x| (x, y))).collect();
    }
    for (tx, ty) in keys {
        blocks.entry((ty.div_euclid(span), tx.div_euclid(span))).or_default().push((tx, ty));
    }
    let work = opt.work.map(Path::to_path_buf).unwrap_or_else(|| opt.out.with_extension("work"));
    let tiles: Vec<&(i32, i32)> = blocks.values().flatten().collect();
    // Everything a block depends on, so a resumed build cannot mix blocks made
    // from different code, data or style.
    let databases: Vec<PathBuf> = ses.style.databases.values().map(|rel| ses.data.join(rel)).collect();
    let params = serde_json::json!({
        "tileSize": opt.tile_size, "levels": opt.levels, "tiles": tiles,
        "binary": stamp(&[std::env::current_exe()?])?, "databases": stamp(&databases)?,
        "style": stamp_dir(&ses.env.style_dir())?, "fonts": stamp_dir(&ses.font_dir)?, "symbols": stamp_dir(&ses.symbols)?,
    });
    claim_work_dir(&work, &params)?;
    if let Some(path) = opt.summary {
        // A summary left by an earlier build must not describe this pack.
        let _ = std::fs::remove_file(path);
    }
    let path_of = |(by, bx): (i32, i32)| work.join(format!("{bx}_{by}.blk"));
    let pending: Vec<(Cell, &Vec<Cell>)> = blocks.iter().filter(|(b, _)| !path_of(**b).exists()).map(|(b, t)| (*b, t)).collect();
    let jobs: Vec<((i32, i32), (i32, i32))> = pending.iter().flat_map(|(b, tiles)| tiles.iter().map(move |t| (*b, *t))).collect();
    eprintln!(
        "{} sheets, {} tiles of {:.0} km in {} blocks; {} blocks ({} tiles) to build, {} workers, work dir {}",
        coverage.sheets(),
        blocks.values().map(Vec::len).sum::<usize>(),
        opt.tile_size / 1000.0,
        blocks.len(),
        pending.len(),
        jobs.len(),
        opt.jobs,
        work.display()
    );
    let open: Mutex<HashMap<(i32, i32), Open>> =
        Mutex::new(pending.iter().map(|(b, tiles)| (*b, Open { remaining: tiles.len(), tiles: Vec::with_capacity(tiles.len()) })).collect());
    let (next, done, failed) = (AtomicUsize::new(0), AtomicUsize::new(0), AtomicBool::new(false));
    let first_error: Mutex<Option<anyhow::Error>> = Mutex::new(None);
    let (env, relief) = (ses.env.clone(), ses.relief.clone());
    std::thread::scope(|s| {
        for _ in 0..opt.jobs.max(1) {
            s.spawn(|| {
                let run = || -> Result<()> {
                    let mut ses = Session::new(&env)?;
                    ses.relief = relief.clone();
                    while !failed.load(Ordering::Relaxed) {
                        let Some(&(block, (tx, ty))) = jobs.get(next.fetch_add(1, Ordering::Relaxed)) else { break };
                        let bbox = grid.bbox(tx, ty);
                        let scene = ses.scene_for(&scene_target, bbox.grow(MARGIN)).with_context(|| format!("tile {tx},{ty}"))?;
                        let mut cut = tile::clip(&scene, &bbox, MARGIN);
                        drop(scene);
                        tile::compact(&mut cut);
                        let blob = build::compress(&codec::encode_tile(&cut, Pt::new(bbox.min_x, bbox.min_y)))?;
                        let glyphs = cut.glyph_sets.clone();
                        let finished = {
                            let mut open = open.lock().map_err(|_| anyhow!("a worker panicked"))?;
                            let state = open.get_mut(&block).context("block state missing")?;
                            state.tiles.push(Built { key: (tx, ty), scene: cut, glyphs, blob });
                            state.remaining -= 1;
                            if state.remaining == 0 { open.remove(&block) } else { None }
                        };
                        if let Some(state) = finished {
                            let n = finish(grid, top.min(BLOCK_LEVEL), opt.levels, &path_of(block), state.tiles)?;
                            let d = done.fetch_add(1, Ordering::Relaxed) + 1;
                            let el = t0.elapsed().as_secs_f64();
                            let left = next.load(Ordering::Relaxed).min(jobs.len());
                            eprintln!(
                                "block {},{}: {n} tiles; {d}/{} blocks, {left}/{} tiles started, {:.0} s, {:.0} s to go",
                                block.1,
                                block.0,
                                pending.len(),
                                jobs.len(),
                                el,
                                el / left.max(1) as f64 * (jobs.len() - left) as f64
                            );
                        }
                    }
                    Ok(())
                };
                if let Err(e) = run() {
                    failed.store(true, Ordering::Relaxed);
                    first_error.lock().unwrap_or_else(|p| p.into_inner()).get_or_insert(e);
                }
            });
        }
    });
    if let Some(e) = first_error.into_inner().unwrap_or_else(|p| p.into_inner()) {
        return Err(e.context(format!("finished blocks are kept in {}; run the same command again to resume", work.display())));
    }
    let mut paths: Vec<PathBuf> = blocks.keys().map(|b| path_of(*b)).collect();
    if top > BLOCK_LEVEL {
        let path = work.join("upper.blk");
        if !path.exists() {
            let n = upper(grid, top, opt.levels, &paths, &path)?;
            eprintln!("levels {} to {top}: {n} tiles", BLOCK_LEVEL + 1);
        }
        paths.push(path);
    }
    let built = t0.elapsed();
    let packed = build::assemble(opt.out, grid, &paths)?;
    release_work_dir(&work)?;
    let km2 = coverage.area() / 1e6;
    for (level, (n, bytes)) in &packed.levels {
        println!("level {level}: {n} tiles, {:.2} MB", *bytes as f64 / 1e6);
    }
    println!(
        "pack {:.2} MB ({:.1} kB per km2 of {km2:.0} km2, header {:.1} kB); tiles built in {built:.1?}, total {:.1?}",
        packed.bytes as f64 / 1e6,
        packed.bytes as f64 / 1e3 / km2,
        packed.header as f64 / 1e3,
        t0.elapsed()
    );
    if let Some(path) = opt.summary {
        let e = coverage.extent();
        let summary = serde_json::json!({
            "bytes": packed.bytes,
            "sheets": coverage.sheets(),
            "extentNztm": [e.min_x, e.min_y, e.max_x, e.max_y],
            "levels": packed.levels.keys().collect::<Vec<_>>(),
            "tiles": packed.levels.iter().map(|(l, (n, _))| (l.to_string(), n)).collect::<BTreeMap<_, _>>(),
            "seconds": t0.elapsed().as_secs_f64(),
        });
        std::fs::write(path, serde_json::to_vec_pretty(&summary)?)?;
    }
    Ok(())
}

/// Use `work` for this build: a new or empty directory, or one left by a
/// build with the same parameters. Anything else is refused, since the
/// directory is deleted when the pack is done.
fn claim_work_dir(work: &Path, params: &serde_json::Value) -> Result<()> {
    let file = work.join("params.json");
    match std::fs::read(&file) {
        Ok(old) if serde_json::from_slice::<serde_json::Value>(&old).ok().as_ref() == Some(params) => Ok(()),
        Ok(_) => bail!("{} holds a build with different parameters or code; delete it to start again", work.display()),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
            std::fs::create_dir_all(work)?;
            if std::fs::read_dir(work)?.next().is_some() {
                bail!("{} is not empty and holds no build; choose another --work", work.display());
            }
            let tmp = work.join("params.json.part");
            std::fs::write(&tmp, serde_json::to_vec(params)?)?;
            std::fs::rename(&tmp, &file)?;
            Ok(())
        }
        Err(e) => Err(e).with_context(|| format!("reading {}", file.display())),
    }
}

/// Delete the work directory's own files, then the directory if it is empty.
fn release_work_dir(work: &Path) -> Result<()> {
    for entry in std::fs::read_dir(work)? {
        let path = entry?.path();
        let ours = path.extension().is_some_and(|x| x == "blk" || x == "part") || path.file_name().is_some_and(|n| n == "params.json");
        if ours {
            std::fs::remove_file(&path)?;
        }
    }
    let _ = std::fs::remove_dir(work);
    Ok(())
}

/// Path, size and modification time of each file.
fn stamp(files: &[PathBuf]) -> Result<Vec<(String, u64, u64)>> {
    files
        .iter()
        .map(|f| {
            let meta = std::fs::metadata(f).with_context(|| format!("reading {}", f.display()))?;
            Ok((f.display().to_string(), meta.len(), meta.modified()?.duration_since(std::time::UNIX_EPOCH)?.as_secs()))
        })
        .collect()
}

/// `stamp` of every file in `dir`.
fn stamp_dir(dir: &Path) -> Result<Vec<(String, u64, u64)>> {
    let mut files: Vec<PathBuf> =
        std::fs::read_dir(dir).with_context(|| format!("reading {}", dir.display()))?.map(|e| e.map(|e| e.path())).collect::<std::io::Result<_>>()?;
    files.sort();
    stamp(&files)
}

/// Build a finished block's overview tiles and write the block. Returns how
/// many tiles it holds.
fn finish(grid: Grid, top: u8, levels: &[u8], path: &Path, mut built: Vec<Built>) -> Result<usize> {
    built.sort_by_key(|b| (b.key.1, b.key.0));
    let first = &built.first().context("empty block")?.scene;
    let style_scene = Scene { items: Vec::new(), rasters: Vec::new(), ..first.clone() };
    let mut glyphs: Vec<GlyphSet> = built[0].glyphs.as_ref().clone();
    let mut tiles: Vec<(TileKey, Vec<u8>)> = Vec::new();
    let mut scenes = BTreeMap::new();
    for b in built {
        for (all, set) in glyphs.iter_mut().zip(b.glyphs.iter()) {
            all.glyphs.extend(set.glyphs.iter().map(|(id, path)| (*id, path.clone())));
        }
        tiles.push(((0, b.key.0, b.key.1), b.blob));
        scenes.insert(b.key, b.scene);
    }
    overviews(grid, 0, top, levels, scenes, &mut tiles)?;
    build::write_block(path, &codec::StyleBlock::of(&style_scene, glyphs), &tiles)?;
    Ok(tiles.len())
}

/// Build levels `from + 1 ..= to` from the tiles of level `from`, each level
/// from the one below it, and add the levels asked for to `tiles`.
fn overviews(grid: Grid, from: u8, to: u8, levels: &[u8], mut scenes: BTreeMap<Cell, Scene>, tiles: &mut Vec<(TileKey, Vec<u8>)>) -> Result<()> {
    for level in from + 1..=to {
        let px = grid.tile_size / topo_pack::TILE_PIXELS * f64::from(1u32 << (level - 1));
        let mut groups: BTreeMap<Cell, Vec<&Scene>> = BTreeMap::new();
        for ((tx, ty), scene) in &scenes {
            groups.entry((tx.div_euclid(2), ty.div_euclid(2))).or_default().push(scene);
        }
        let parents: Vec<(Cell, Scene)> =
            groups.into_par_iter().filter_map(|(key, children)| Some((key, topo_pack::overview::parent(&children, px)?))).collect();
        // Fills reach three of this level's coarsest pixels past the tile.
        let mut parents = parents;
        parents.par_iter_mut().for_each(|((tx, ty), scene)| topo_pack::overview::widen_edges(scene, &grid.at(level).bbox(*tx, *ty), 6.0 * px));
        scenes = parents.into_iter().collect();
        // Levels not asked for are only stepping stones to the next.
        if levels.contains(&level) {
            let blobs: Vec<Result<(TileKey, Vec<u8>)>> = scenes
                .par_iter()
                .map(|((tx, ty), scene)| {
                    let bbox = grid.at(level).bbox(*tx, *ty);
                    Ok(((level, *tx, *ty), build::compress(&codec::encode_tile(scene, Pt::new(bbox.min_x, bbox.min_y)))?))
                })
                .collect();
            tiles.extend(blobs.into_iter().collect::<Result<Vec<_>>>()?);
        }
    }
    Ok(())
}

/// Levels above the blocks, built once every block is done from the blocks'
/// own top level, decoded. Those tiles were quantised to 0.5 m, which no
/// level this coarse can show.
fn upper(grid: Grid, top: u8, levels: &[u8], blocks: &[PathBuf], path: &Path) -> Result<usize> {
    let mut style = None;
    let mut scenes = BTreeMap::new();
    for block in blocks {
        let (s, tiles) = build::read_level(block, BLOCK_LEVEL)?;
        style.get_or_insert(s);
        scenes.extend(tiles.into_iter().map(|((_, tx, ty), scene)| ((tx, ty), scene)));
    }
    let mut tiles = Vec::new();
    overviews(grid, BLOCK_LEVEL, top, levels, scenes, &mut tiles)?;
    build::write_block(path, &style.context("no blocks")?, &tiles)?;
    Ok(tiles.len())
}
