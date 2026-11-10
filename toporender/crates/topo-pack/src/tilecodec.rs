//! Tile blocks: the marks of one tile, coordinates quantised and delta coded.

use crate::codec::{STEP, StyleBlock, read_rgba, read_stroke, rgba, stroke};
use crate::wire::{Quant, Reader, Writer};
use anyhow::{Result, bail};
use topo_core::geom::{BBox, Pt};
use topo_core::scene::*;
use topo_core::style::Blend;

const TILE_MAGIC: &[u8; 4] = b"TPT1";
/// Angles are stored in units of 2*pi / 65536.
const ANGLE: f32 = 65536.0 / std::f32::consts::TAU;

/// Most memory a decoded tile may take, whatever its block says. A dense real
/// tile decodes to about ten megabytes.
const TILE_MEMORY: usize = 128 << 20;

fn lines(w: &mut Writer, q: &Quant, lines: &[Vec<Pt>]) {
    w.uint(lines.len() as u64);
    for l in lines {
        w.uint(l.len() as u64);
        l.iter().for_each(|p| w.pt(q.q(*p)));
    }
}
fn read_lines(r: &mut Reader, q: &Quant) -> Result<Vec<Vec<Pt>>> {
    (0..r.count::<Vec<Pt>>()?).map(|_| (0..r.count::<Pt>()?).map(|_| Ok(q.p(r.pt()?))).collect()).collect()
}

/// Encode the marks of `scene`. `origin` anchors the coordinate quantisation.
pub fn encode_tile(scene: &Scene, origin: Pt) -> Vec<u8> {
    let q = Quant { origin, step: STEP };
    let mut w = Writer::default();
    w.buf.extend_from_slice(TILE_MAGIC);
    w.f64(origin.x);
    w.f64(origin.y);
    w.uint(scene.rasters.len() as u64);
    for r in &scene.rasters {
        w.f64(r.origin.x);
        w.f64(r.origin.y);
        w.f64(r.pixel);
        w.uint(r.width as u64);
        w.uint(r.height as u64);
        w.u8(r.plate);
        w.bytes(&crate::predict::encode(&r.data, r.width as usize));
    }
    w.uint(scene.items.len() as u64);
    for item in &scene.items {
        w.int(item.z as i64);
        // Bit 0: knock-out; bit 5: erase.
        let knock = (item.blend == Blend::Normal) as u8 | ((item.blend == Blend::Erase) as u8) << 5;
        match &item.prim {
            Prim::Fill { polys, paint } => {
                match paint {
                    Paint::Solid(c) => {
                        w.u8(knock);
                        rgba(&mut w, *c);
                    }
                    Paint::Pattern(p) => {
                        w.u8(knock | 1 << 1);
                        w.uint(*p as u64);
                    }
                }
                w.uint(polys.len() as u64);
                polys.iter().for_each(|p| lines(&mut w, &q, p));
            }
            Prim::Stroke { lines: l, closed, stroke: s } => {
                w.u8(knock | 2 << 1 | (*closed as u8) << 4);
                stroke(&mut w, s);
                lines(&mut w, &q, l);
            }
            Prim::Markers { symbol, instances } => {
                w.u8(knock | 3 << 1);
                w.uint(*symbol as u64);
                w.uint(instances.len() as u64);
                for i in instances {
                    w.pt(q.q(i.at));
                    w.int((i.angle * ANGLE).round() as i64);
                    w.f32(i.scale);
                }
            }
            Prim::Raster(i) => {
                w.u8(knock | 4 << 1);
                w.uint(*i as u64);
            }
            Prim::Glyphs { font, color, halo, glyphs } => {
                w.u8(knock | 5 << 1);
                w.uint(*font as u64);
                rgba(&mut w, *color);
                w.f32(*halo);
                w.uint(glyphs.len() as u64);
                for g in glyphs {
                    w.uint(g.id as u64);
                    w.pt(q.q(g.at));
                    w.int((g.angle * ANGLE).round() as i64);
                    w.f32(g.size);
                    w.f32(g.stretch);
                }
            }
        }
    }
    w.buf
}

/// Rebuild a scene from a tile block and its pack's style block.
pub fn decode_tile(style: &StyleBlock, bytes: &[u8]) -> Result<Scene> {
    if bytes.get(0..4) != Some(TILE_MAGIC) {
        bail!("not a tile block");
    }
    let mut r = Reader::new(&bytes[4..], TILE_MEMORY);
    let q = Quant { origin: Pt::new(r.f64()?, r.f64()?), step: STEP };
    if !(q.origin.x.is_finite() && q.origin.y.is_finite()) {
        bail!("tile origin is not a finite number");
    }
    let mpm = style.metres_per_mm;
    let mut scene = style.empty_scene();
    for _ in 0..r.count::<RasterLayer>()? {
        let origin = Pt::new(r.f64()?, r.f64()?);
        let pixel = r.f64()?;
        let (width, height, plate) = (r.uint()? as u32, r.uint()? as u32, r.u8()?);
        scene.rasters.push(RasterLayer { origin, pixel, width, height, plate, data: r.bytes()?.to_vec() });
    }
    let radius: Vec<f64> = style.symbols.iter().map(Symbol::radius).collect();
    for _ in 0..r.count::<Item>()? {
        let z = r.int()? as i32;
        let flags = r.u8()?;
        let blend = if flags & 1 != 0 {
            Blend::Normal
        } else if flags & 32 != 0 {
            Blend::Erase
        } else {
            Blend::Multiply
        };
        let ring_box = |l: &[Vec<Pt>]| BBox::of(l.iter().flatten().copied());
        let (bbox, prim) = match flags >> 1 & 7 {
            kind @ (0 | 1) => {
                let paint = if kind == 0 { Paint::Solid(read_rgba(&mut r)?) } else { Paint::Pattern(r.uint()? as u32) };
                let polys: Vec<Vec<Vec<Pt>>> = (0..r.count::<Vec<Vec<Pt>>>()?).map(|_| read_lines(&mut r, &q)).collect::<Result<_>>()?;
                (polys.iter().fold(BBox::EMPTY, |b, p| b.union(ring_box(p))), Prim::Fill { polys, paint })
            }
            2 => {
                let stroke = read_stroke(&mut r)?;
                let lines = read_lines(&mut r, &q)?;
                (ring_box(&lines).grow((stroke.width / 2.0 + 0.2) * mpm), Prim::Stroke { lines, closed: flags & 16 != 0, stroke })
            }
            3 => {
                let symbol = r.uint()? as u32;
                let instances: Vec<Instance> = (0..r.count::<Instance>()?)
                    .map(|_| Ok(Instance { at: q.p(r.pt()?), angle: r.int()? as f32 / ANGLE, scale: r.f32()? }))
                    .collect::<Result<_>>()?;
                let scale = instances.iter().map(|i| i.scale as f64).fold(0.0, f64::max);
                let reach = (radius.get(symbol as usize).copied().unwrap_or(0.0) * scale + 0.2) * mpm;
                (BBox::of(instances.iter().map(|i| i.at)).grow(reach), Prim::Markers { symbol, instances })
            }
            4 => {
                let i = r.uint()? as u32;
                let Some(l) = scene.rasters.get(i as usize) else { bail!("tile refers to raster {i}") };
                (BBox::new(l.origin.x, l.origin.y - l.height as f64 * l.pixel, l.origin.x + l.width as f64 * l.pixel, l.origin.y), Prim::Raster(i))
            }
            5 => {
                let (font, color, halo) = (r.uint()? as u32, read_rgba(&mut r)?, r.f32()?);
                let mut glyphs: Vec<Glyph> = (0..r.count::<Glyph>()?)
                    .map(|_| Ok(Glyph { id: r.uint()? as u16, at: q.p(r.pt()?), angle: r.int()? as f32 / ANGLE, size: r.f32()?, stretch: r.f32()? }))
                    .collect::<Result<_>>()?;
                // Type too small to see is dropped, not an error: real data has a few such labels.
                glyphs.retain(|g| g.size.is_nan() || g.size >= crate::check::MIN_GLYPH);
                let em = glyphs.iter().map(|g| g.size as f64).fold(0.0, f64::max);
                (BBox::of(glyphs.iter().map(|g| g.at)).grow((em * 1.5 + halo as f64) * mpm), Prim::Glyphs { font, color, halo, glyphs })
            }
            k => bail!("bad item kind {k}"),
        };
        scene.items.push(Item { z, class: 0, blend, bbox, prim });
    }
    crate::check::tile(style, &scene)?;
    for raster in &mut scene.rasters {
        crate::predict::decode(&mut raster.data, raster.width as usize);
    }
    Ok(scene)
}
