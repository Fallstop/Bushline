//! Binary form of a scene, split in two: a style block shared by a whole pack
//! (symbols, patterns, fonts, inks) and a tile block (the marks in one tile).

use crate::wire::{Quant, Reader, Writer};
use anyhow::{Result, bail};
use topo_core::geom::{BBox, Pt};
use topo_core::ink::InkModel;
use topo_core::path::{Affine, Path, Seg};
use topo_core::scene::*;
use topo_core::style::{Blend, Cap, Join, Rgba};

const STYLE_MAGIC: &[u8; 4] = b"TPS1";
const TILE_MAGIC: &[u8; 4] = b"TPT1";
/// Coordinate step in metres. Half a metre is a seventeenth of a pixel at
/// 300 dpi, well inside the data's accuracy, and keeps most vertex deltas to
/// one byte.
pub const STEP: f64 = 0.5;
/// Glyph outline coordinates are stored in quarter font units.
const GLYPH_SCALE: f64 = 4.0;
/// Angles are stored in units of 2*pi / 65536.
const ANGLE: f32 = 65536.0 / std::f32::consts::TAU;

/// Everything a tile needs that does not vary by tile.
#[derive(Clone, Debug, Default)]
pub struct StyleBlock {
    pub metres_per_mm: f64,
    pub fonts: Vec<String>,
    /// Outlines of every glyph the pack's tiles draw, parallel to `fonts`. A
    /// pack carries these, not font files: a font is a program, and outlining
    /// an untrusted one cannot be bounded.
    pub glyph_sets: std::sync::Arc<Vec<GlyphSet>>,
    pub symbols: Vec<Symbol>,
    pub patterns: Vec<Pattern>,
    pub inks: InkModel,
}

impl StyleBlock {
    /// The style of `scene`, with `glyph_sets` covering every tile of the pack.
    pub fn of(scene: &Scene, glyph_sets: Vec<GlyphSet>) -> StyleBlock {
        StyleBlock {
            metres_per_mm: scene.metres_per_mm,
            fonts: scene.fonts.clone(),
            glyph_sets: std::sync::Arc::new(glyph_sets),
            symbols: scene.symbols.clone(),
            patterns: scene.patterns.clone(),
            inks: scene.inks.clone(),
        }
    }

    /// A scene with this style and no marks, e.g. for baking patterns.
    pub fn empty_scene(&self) -> Scene {
        Scene {
            metres_per_mm: self.metres_per_mm,
            symbols: self.symbols.clone(),
            patterns: self.patterns.clone(),
            fonts: self.fonts.clone(),
            glyph_sets: self.glyph_sets.clone(),
            inks: self.inks.clone(),
            ..Scene::default()
        }
    }
}

fn rgba(w: &mut Writer, c: Rgba) {
    w.buf.extend_from_slice(&c.0);
}
fn read_rgba(r: &mut Reader) -> Result<Rgba> {
    Ok(Rgba([r.u8()?, r.u8()?, r.u8()?, r.u8()?]))
}

fn stroke(w: &mut Writer, s: &StrokeStyle) {
    rgba(w, s.color);
    w.f32(s.width as f32);
    w.u8(s.cap as u8 | (s.join as u8) << 2);
    w.uint(s.dash.len() as u64);
    s.dash.iter().for_each(|d| w.f32(*d as f32));
    w.f32(s.dash_offset as f32);
}
fn read_stroke(r: &mut Reader) -> Result<StrokeStyle> {
    let color = read_rgba(r)?;
    let width = r.f32()? as f64;
    let cj = r.u8()?;
    let cap = [Cap::Butt, Cap::Round, Cap::Square][(cj & 3).min(2) as usize];
    let join = [Join::Miter, Join::Round, Join::Bevel][(cj >> 2 & 3).min(2) as usize];
    let n = r.count()?;
    let dash = (0..n).map(|_| Ok(r.f32()? as f64)).collect::<Result<_>>()?;
    Ok(StrokeStyle { color, width, cap, join, dash, dash_offset: r.f32()? as f64 })
}

pub fn encode_style(s: &StyleBlock) -> Vec<u8> {
    let mut w = Writer::default();
    w.buf.extend_from_slice(STYLE_MAGIC);
    w.f64(s.metres_per_mm);
    w.uint(s.fonts.len() as u64);
    for (i, name) in s.fonts.iter().enumerate() {
        w.str(name);
        let empty = GlyphSet::default();
        let set = s.glyph_sets.get(i).unwrap_or(&empty);
        w.f32(set.units_per_em);
        w.uint(set.glyphs.len() as u64);
        for (id, path) in &set.glyphs {
            w.uint(*id as u64);
            w.uint(path.0.len() as u64);
            for seg in &path.0 {
                let (tag, pts): (u8, &[Pt]) = match seg {
                    Seg::Move(a) => (0, std::slice::from_ref(a)),
                    Seg::Line(a) => (1, std::slice::from_ref(a)),
                    Seg::Quad(a, b) => (2, &[*a, *b]),
                    Seg::Cubic(a, b, c) => (3, &[*a, *b, *c]),
                    Seg::Close => (4, &[]),
                };
                w.u8(tag);
                // Font units, in quarters: outlines are on or near whole units.
                pts.iter().for_each(|p| {
                    w.int((p.x * GLYPH_SCALE).round() as i64);
                    w.int((p.y * GLYPH_SCALE).round() as i64);
                });
            }
        }
    }
    w.uint(s.symbols.len() as u64);
    for sym in &s.symbols {
        w.uint(sym.parts.len() as u64);
        for p in &sym.parts {
            w.u8(p.fill.is_some() as u8 | (p.stroke.is_some() as u8) << 1 | (p.even_odd as u8) << 2);
            if let Some(c) = p.fill {
                rgba(&mut w, c);
            }
            if let Some(st) = &p.stroke {
                stroke(&mut w, st);
            }
            w.uint(p.path.0.len() as u64);
            for seg in &p.path.0 {
                let (tag, pts): (u8, &[Pt]) = match seg {
                    Seg::Move(a) => (0, std::slice::from_ref(a)),
                    Seg::Line(a) => (1, std::slice::from_ref(a)),
                    Seg::Quad(a, b) => (2, &[*a, *b]),
                    Seg::Cubic(a, b, c) => (3, &[*a, *b, *c]),
                    Seg::Close => (4, &[]),
                };
                w.u8(tag);
                pts.iter().for_each(|p| {
                    w.f32(p.x as f32);
                    w.f32(p.y as f32);
                });
            }
        }
    }
    w.uint(s.patterns.len() as u64);
    for p in &s.patterns {
        w.f32(p.tile[0] as f32);
        w.f32(p.tile[1] as f32);
        w.uint(p.items.len() as u64);
        for (sym, t) in &p.items {
            w.uint(*sym as u64);
            t.0.iter().for_each(|v| w.f32(*v as f32));
        }
    }
    w.uint(s.inks.plates.len() as u64);
    for (name, ramp) in s.inks.plates.iter().zip(&s.inks.ramps) {
        w.str(name);
        ramp.iter().for_each(|c| w.buf.extend_from_slice(c));
    }
    let assigned: Vec<_> = s.inks.assignments().collect();
    w.uint(assigned.len() as u64);
    for (c, (plate, cov)) in assigned {
        w.buf.extend_from_slice(&[c[0], c[1], c[2], plate, cov]);
    }
    w.buf
}

pub fn decode_style(bytes: &[u8]) -> Result<StyleBlock> {
    if bytes.get(0..4) != Some(STYLE_MAGIC) {
        bail!("not a style block");
    }
    let mut r = Reader::new(&bytes[4..]);
    let metres_per_mm = r.f64()?;
    let (mut fonts, mut glyph_sets) = (Vec::new(), Vec::new());
    for _ in 0..r.count()? {
        fonts.push(r.str()?);
        let mut set = GlyphSet { units_per_em: r.f32()?, glyphs: Default::default() };
        for _ in 0..r.count()? {
            let id = r.uint()? as u16;
            let mut segs = Vec::new();
            for _ in 0..r.count()? {
                let tag = r.u8()?;
                let mut pt = || -> Result<Pt> { Ok(Pt::new(r.int()? as f64 / GLYPH_SCALE, r.int()? as f64 / GLYPH_SCALE)) };
                segs.push(match tag {
                    0 => Seg::Move(pt()?),
                    1 => Seg::Line(pt()?),
                    2 => Seg::Quad(pt()?, pt()?),
                    3 => Seg::Cubic(pt()?, pt()?, pt()?),
                    4 => Seg::Close,
                    t => bail!("bad glyph segment tag {t}"),
                });
            }
            set.glyphs.insert(id, Path(segs));
        }
        glyph_sets.push(set);
    }
    let mut symbols = Vec::new();
    for _ in 0..r.count()? {
        let mut parts = Vec::new();
        for _ in 0..r.count()? {
            let flags = r.u8()?;
            let fill = if flags & 1 != 0 { Some(read_rgba(&mut r)?) } else { None };
            let stroke = if flags & 2 != 0 { Some(read_stroke(&mut r)?) } else { None };
            let mut segs = Vec::new();
            for _ in 0..r.count()? {
                let tag = r.u8()?;
                let mut pt = || -> Result<Pt> { Ok(Pt::new(r.f32()? as f64, r.f32()? as f64)) };
                segs.push(match tag {
                    0 => Seg::Move(pt()?),
                    1 => Seg::Line(pt()?),
                    2 => Seg::Quad(pt()?, pt()?),
                    3 => Seg::Cubic(pt()?, pt()?, pt()?),
                    4 => Seg::Close,
                    t => bail!("bad path segment tag {t}"),
                });
            }
            parts.push(SymbolPart { path: Path(segs), fill, even_odd: flags & 4 != 0, stroke });
        }
        symbols.push(Symbol { parts });
    }
    let mut patterns = Vec::new();
    for _ in 0..r.count()? {
        let tile = [r.f32()? as f64, r.f32()? as f64];
        let mut items = Vec::new();
        for _ in 0..r.count()? {
            let sym = r.uint()? as u32;
            let mut m = [0.0; 6];
            for v in &mut m {
                *v = r.f32()? as f64;
            }
            items.push((sym, Affine(m)));
        }
        patterns.push(Pattern { tile, items });
    }
    let (mut plates, mut ramps) = (Vec::new(), Vec::new());
    for _ in 0..r.count()? {
        plates.push(r.str()?);
        ramps.push((0..256).map(|_| Ok([r.u8()?, r.u8()?, r.u8()?])).collect::<Result<Vec<_>>>()?);
    }
    let mut assigned = Vec::new();
    for _ in 0..r.count()? {
        assigned.push(([r.u8()?, r.u8()?, r.u8()?], (r.u8()?, r.u8()?)));
    }
    let block = StyleBlock {
        metres_per_mm,
        fonts,
        glyph_sets: std::sync::Arc::new(glyph_sets),
        symbols,
        patterns,
        inks: InkModel::from_parts(plates, ramps, assigned),
    };
    crate::check::style(&block)?;
    Ok(block)
}

fn lines(w: &mut Writer, q: &Quant, lines: &[Vec<Pt>]) {
    w.uint(lines.len() as u64);
    for l in lines {
        w.uint(l.len() as u64);
        l.iter().for_each(|p| w.pt(q.q(*p)));
    }
}
fn read_lines(r: &mut Reader, q: &Quant) -> Result<Vec<Vec<Pt>>> {
    (0..r.count()?).map(|_| (0..r.count()?).map(|_| Ok(q.p(r.pt()?))).collect()).collect()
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
        w.bytes(&r.data);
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
    let mut r = Reader::new(&bytes[4..]);
    let q = Quant { origin: Pt::new(r.f64()?, r.f64()?), step: STEP };
    if !(q.origin.x.is_finite() && q.origin.y.is_finite()) {
        bail!("tile origin is not a finite number");
    }
    let mpm = style.metres_per_mm;
    let mut scene = style.empty_scene();
    for _ in 0..r.count()? {
        let origin = Pt::new(r.f64()?, r.f64()?);
        let pixel = r.f64()?;
        let (width, height, plate) = (r.uint()? as u32, r.uint()? as u32, r.u8()?);
        scene.rasters.push(RasterLayer { origin, pixel, width, height, plate, data: r.bytes()?.to_vec() });
    }
    let radius: Vec<f64> = style.symbols.iter().map(Symbol::radius).collect();
    for _ in 0..r.count()? {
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
                let polys: Vec<Vec<Vec<Pt>>> = (0..r.count()?).map(|_| read_lines(&mut r, &q)).collect::<Result<_>>()?;
                (polys.iter().fold(BBox::EMPTY, |b, p| b.union(ring_box(p))), Prim::Fill { polys, paint })
            }
            2 => {
                let stroke = read_stroke(&mut r)?;
                let lines = read_lines(&mut r, &q)?;
                (ring_box(&lines).grow((stroke.width / 2.0 + 0.2) * mpm), Prim::Stroke { lines, closed: flags & 16 != 0, stroke })
            }
            3 => {
                let symbol = r.uint()? as u32;
                let instances: Vec<Instance> =
                    (0..r.count()?).map(|_| Ok(Instance { at: q.p(r.pt()?), angle: r.int()? as f32 / ANGLE, scale: r.f32()? })).collect::<Result<_>>()?;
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
                let mut glyphs: Vec<Glyph> = (0..r.count()?)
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
    Ok(scene)
}
