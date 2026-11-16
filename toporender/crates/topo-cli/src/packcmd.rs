//! `topo gpu` and `topo pack-info`: render from tile packs on the GPU and describe them.

use crate::{Session, Target, image, view_for};
use anyhow::{Context, Result};
use rayon::prelude::*;
use std::path::Path;
use std::time::Instant;
use topo_core::geom::{BBox, Pt};
use topo_pack::tile;
use topo_raster::Mode;

/// Overlap between neighbouring tiles, in metres: wider than any stroke.
const MARGIN: f64 = 60.0;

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
