//! The national map: every level's tiles, with their labels, in one grid pack.

use crate::contours::Contours;
use crate::source::{self, Dirs, Source};
use anyhow::{Context, Result};
use rayon::prelude::*;
use std::collections::{BTreeMap, HashMap};
use std::path::Path;
use std::sync::Arc;
use std::sync::atomic::{AtomicUsize, Ordering};
use topo_core::geom::BBox;
use topo_watch::class::WATER;
use topo_watch::codec::{PRIORS, TILE, encode, encode_with, train};
use topo_watch::grid::{self, BLOCK, BLOCK_PX, LEVELS};
use topo_watch::labels::{self, Label};
use topo_watch::pack::{self, Layer};

type At = (i64, i64);
/// Labels by tile, each with its pixel in the tile.
type Names = HashMap<At, Vec<(Label, u8, u8)>>;
/// Coded blocks, by row and column.
type Blocks = Vec<(At, Vec<u8>)>;

const MARGIN: i64 = source::MARGIN as i64;

/// Blocks along a window's side: 65 km, which is drawn at once, or one block.
fn window(metres_per_px: u32) -> i64 {
    (65_536 / (metres_per_px as i64 * BLOCK_PX)).clamp(1, 8)
}

pub fn national(dirs: &Dirs, area: &BBox, built: &str, places: Option<&Path>, out: &Path) -> Result<()> {
    let started = std::time::Instant::now();
    let mut source = Source::open(dirs, LEVELS[0], None)?;
    let all = source.labels(places)?;
    let contours = Arc::new(source.contours(area.grow(70_000.0))?);
    println!("names and contours read in {:.0} s", started.elapsed().as_secs_f64());
    let layers = LEVELS.iter().enumerate().map(|(i, m)| level(dirs, area, i, *m, &all, &contours)).collect::<Result<Vec<_>>>()?;
    let sources = ["Topo50 data from LINZ, CC BY 4.0", "Huts and campsites from the Department of Conservation, CC BY 4.0"];
    let tmp = out.with_extension("tmp");
    let mut f = std::io::BufWriter::new(std::fs::File::create(&tmp).with_context(|| format!("creating {}", tmp.display()))?);
    let bytes = pack::write("map", built, &sources, &layers, &mut f)?;
    f.into_inner()?.sync_all()?;
    std::fs::rename(&tmp, out)?;
    println!("{} bytes in {}", bytes, out.display());
    Ok(())
}

fn level(dirs: &Dirs, area: &BBox, index: usize, metres_per_px: u32, all: &[Label], contours: &Arc<Contours>) -> Result<Layer> {
    let started = std::time::Instant::now();
    let mut names = Names::new();
    let m = metres_per_px as f64;
    for l in labels::place(all, index, m) {
        let (x, y) = ((l.at.x / m).floor() as i64, ((grid::NORTH as f64 - l.at.y) / m).floor() as i64);
        let t = TILE as i64;
        names.entry((x.div_euclid(t), y.div_euclid(t))).or_default().push((l, x.rem_euclid(t) as u8, y.rem_euclid(t) as u8));
    }

    let [x0, y0, x1, y1] = grid::blocks(area, metres_per_px);
    let side = window(metres_per_px);
    let first = |v: i64| v.div_euclid(side) * side;
    let windows: Vec<At> = (first(y0)..y1).step_by(side as usize).flat_map(|y| (first(x0)..x1).step_by(side as usize).map(move |x| (x, y))).collect();
    let done = AtomicUsize::new(0);
    let parts: Vec<Blocks> = windows
        .par_iter()
        .map_init(
            || Source::open(dirs, metres_per_px, Some(contours.clone())),
            |source, (bx, by)| {
                let source = source.as_mut().map_err(|e| anyhow::anyhow!("{e:#}"))?;
                let part = draw(source, *bx, *by, side, metres_per_px, &names).with_context(|| format!("{metres_per_px} m, block {bx} {by}"))?;
                let n = done.fetch_add(1, Ordering::Relaxed) + 1;
                if n.is_multiple_of(200) {
                    eprintln!("{metres_per_px} m: {n} of {} windows, {:.0} s", windows.len(), started.elapsed().as_secs_f64());
                }
                Ok(part)
            },
        )
        .collect::<Result<_>>()?;
    let blocks: BTreeMap<_, _> = parts.into_iter().flatten().collect();
    let bytes: usize = blocks.values().map(Vec::len).sum();
    println!(
        "{metres_per_px} m: {} blocks, {:.1} MB, {} names, {:.0} s",
        blocks.len(),
        bytes as f64 / 1e6,
        names.values().map(Vec::len).sum::<usize>(),
        started.elapsed().as_secs_f64()
    );
    Ok(Layer { unit: metres_per_px, blocks })
}

/// A square of ground, drawn.
struct Window {
    px: Vec<u8>,
    wide: i64,
    left: i64,
    top: i64,
}

impl Window {
    /// None for open sea.
    fn draw(source: &mut Source, bx: i64, by: i64, side: i64, metres_per_px: u32) -> Result<Option<Window>> {
        let (left, top) = (bx * BLOCK_PX - MARGIN, by * BLOCK_PX - MARGIN);
        let wide = side * BLOCK_PX + 2 * MARGIN;
        let px = source.draw(left, grid::renderer_row(top + MARGIN, metres_per_px) - MARGIN, wide as i32, wide as i32)?.px;
        Ok(px.iter().any(|p| *p != WATER).then_some(Window { px, wide, left, top }))
    }

    fn tile(&self, x: i64, y: i64) -> Vec<u8> {
        let (left, top) = (x * TILE as i64 - self.left, y * TILE as i64 - self.top);
        (top..top + TILE as i64).flat_map(|r| &self.px[(r * self.wide + left) as usize..][..TILE]).copied().collect()
    }
}

/// Learns the coder's starting chances from blocks spread over the country. They are part of the
/// format: a map coded with one set reads as noise with another, so new ones need a new version of the
/// pack and of every reader.
pub fn learn(dirs: &Dirs, out: &Path) -> Result<()> {
    const ACROSS: usize = 14;
    let contours = Arc::new(Source::open(dirs, LEVELS[0], None)?.contours(grid::NZ)?);
    let sets = LEVELS
        .par_iter()
        .map(|&m| {
            let mut source = Source::open(dirs, m, Some(contours.clone()))?;
            let [x0, y0, x1, y1] = grid::blocks(&grid::NZ, m);
            let step = (((x1 - x0) * (y1 - y0)) as f64).sqrt() as usize / ACROSS + 1;
            let mut tiles = Vec::new();
            for (y, x) in (y0..y1).step_by(step).flat_map(|y| (x0..x1).step_by(step).map(move |x| (y, x))) {
                if let Some(land) = Window::draw(&mut source, x, y, 1, m)? {
                    tiles.extend((0..BLOCK * BLOCK).map(|i| land.tile(x * BLOCK + i % BLOCK, y * BLOCK + i / BLOCK)));
                }
            }
            Ok(tiles)
        })
        .collect::<Result<Vec<_>>>()?;
    // The levels take turns, so that none has the last word.
    let most = sets.iter().map(Vec::len).max().unwrap_or(0);
    let tiles: Vec<_> = (0..most).flat_map(|i| sets.iter().map(move |s| s[i % s.len()].clone())).collect();
    let priors = train(&tiles);
    for (m, set) in LEVELS.iter().zip(&sets) {
        let size = |p| set.par_iter().map(|t| encode_with(t, p).len()).sum::<usize>() / set.len();
        println!("{m} m: {} tiles, {} bytes each, {} with the present ones", set.len(), size(&priors), size(PRIORS));
    }
    std::fs::write(out, priors)?;
    Ok(())
}

/// The blocks of one window. Open sea gives none: the watch paints water where a block is missing.
fn draw(source: &mut Source, bx: i64, by: i64, side: i64, metres_per_px: u32, names: &Names) -> Result<Blocks> {
    let mut out = Vec::new();
    let Some(land) = Window::draw(source, bx, by, side, metres_per_px)? else { return Ok(out) };
    for y in by..by + side {
        for x in bx..bx + side {
            let mut tiles = Vec::new();
            let mut lengths = Vec::new();
            for i in 0..BLOCK * BLOCK {
                let (tx, ty) = (x * BLOCK + i % BLOCK, y * BLOCK + i / BLOCK);
                let coded = encode(&land.tile(tx, ty));
                let start = tiles.len();
                tiles.extend((coded.len() as u16).to_le_bytes());
                tiles.extend(coded);
                for (l, px, py) in names.get(&(tx, ty)).into_iter().flatten() {
                    labels::write(l, *px, *py, &mut tiles);
                }
                lengths.extend(((tiles.len() - start) as u16).to_le_bytes());
            }
            lengths.extend(tiles);
            out.push(((y, x), lengths));
        }
    }
    Ok(out)
}
