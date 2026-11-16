//! `topo pack` and `topo gpu`: build tile packs and render from them on the GPU.

use crate::{Session, Target, image, view_for};
use anyhow::{Context, Result};
use rayon::prelude::*;
use std::path::Path;
use std::time::Instant;
use topo_core::geom::{BBox, Pt};
use topo_pack::{Grid, codec, tile};
use topo_raster::Mode;

/// Overlap between neighbouring tiles, in metres: wider than any stroke.
const MARGIN: f64 = 60.0;

pub fn pack(ses: &mut Session, target: &crate::packarea::PackTarget, tile_size: f64, levels: &[u8], out: &Path) -> Result<()> {
    let coverage = target.coverage(ses)?;
    let scene_target = target.scene_target();
    ses.relief.index()?;
    let relief = ses.relief.clone();
    let grid = Grid { origin: Pt::new(0.0, 0.0), tile_size };
    let t0 = Instant::now();
    let mut style_scene = None;
    let mut glyph_sets: Vec<topo_core::scene::GlyphSet> = Vec::new();
    let mut tiles = Vec::new();
    let mut scenes = std::collections::BTreeMap::new();
    let (mut raw_total, mut items_before, mut items_after) = (0usize, 0usize, 0usize);
    // Each worker opens the databases for itself: connections cannot be shared.
    let keys = coverage.tiles(grid)?;
    let env = ses.env.clone();
    let built: Vec<Result<_>> = keys
        .par_iter()
        .map_init(
            || {
                Session::new(&env).map(|mut s| {
                    s.relief = relief.clone();
                    s
                })
            },
            |ses, &(tx, ty)| {
                let ses = ses.as_mut().map_err(|e| anyhow::anyhow!("{e:#}"))?;
                let bbox = grid.bbox(tx, ty);
                let scene = ses.scene_for(&scene_target, bbox.grow(MARGIN))?;
                let mut cut = tile::clip(&scene, &bbox, MARGIN);
                tile::compact(&mut cut);
                Ok(((tx, ty), scene.items.len(), scene.glyph_sets.clone(), cut))
            },
        )
        .collect();
    for tile in built {
        let ((tx, ty), before, sets, cut) = tile?;
        items_before += before;
        items_after += cut.items.len();
        // The pack's glyph outlines are the union over its tiles.
        if glyph_sets.is_empty() {
            glyph_sets = sets.as_ref().clone();
        }
        for (all, tile) in glyph_sets.iter_mut().zip(sets.iter()) {
            all.glyphs.extend(tile.glyphs.iter().map(|(id, path)| (*id, path.clone())));
        }
        style_scene.get_or_insert_with(|| topo_core::scene::Scene { items: Vec::new(), rasters: Vec::new(), ..cut.clone() });
        let bbox = grid.bbox(tx, ty);
        let raw = codec::encode_tile(&cut, Pt::new(bbox.min_x, bbox.min_y));
        raw_total += raw.len();
        tiles.push(((0, tx, ty), raw));
        scenes.insert((tx, ty), cut);
    }
    let base = tiles.len();
    // Each overview level is built from the one below it.
    for level in 1..=levels.iter().copied().max().unwrap_or(0).min(topo_pack::MAX_LEVEL) {
        let px = tile_size / topo_pack::TILE_PIXELS * f64::from(1u32 << (level - 1));
        let mut groups: std::collections::BTreeMap<(i32, i32), Vec<&topo_core::scene::Scene>> = Default::default();
        for ((tx, ty), scene) in &scenes {
            groups.entry((tx.div_euclid(2), ty.div_euclid(2))).or_default().push(scene);
        }
        let built: Vec<((i32, i32), topo_core::scene::Scene)> =
            groups.into_par_iter().filter_map(|(key, children)| Some((key, topo_pack::overview::parent(&children, px)?))).collect();
        scenes = built.into_iter().collect();
        // Levels not asked for are only stepping stones to the next.
        for ((tx, ty), scene) in scenes.iter().filter(|_| levels.contains(&level)) {
            let bbox = grid.at(level).bbox(*tx, *ty);
            let raw = codec::encode_tile(scene, Pt::new(bbox.min_x, bbox.min_y));
            raw_total += raw.len();
            tiles.push(((level, *tx, *ty), raw));
        }
    }
    let style = codec::StyleBlock::of(&style_scene.context("no tiles in the requested area")?, glyph_sets);
    let bytes = topo_pack::write(grid, &style, &tiles)?;
    std::fs::write(out, &bytes)?;
    let km2 = coverage.area() / 1e6;
    println!(
        "{base} tiles of {:.0} km ({km2:.2} km2 land-and-sea coverage) and {} overview tiles in {:.1?}",
        tile_size / 1000.0,
        tiles.len() - base,
        t0.elapsed()
    );
    println!("items {} -> {} after merging", items_before, items_after);
    println!("raw {:.2} MB -> pack {:.2} MB ({:.1} kB per km2)", raw_total as f64 / 1e6, bytes.len() as f64 / 1e6, bytes.len() as f64 / 1e3 / km2);
    Ok(())
}

pub fn gpu(ses: &mut Session, target: &Target, zoom: f64, pack: Option<&Path>, out: &Path) -> Result<()> {
    let (s, win) = ses.sheet(target)?;
    let mpm = ses.style.metres_per_mm();
    let view = view_for(&s, win, zoom, mpm);
    let area = view.ground_bbox(mpm);
    let scene = ses.scene(target, &view)?;
    let cpu = image::rgba_to_rgb(&topo_raster::render(&scene, &view, Mode::Color, &ses.fonts));
    let gpu = topo_gpu::Gpu::headless()?;
    let mut renderer = topo_gpu::Renderer::new(&gpu, wgpu::TextureFormat::Rgba8Unorm, &scene.inks);
    renderer.set_patterns(&gpu, &scene);
    let t0 = Instant::now();
    // Tiles from a pack, or the whole window as one tile straight from the scene.
    let (meshes, scenes): (Vec<topo_gpu::TileMesh>, Vec<topo_core::scene::Scene>) = match pack {
        Some(path) => {
            let bytes = std::fs::read(path).with_context(|| format!("reading {}", path.display()))?;
            let header = topo_pack::read_header(&bytes)?;
            let level = header.level_for(mpm / view.px_per_mm);
            let grid = header.grid.at(level);
            let wanted: Vec<_> = grid
                .cover(&area)
                .context("the view covers too many tiles")?
                .into_iter()
                .filter_map(|(tx, ty)| header.entry(level, tx, ty).map(|e| (*e, grid.bbox(tx, ty))))
                .collect();
            let decoded: Vec<Result<_>> = wanted
                .par_iter()
                .map(|(e, bbox): &(topo_pack::Entry, BBox)| {
                    let scene = header.tile(header.slice(&bytes, e)?)?;
                    Ok((topo_gpu::mesh::build(&scene, Pt::new(bbox.min_x, bbox.min_y), Some(*bbox))?, scene))
                })
                .collect();
            decoded.into_iter().collect::<Result<Vec<_>>>()?.into_iter().unzip()
        }
        None => {
            // Without a pack, cut the scene to the view first: features run far beyond it.
            let mut cut = tile::clip(&scene, &area, MARGIN);
            tile::compact(&mut cut);
            (vec![topo_gpu::mesh::build(&cut, view.origin, None)?], vec![cut])
        }
    };
    let loaded = t0.elapsed();
    let tiles: Vec<topo_gpu::GpuTile> = meshes.iter().zip(&scenes).map(|(m, sc)| renderer.upload(&gpu, m, sc)).collect();
    let refs: Vec<&topo_gpu::GpuTile> = tiles.iter().collect();
    let gview = topo_gpu::View { origin: view.origin, units_per_px: mpm / view.px_per_mm, width: view.width, height: view.height, scale: 1.0 };
    let rgba = topo_gpu::render_rgba(&gpu, &mut renderer, &gview, &refs)?;
    // Time steady-state frames, after the first has warmed the pipelines.
    let frame = topo_gpu::time_frames(&gpu, &mut renderer, &gview, &refs, 200)?;
    let ours = image::rgba_to_rgb(&rgba);
    let (w, h) = (view.width as usize, view.height as usize);
    std::fs::create_dir_all(out)?;
    image::write_png(&out.join("gpu.png"), view.width, view.height, &ours, 3)?;
    image::write_png(&out.join("cpu.png"), view.width, view.height, &cpu, 3)?;
    let (m, mis) = image::metrics(&ours, &cpu, w, h, None, &[]);
    image::write_png(&out.join("gpu-vs-cpu.png"), view.width, view.height, &image::heat(&cpu, &mis), 3)?;
    let tris: usize = meshes.iter().map(|m| m.indices.len() / 3).sum();
    let segs: usize = meshes.iter().map(|m| m.lines.len()).sum();
    let draws: usize = meshes.iter().map(|m| m.cmds.len()).sum();
    let bytes: usize = meshes.iter().map(|m| m.verts.len() * 20 + m.indices.len() * 4 + m.lines.len() * 36).sum();
    println!(
        "{} tile(s): {} triangles, {} line segments, {} draw calls, {:.1} MB of buffers; decoded and meshed in {:.1?}",
        meshes.len(),
        tris,
        segs,
        draws,
        bytes as f64 / 1e6,
        loaded
    );
    println!("frame: {:.2} ms at {}x{} (GPU work complete, no readback)", frame * 1e3, view.width, view.height);
    println!("GPU vs CPU reference: mae {:.2}  bad>32 {:.2}%  bad>64 {:.2}%", m.mae, m.bad32 * 100.0, m.bad64 * 100.0);
    if (zoom - 1.0).abs() < 1e-9 && u64::from(win[0]) + u64::from(win[2]) <= u64::from(s.width) && u64::from(win[1]) + u64::from(win[3]) <= u64::from(s.height)
    {
        let theirs = s.read_rgb(win[0], win[1], win[2], win[3])?;
        let (m, _) = image::metrics(&ours, &theirs, w, h, None, &[]);
        println!("GPU vs LINZ raster:   mae {:.2}  bad>32 {:.2}%  bad>64 {:.2}%", m.mae, m.bad32 * 100.0, m.bad64 * 100.0);
    }
    Ok(())
}

/// Print what a pack holds: per tile, its size and its marks by kind.
pub fn info(path: &Path, detail: bool) -> Result<()> {
    use topo_core::scene::Prim;
    let bytes = std::fs::read(path).with_context(|| format!("reading {}", path.display()))?;
    let header = topo_pack::read_header(&bytes)?;
    println!(
        "{} tiles of {:.0} m; {} symbols, {} patterns, {} fonts, plates {:?}",
        header.tiles.len(),
        header.grid.tile_size,
        header.style.symbols.len(),
        header.style.patterns.len(),
        header.style.fonts.len(),
        header.style.inks.plates
    );
    let mut failed = 0;
    for e in &header.tiles {
        let scene = match header.tile(header.slice(&bytes, e)?) {
            Ok(scene) => scene,
            Err(err) => {
                failed += 1;
                println!("level {} tile {},{}: {:.0} kB, unreadable: {err:#}", e.level, e.tx, e.ty, e.len as f64 / 1e3);
                continue;
            }
        };
        let mut n = [0usize; 5];
        for item in &scene.items {
            let (kind, count) = match &item.prim {
                Prim::Fill { polys, .. } => (0, polys.iter().flatten().map(Vec::len).sum()),
                Prim::Stroke { lines, .. } => (1, lines.iter().map(Vec::len).sum()),
                Prim::Markers { instances, .. } => (2, instances.len()),
                Prim::Glyphs { glyphs, .. } => (3, glyphs.len()),
                Prim::Raster(_) => (4, 1),
            };
            n[kind] += count;
            if detail {
                let b = header.grid.at(e.level).bbox(e.tx, e.ty);
                println!(
                    "    z {:4} {:?} kind {kind} n {count} bbox {:.0},{:.0} .. {:.0},{:.0} (tile-relative)",
                    item.z,
                    item.blend,
                    item.bbox.min_x - b.min_x,
                    item.bbox.min_y - b.min_y,
                    item.bbox.max_x - b.min_x,
                    item.bbox.max_y - b.min_y
                );
            }
        }
        println!(
            "level {} tile {},{}: {:.0} kB, {} items; {} fill vertices, {} line vertices, {} symbols, {} glyphs",
            e.level,
            e.tx,
            e.ty,
            e.len as f64 / 1e3,
            scene.items.len(),
            n[0],
            n[1],
            n[2],
            n[3]
        );
    }
    anyhow::ensure!(failed == 0, "{failed} of {} tiles cannot be read", header.tiles.len());
    Ok(())
}
