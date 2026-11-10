//! Cutting a scene down to one tile, and merging its marks so they pack small
//! and draw in few calls.

use topo_core::clip::{line_runs, ring_to_box};
use topo_core::geom::BBox;
use topo_core::scene::*;
use topo_core::style::Blend;

/// Keep only what can paint inside `tile`. Geometry is cut with `margin`
/// metres to spare, so neighbouring tiles overlap slightly rather than gap.
pub fn clip(scene: &Scene, tile: &BBox, margin: f64) -> Scene {
    let mpm = scene.metres_per_mm;
    let keep = tile.grow(margin);
    let mut out = Scene { items: Vec::new(), rasters: Vec::new(), ..scene.clone() };
    let mut raster_ids: Vec<Option<u32>> = vec![None; scene.rasters.len()];
    for item in scene.items.iter().filter(|i| i.bbox.intersects(&keep)) {
        let mut push = |bbox: BBox, prim: Prim| out.items.push(Item { z: item.z, class: item.class, blend: item.blend, bbox, prim });
        match &item.prim {
            Prim::Fill { polys, paint } => {
                let polys: Vec<Vec<Vec<_>>> = polys
                    .iter()
                    .map(|rings| rings.iter().map(|r| ring_to_box(r, &keep)).filter(|r| r.len() >= 3).collect::<Vec<_>>())
                    .filter(|rings: &Vec<Vec<_>>| !rings.is_empty())
                    .collect();
                if !polys.is_empty() {
                    push(BBox::of(polys.iter().flatten().flatten().copied()), Prim::Fill { polys, paint: *paint });
                }
            }
            Prim::Stroke { lines, closed, stroke } => {
                let reach = keep.grow(stroke.width * mpm);
                let dashed = stroke.dash.len() >= 2;
                let mut solid = Vec::new();
                for line in lines {
                    for (run, start) in line_runs(line, *closed, &reach) {
                        let whole = run.len() == line.len();
                        if dashed && !whole {
                            // A run cut out of a dashed line carries its own phase.
                            let mut s = stroke.clone();
                            s.dash_offset += start / mpm;
                            push(BBox::of(run.iter().copied()).grow(stroke.width * mpm), Prim::Stroke { lines: vec![run], closed: false, stroke: s });
                        } else if whole && *closed {
                            push(
                                BBox::of(run.iter().copied()).grow(stroke.width * mpm),
                                Prim::Stroke { lines: vec![run], closed: true, stroke: stroke.clone() },
                            );
                        } else {
                            solid.push(run);
                        }
                    }
                }
                if !solid.is_empty() {
                    push(
                        BBox::of(solid.iter().flatten().copied()).grow(stroke.width * mpm),
                        Prim::Stroke { lines: solid, closed: false, stroke: stroke.clone() },
                    );
                }
            }
            Prim::Markers { symbol, instances } => {
                let r = scene.symbols[*symbol as usize].radius() * mpm;
                let instances: Vec<Instance> = instances.iter().filter(|i| keep.grow(r * i.scale as f64).intersects(&BBox::of([i.at]))).copied().collect();
                if !instances.is_empty() {
                    push(BBox::of(instances.iter().map(|i| i.at)).grow(r), Prim::Markers { symbol: *symbol, instances });
                }
            }
            Prim::Glyphs { font, color, halo, glyphs } => {
                let reach = |g: &Glyph| (g.size as f64 * 1.5 + *halo as f64) * mpm;
                let glyphs: Vec<Glyph> = glyphs.iter().filter(|g| keep.grow(reach(g)).intersects(&BBox::of([g.at]))).copied().collect();
                if !glyphs.is_empty() {
                    let em = glyphs.iter().map(reach).fold(0.0, f64::max);
                    push(BBox::of(glyphs.iter().map(|g| g.at)).grow(em), Prim::Glyphs { font: *font, color: *color, halo: *halo, glyphs });
                }
            }
            Prim::Raster(i) => {
                let id = *raster_ids[*i as usize].get_or_insert_with(|| {
                    out.rasters.push(crop(&scene.rasters[*i as usize], &keep));
                    out.rasters.len() as u32 - 1
                });
                let l = &out.rasters[id as usize];
                let bbox = BBox::new(l.origin.x, l.origin.y - l.height as f64 * l.pixel, l.origin.x + l.width as f64 * l.pixel, l.origin.y);
                out.items.push(Item { z: item.z, class: item.class, blend: item.blend, bbox, prim: Prim::Raster(id) });
            }
        }
    }
    out
}

/// The part of a tint raster covering `keep`, with a sample of slack for interpolation.
fn crop(r: &RasterLayer, keep: &BBox) -> RasterLayer {
    let col = |x: f64| ((x - r.origin.x) / r.pixel).floor() as i64;
    let row = |y: f64| ((r.origin.y - y) / r.pixel).floor() as i64;
    let x0 = (col(keep.min_x) - 1).clamp(0, r.width as i64);
    let x1 = (col(keep.max_x) + 2).clamp(0, r.width as i64);
    let y0 = (row(keep.max_y) - 1).clamp(0, r.height as i64);
    let y1 = (row(keep.min_y) + 2).clamp(0, r.height as i64);
    let (w, h) = ((x1 - x0).max(0) as usize, (y1 - y0).max(0) as usize);
    let mut data = Vec::with_capacity(w * h);
    for y in y0..y1 {
        let at = y as usize * r.width as usize;
        data.extend_from_slice(&r.data[at + x0 as usize..at + x1 as usize]);
    }
    RasterLayer {
        origin: topo_core::geom::Pt::new(r.origin.x + x0 as f64 * r.pixel, r.origin.y - y0 as f64 * r.pixel),
        pixel: r.pixel,
        width: w as u32,
        height: h as u32,
        data,
        plate: r.plate,
    }
}

/// Merge marks that share a style. Overprinted marks commute, so within a run
/// between knock-outs every mark of one style collapses into one item;
/// knock-outs only merge with an identical immediate predecessor.
pub fn compact(scene: &mut Scene) {
    let items = std::mem::take(&mut scene.items);
    let mut out: Vec<Item> = Vec::with_capacity(items.len());
    // Start of the current run of overprinted items in `out`.
    let mut run = 0;
    for item in items {
        // Only overprinted marks commute; knock-outs and erasures are ordered.
        let knock = item.blend != Blend::Multiply;
        let range = if knock { out.len().saturating_sub(1)..out.len() } else { run..out.len() };
        let found = out[range.clone()].iter().position(|o| mergeable(o, &item)).map(|i| range.start + i);
        match found {
            Some(i) => merge(&mut out[i], item),
            None => out.push(item),
        }
        if knock {
            run = out.len();
        }
    }
    scene.items = out;
}

fn mergeable(a: &Item, b: &Item) -> bool {
    if a.z != b.z || a.blend != b.blend {
        return false;
    }
    match (&a.prim, &b.prim) {
        (Prim::Fill { paint: p, .. }, Prim::Fill { paint: q, .. }) => p == q,
        (Prim::Stroke { stroke: s, closed: c, .. }, Prim::Stroke { stroke: t, closed: d, .. }) => s == t && c == d,
        (Prim::Markers { symbol: s, .. }, Prim::Markers { symbol: t, .. }) => s == t,
        (Prim::Glyphs { font: f, color: c, halo: h, .. }, Prim::Glyphs { font: g, color: d, halo: i, .. }) => f == g && c == d && h == i,
        _ => false,
    }
}

fn merge(into: &mut Item, from: Item) {
    into.bbox = into.bbox.union(from.bbox);
    match (&mut into.prim, from.prim) {
        (Prim::Fill { polys: a, .. }, Prim::Fill { polys: b, .. }) => a.extend(b),
        (Prim::Stroke { lines: a, .. }, Prim::Stroke { lines: b, .. }) => a.extend(b),
        (Prim::Markers { instances: a, .. }, Prim::Markers { instances: b, .. }) => a.extend(b),
        (Prim::Glyphs { glyphs: a, .. }, Prim::Glyphs { glyphs: b, .. }) => a.extend(b),
        _ => {}
    }
}
