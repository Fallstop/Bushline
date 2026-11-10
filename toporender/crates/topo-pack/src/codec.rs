//! Binary form of a scene, split in two: a style block shared by a whole pack
//! (symbols, patterns, fonts, inks), here, and a tile block (the marks in one
//! tile), in `tilecodec`.

use crate::wire::{Reader, Writer};
use anyhow::{Result, bail};
use topo_core::geom::Pt;
use topo_core::ink::InkModel;
use topo_core::path::{Affine, Path, Seg};
use topo_core::scene::*;
use topo_core::style::{Cap, Join, Rgba};

pub use crate::tilecodec::{decode_tile, encode_tile};

const STYLE_MAGIC: &[u8; 4] = b"TPS1";
/// Coordinate step in metres. Half a metre is a seventeenth of a pixel at
/// 300 dpi, well inside the data's accuracy, and keeps most vertex deltas to
/// one byte.
pub const STEP: f64 = 0.5;
/// Glyph outline coordinates are stored in quarter font units.
const GLYPH_SCALE: f64 = 4.0;

/// Most memory a decoded style may take, whatever its block says. A real one
/// decodes to a few megabytes.
const STYLE_MEMORY: usize = 32 << 20;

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

pub(crate) fn rgba(w: &mut Writer, c: Rgba) {
    w.buf.extend_from_slice(&c.0);
}
pub(crate) fn read_rgba(r: &mut Reader) -> Result<Rgba> {
    Ok(Rgba([r.u8()?, r.u8()?, r.u8()?, r.u8()?]))
}

pub(crate) fn stroke(w: &mut Writer, s: &StrokeStyle) {
    rgba(w, s.color);
    w.f32(s.width as f32);
    w.u8(s.cap as u8 | (s.join as u8) << 2);
    w.uint(s.dash.len() as u64);
    s.dash.iter().for_each(|d| w.f32(*d as f32));
    w.f32(s.dash_offset as f32);
}
pub(crate) fn read_stroke(r: &mut Reader) -> Result<StrokeStyle> {
    let color = read_rgba(r)?;
    let width = r.f32()? as f64;
    let cj = r.u8()?;
    let cap = [Cap::Butt, Cap::Round, Cap::Square][(cj & 3).min(2) as usize];
    let join = [Join::Miter, Join::Round, Join::Bevel][(cj >> 2 & 3).min(2) as usize];
    let n = r.count::<f64>()?;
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
    let mut r = Reader::new(&bytes[4..], STYLE_MEMORY);
    let metres_per_mm = r.f64()?;
    let (mut fonts, mut glyph_sets) = (Vec::new(), Vec::new());
    for _ in 0..r.count::<(String, GlyphSet)>()? {
        fonts.push(r.str()?);
        let mut set = GlyphSet { units_per_em: r.f32()?, glyphs: Default::default() };
        for _ in 0..r.count::<(u16, Path, [usize; 2])>()? {
            let id = r.uint()? as u16;
            let mut segs = Vec::new();
            for _ in 0..r.count::<Seg>()? {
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
    for _ in 0..r.count::<Symbol>()? {
        let mut parts = Vec::new();
        for _ in 0..r.count::<SymbolPart>()? {
            let flags = r.u8()?;
            let fill = if flags & 1 != 0 { Some(read_rgba(&mut r)?) } else { None };
            let stroke = if flags & 2 != 0 { Some(read_stroke(&mut r)?) } else { None };
            let mut segs = Vec::new();
            for _ in 0..r.count::<Seg>()? {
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
    for _ in 0..r.count::<Pattern>()? {
        let tile = [r.f32()? as f64, r.f32()? as f64];
        let mut items = Vec::new();
        for _ in 0..r.count::<(u32, Affine)>()? {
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
    for _ in 0..r.count::<(String, Vec<[u8; 3]>, [[u8; 3]; 256])>()? {
        plates.push(r.str()?);
        ramps.push((0..256).map(|_| Ok([r.u8()?, r.u8()?, r.u8()?])).collect::<Result<Vec<_>>>()?);
    }
    let mut assigned = Vec::new();
    for _ in 0..r.count::<([u8; 3], (u8, u8))>()? {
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
