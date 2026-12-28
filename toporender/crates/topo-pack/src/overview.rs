//! Overview levels. A parent tile is its four children with everything too
//! fine to see at the parent's scale removed, so a zoomed-out view draws a
//! few light tiles instead of hundreds of full ones.

use topo_core::geom::{BBox, Pt};
use topo_core::scene::{Item, Paint, Prim, RasterLayer, Scene};

/// Lines thinner than this many pixels at the level's finest scale are left out.
const MIN_WIDTH: f64 = 0.3;
/// Type whose em is under this many pixels cannot be read and is left out.
const MIN_EM: f64 = 6.0;
/// Vertices may move by this fraction of a pixel.
const TOLERANCE: f64 = 0.35;

/// Build a parent tile from its children. `px` is the ground size of a pixel
/// at the finest scale the parent is drawn at.
pub fn parent(children: &[&Scene], px: f64) -> Option<Scene> {
    let first = children.first()?;
    let mpm = first.metres_per_mm;
    let radius: Vec<f64> = first.symbols.iter().map(|s| s.radius() * mpm).collect();
    let mut out = Scene { items: Vec::new(), rasters: Vec::new(), ..(*first).clone() };
    let mut tint: Option<Item> = None;
    for child in children {
        for item in &child.items {
            match &item.prim {
                Prim::Raster(_) => tint = tint.or_else(|| Some(item.clone())),
                _ => out.items.extend(thin(item, px, mpm, &radius)),
            }
        }
    }
    if let (Some(mut item), Some(layer)) = (tint, mosaic(children)) {
        item.bbox =
            BBox::new(layer.origin.x, layer.origin.y - layer.height as f64 * layer.pixel, layer.origin.x + layer.width as f64 * layer.pixel, layer.origin.y);
        item.prim = Prim::Raster(0);
        out.rasters.push(layer);
        out.items.push(item);
    }
    // Children are each in stacking order; a stable sort keeps that across them.
    out.items.sort_by_key(|i| i.z);
    crate::tile::compact(&mut out);
    Some(out)
}

fn extent(pts: &[Pt]) -> f64 {
    let b = BBox::of(pts.iter().copied());
    (b.max_x - b.min_x).hypot(b.max_y - b.min_y)
}

/// A mark in no colour, which is there for a reader of the full detail and not for the eye.
fn unseen(prim: &Prim) -> bool {
    match prim {
        Prim::Fill { paint: Paint::Solid(c), .. } => c.0[3] == 0,
        Prim::Stroke { stroke, .. } => stroke.color.0[3] == 0,
        _ => false,
    }
}

/// The item with detail under a pixel removed, or nothing if none is left.
fn thin(item: &Item, px: f64, mpm: f64, radius: &[f64]) -> Option<Item> {
    if unseen(&item.prim) {
        return None;
    }
    let tol = TOLERANCE * px;
    let prim = match &item.prim {
        Prim::Fill { polys, paint } => {
            let polys: Vec<Vec<Vec<Pt>>> = polys
                .iter()
                .filter(|p| p.first().is_some_and(|outer| extent(outer) >= px))
                .map(|p| p.iter().filter(|ring| extent(ring) >= px).map(|ring| simplify(ring, tol)).filter(|ring| ring.len() >= 3).collect::<Vec<_>>())
                .filter(|p: &Vec<Vec<Pt>>| !p.is_empty())
                .collect();
            (!polys.is_empty()).then_some(Prim::Fill { polys, paint: *paint })
        }
        Prim::Stroke { lines, closed, stroke } => {
            if stroke.width * mpm < MIN_WIDTH * px {
                return None;
            }
            let lines: Vec<Vec<Pt>> = lines.iter().filter(|l| extent(l) >= px).map(|l| simplify(l, tol)).collect();
            (!lines.is_empty()).then_some(Prim::Stroke { lines, closed: *closed, stroke: stroke.clone() })
        }
        Prim::Markers { symbol, instances } => {
            let r = radius.get(*symbol as usize).copied().unwrap_or(0.0);
            let instances: Vec<_> = instances.iter().filter(|i| 2.0 * r * i.scale as f64 >= px).cloned().collect();
            (!instances.is_empty()).then_some(Prim::Markers { symbol: *symbol, instances })
        }
        Prim::Glyphs { font, color, halo, glyphs } => {
            let glyphs: Vec<_> = glyphs.iter().filter(|g| g.size as f64 * mpm >= MIN_EM * px).cloned().collect();
            (!glyphs.is_empty()).then_some(Prim::Glyphs { font: *font, color: *color, halo: *halo, glyphs })
        }
        Prim::Raster(_) => None,
    }?;
    Some(Item { prim, ..item.clone() })
}

/// Push the edges along which `tile`'s fills were cut out to `reach` metres
/// beyond the tile. Full-detail tiles are cut a few metres past their box;
/// at an overview's scale that is under a pixel, and the tile's last row of
/// pixels would be only partly filled, a visible seam. Only runs of vertices
/// on a cut line outside the tile move, and the points where the shape
/// crosses the cut line stay, so nothing inside the tile changes.
pub fn widen_edges(scene: &mut Scene, tile: &BBox, reach: f64) {
    for item in &mut scene.items {
        let Prim::Fill { polys, .. } = &mut item.prim else { continue };
        for ring in polys.iter_mut().flatten() {
            for side in 0..4 {
                widen(ring, side, tile, reach);
            }
        }
    }
}

/// `widen_edges` for one side of the tile: 0 west, 1 east, 2 south, 3 north.
fn widen(ring: &mut Vec<Pt>, side: usize, tile: &BBox, reach: f64) {
    let coord = |p: &Pt| if side < 2 { p.x } else { p.y };
    let set = |p: Pt, v: f64| if side < 2 { Pt::new(v, p.y) } else { Pt::new(p.x, v) };
    let closed = ring.len() > 1 && ring.first() == ring.last();
    let n = ring.len() - usize::from(closed);
    if n < 3 {
        return;
    }
    // The cut line is the ring's extreme on this side, when that lies outside
    // the tile and short of `reach`.
    let (edge, dir) = match side {
        0 => (tile.min_x, -1.0),
        1 => (tile.max_x, 1.0),
        2 => (tile.min_y, -1.0),
        _ => (tile.max_y, 1.0),
    };
    let line = ring[..n].iter().map(|p| coord(p) * dir).fold(f64::NEG_INFINITY, f64::max) * dir;
    let target = edge + dir * reach;
    if (line - edge) * dir <= 0.0 || (target - line) * dir <= 0.0 {
        return;
    }
    let on = |p: &Pt| (coord(p) - line).abs() < 1e-6;
    if ring[..n].iter().all(on) {
        return;
    }
    let mut out = Vec::with_capacity(n + 4);
    for i in 0..n {
        let v = ring[i];
        if !on(&v) {
            out.push(v);
            continue;
        }
        let (prev, next) = (on(&ring[(i + n - 1) % n]), on(&ring[(i + 1) % n]));
        match (prev, next) {
            (true, true) => out.push(set(v, target)),
            (false, true) => out.extend([v, set(v, target)]),
            (true, false) => out.extend([set(v, target), v]),
            (false, false) => out.push(v),
        }
    }
    if closed {
        out.push(out[0]);
    }
    *ring = out;
}

/// Douglas-Peucker: the fewest of `line`'s vertices that stay within `tol` of it.
pub fn simplify(line: &[Pt], tol: f64) -> Vec<Pt> {
    if line.len() < 3 {
        return line.to_vec();
    }
    let mut keep = vec![false; line.len()];
    (keep[0], keep[line.len() - 1]) = (true, true);
    let mut stack = vec![(0, line.len() - 1)];
    while let Some((a, b)) = stack.pop() {
        let (p, q) = (line[a], line[b]);
        let (dx, dy) = (q.x - p.x, q.y - p.y);
        let len2 = dx * dx + dy * dy;
        let (mut worst, mut at) = (0.0, a);
        for (i, v) in line.iter().enumerate().take(b).skip(a + 1) {
            // A closed ring's ends coincide; then distance is to that point.
            let t = if len2 > 0.0 { (((v.x - p.x) * dx + (v.y - p.y) * dy) / len2).clamp(0.0, 1.0) } else { 0.0 };
            let d = (v.x - p.x - t * dx).hypot(v.y - p.y - t * dy);
            if d > worst {
                (worst, at) = (d, i);
            }
        }
        if worst > tol {
            keep[at] = true;
            stack.extend([(a, at), (at, b)]);
        }
    }
    line.iter().zip(keep).filter_map(|(p, k)| k.then_some(*p)).collect()
}

/// The children's tint rasters as one raster at half their resolution.
fn mosaic(children: &[&Scene]) -> Option<RasterLayer> {
    let layers: Vec<&RasterLayer> = children.iter().flat_map(|c| c.rasters.iter()).filter(|r| r.width > 0 && r.height > 0).collect();
    let first = layers.first()?;
    let pixel = first.pixel * 2.0;
    let edge = |r: &RasterLayer| (r.origin.x, r.origin.y - r.height as f64 * r.pixel, r.origin.x + r.width as f64 * r.pixel, r.origin.y);
    let all = layers.iter().map(|r| edge(r)).fold((f64::MAX, f64::MAX, f64::MIN, f64::MIN), |a, b| (a.0.min(b.0), a.1.min(b.1), a.2.max(b.2), a.3.max(b.3)));
    let (width, height) = (((all.2 - all.0) / pixel).ceil() as usize, ((all.3 - all.1) / pixel).ceil() as usize);
    if width == 0 || height == 0 || width > 2048 || height > 2048 {
        return None;
    }
    // Each new sample averages the 2x2 old samples under it, from whichever child has them.
    let sample = |x: f64, y: f64| -> Option<f64> {
        layers.iter().find_map(|r| {
            let (c, row) = (((x - r.origin.x) / r.pixel).floor(), ((r.origin.y - y) / r.pixel).floor());
            (c >= 0.0 && row >= 0.0 && c < r.width as f64 && row < r.height as f64).then(|| r.data[row as usize * r.width as usize + c as usize] as f64)
        })
    };
    let mut data = Vec::with_capacity(width * height);
    for row in 0..height {
        for col in 0..width {
            let (x, y) = (all.0 + col as f64 * pixel, all.3 - row as f64 * pixel);
            let q = first.pixel / 2.0;
            let got: Vec<f64> = [(q, q), (3.0 * q, q), (q, 3.0 * q), (3.0 * q, 3.0 * q)].iter().filter_map(|(dx, dy)| sample(x + dx, y - dy)).collect();
            // No relief here (sea, or outside the pack): no ink.
            data.push(if got.is_empty() { 255 } else { (got.iter().sum::<f64>() / got.len() as f64).round() as u8 });
        }
    }
    Some(RasterLayer { origin: Pt::new(all.0, all.3), pixel, width: width as u32, height: height as u32, data, plate: first.plate })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cut_edges_move_out_and_crossings_stay() {
        // A square cut 1 m west of a tile whose west edge is x = 0.
        let tile = BBox::new(0.0, 0.0, 10.0, 10.0);
        let ring = [(-1.0, 2.0), (5.0, 2.0), (5.0, 8.0), (-1.0, 8.0)].map(|(x, y)| Pt::new(x, y)).to_vec();
        let item = Item {
            z: 0,
            class: 0,
            blend: topo_core::style::Blend::Normal,
            bbox: tile,
            prim: Prim::Fill { polys: vec![vec![ring]], paint: Paint::Solid(topo_core::style::Rgba([0, 0, 0, 255])) },
        };
        let mut scene = Scene { items: vec![item], ..Scene::default() };
        widen_edges(&mut scene, &tile, 50.0);
        let Prim::Fill { polys, .. } = &scene.items[0].prim else { unreachable!() };
        let got: Vec<(f64, f64)> = polys[0][0].iter().map(|p| (p.x, p.y)).collect();
        assert_eq!(got, vec![(-50.0, 2.0), (-1.0, 2.0), (5.0, 2.0), (5.0, 8.0), (-1.0, 8.0), (-50.0, 8.0)]);
    }

    #[test]
    fn simplify_keeps_corners_and_drops_wiggles() {
        let line: Vec<Pt> = [(0.0, 0.0), (10.0, 0.2), (20.0, -0.2), (30.0, 0.0), (30.0, 30.0)].map(|(x, y)| Pt::new(x, y)).to_vec();
        let out = simplify(&line, 1.0);
        assert_eq!(out.len(), 3);
        assert_eq!((out[1].x, out[1].y), (30.0, 0.0));
        // A ring keeps its shape though its ends coincide.
        let ring: Vec<Pt> = [(0.0, 0.0), (10.0, 0.0), (10.0, 10.0), (0.0, 10.0), (0.0, 0.0)].map(|(x, y)| Pt::new(x, y)).to_vec();
        assert_eq!(simplify(&ring, 1.0).len(), 5);
    }
}
