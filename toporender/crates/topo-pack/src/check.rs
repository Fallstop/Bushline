//! Validation of decoded blocks. A pack may come over the network, so every
//! index, size and number is checked before a renderer sees it; the renderers
//! index on trust. These checks reject nonsense early and cheaply; the hard
//! limit on how much geometry a tile may become is enforced where it is made,
//! in `topo_gpu::mesh`, because tessellation output cannot be predicted here.

use crate::codec::StyleBlock;
use anyhow::{Result, bail};
use topo_core::ink::MAX_PLATES;
use topo_core::path::Seg;
use topo_core::scene::*;

/// Largest tint raster edge accepted, in samples: within every GPU's texture limit.
const MAX_RASTER: u32 = 2048;
/// Pattern tiles are baked two layers each into one array texture.
const MAX_PATTERNS: usize = 64;
/// Sizes in paper mm beyond these are not map symbology, and renderers
/// tessellate in proportion to them.
const MAX_WIDTH: f64 = 50.0;
const MAX_SYMBOL: f64 = 500.0;
const MAX_GLYPH: f64 = 200.0;
/// Type below this size is invisible; a halo is a fraction of a millimetre.
pub(crate) const MIN_GLYPH: f32 = 0.2;
const MAX_HALO: f32 = 5.0;
/// Marks in one pattern repeat; real stipples have a few dozen.
const MAX_PATTERN_ITEMS: usize = 512;
/// Glyph outlines: a complex glyph is a few hundred segments; a pack uses a
/// few hundred glyphs per face.
const MAX_GLYPH_SEGS: usize = 4000;
const MAX_GLYPHS: usize = 20_000;
/// Budgets per tile, so a small block cannot expand into gigabytes of mesh.
const MAX_POINTS: u64 = 4_000_000;
const MAX_MARK_VERTICES: u64 = 8_000_000;

fn finite(what: &str, v: &[f64]) -> Result<()> {
    if v.iter().all(|x| x.is_finite()) { Ok(()) } else { bail!("{what} is not a finite number") }
}

fn stroke(s: &StrokeStyle) -> Result<()> {
    finite("stroke", &[s.width, s.dash_offset])?;
    finite("dash", &s.dash)?;
    let n = s.dash.len();
    if !(0.0..=MAX_WIDTH).contains(&s.width) || !(n == 0 || n == 2 || n == 4) || s.dash.iter().any(|d| *d < 0.0) || (n > 0 && s.dash.iter().sum::<f64>() <= 0.0)
    {
        bail!("stroke has an unusable width or dash");
    }
    Ok(())
}

pub fn style(s: &StyleBlock) -> Result<()> {
    if !(s.metres_per_mm.is_finite() && s.metres_per_mm > 0.0) {
        bail!("style scale is not usable");
    }
    if s.inks.plates.len() > MAX_PLATES || s.inks.assignments().any(|(_, (plate, _))| plate as usize >= s.inks.plates.len().max(1)) {
        bail!("style refers to an ink plate that does not exist");
    }
    for sym in &s.symbols {
        for part in &sym.parts {
            for seg in &part.path.0 {
                let pts: &[topo_core::geom::Pt] = match seg {
                    Seg::Move(a) | Seg::Line(a) => std::slice::from_ref(a),
                    Seg::Quad(a, b) => &[*a, *b],
                    Seg::Cubic(a, b, c) => &[*a, *b, *c],
                    Seg::Close => &[],
                };
                if pts.iter().any(|p| !(p.x.abs() <= MAX_SYMBOL && p.y.abs() <= MAX_SYMBOL)) {
                    bail!("symbol path is out of range");
                }
            }
            part.stroke.as_ref().map(stroke).transpose()?;
        }
    }
    if s.glyph_sets.len() != s.fonts.len() || s.glyph_sets.iter().map(|g| g.glyphs.len()).sum::<usize>() > MAX_GLYPHS {
        bail!("style has an unusable set of glyphs");
    }
    for set in s.glyph_sets.iter() {
        let upm = set.units_per_em as f64;
        if !(16.0..=65536.0).contains(&upm) {
            bail!("font units per em is out of range");
        }
        for path in set.glyphs.values() {
            let reach = |p: &topo_core::geom::Pt| p.x.abs() <= upm * 8.0 && p.y.abs() <= upm * 8.0;
            let ok = path.0.iter().all(|seg| match seg {
                Seg::Move(a) | Seg::Line(a) => reach(a),
                Seg::Quad(a, b) => reach(a) && reach(b),
                Seg::Cubic(a, b, c) => reach(a) && reach(b) && reach(c),
                Seg::Close => true,
            });
            if path.0.len() > MAX_GLYPH_SEGS || !ok {
                bail!("glyph outline is out of range");
            }
        }
    }
    if s.patterns.len() > MAX_PATTERNS {
        bail!("style has more than {MAX_PATTERNS} patterns");
    }
    for p in &s.patterns {
        finite("pattern", &p.tile)?;
        // A repeat far below a printable size would make renderers loop forever.
        if p.items.len() > MAX_PATTERN_ITEMS
            || p.tile.iter().any(|t| !(0.01..=MAX_SYMBOL).contains(t))
            || p.items.iter().any(|(sym, t)| *sym as usize >= s.symbols.len() || !t.0.iter().all(|v| v.is_finite()))
        {
            bail!("pattern is not usable");
        }
    }
    Ok(())
}

/// Vertices one instance of a symbol may tessellate to, generously.
fn symbol_cost(sym: &Symbol) -> u64 {
    sym.parts.iter().map(|p| p.path.0.len() as u64 * 64).sum::<u64>().max(1)
}

pub fn tile(style: &StyleBlock, scene: &Scene) -> Result<()> {
    let plates = style.inks.plates.len();
    for r in &scene.rasters {
        finite("raster", &[r.origin.x, r.origin.y, r.pixel])?;
        let samples = r.width as u64 * r.height as u64;
        let sized = (1..=MAX_RASTER).contains(&r.width) && (1..=MAX_RASTER).contains(&r.height);
        if r.pixel <= 0.0 || !sized || samples != r.data.len() as u64 || r.plate as usize >= plates {
            bail!("tint raster is not usable");
        }
    }
    let costs: Vec<u64> = style.symbols.iter().map(symbol_cost).collect();
    let (mut points, mut marks) = (0u64, 0u64);
    for item in &scene.items {
        match &item.prim {
            Prim::Fill { paint: Paint::Pattern(p), .. } if *p as usize >= style.patterns.len() => bail!("tile refers to pattern {p}"),
            Prim::Fill { polys, .. } => points += polys.iter().flatten().map(|r| r.len() as u64 + 1).sum::<u64>() + polys.len() as u64,
            Prim::Stroke { stroke: s, lines, .. } => {
                stroke(s)?;
                points += lines.iter().map(|l| l.len() as u64 + 1).sum::<u64>();
            }
            Prim::Markers { symbol, instances } => {
                let ok = |i: &Instance| i.angle.is_finite() && i.scale.is_finite() && i.scale.abs() <= 100.0;
                if *symbol as usize >= style.symbols.len() || !instances.iter().all(ok) {
                    bail!("tile has an unusable marker");
                }
                marks += instances.len() as u64 * costs[*symbol as usize];
            }
            Prim::Glyphs { font, halo, glyphs, .. } => {
                let ok =
                    |g: &Glyph| g.angle.is_finite() && g.size.is_finite() && g.size as f64 <= MAX_GLYPH && g.stretch.is_finite() && g.stretch.abs() <= 100.0;
                if *font as usize >= style.fonts.len() || !(0.0..=MAX_HALO).contains(halo) || !glyphs.iter().all(ok) {
                    bail!("tile has unusable text");
                }
                // A glyph and its halo: a few hundred vertices at most.
                marks += glyphs.len() as u64 * 1024;
            }
            Prim::Raster(i) if *i as usize >= scene.rasters.len() => bail!("tile refers to raster {i}"),
            Prim::Raster(_) => {}
        }
    }
    if points > MAX_POINTS || marks > MAX_MARK_VERTICES {
        bail!("tile is too large to draw ({points} points, about {marks} symbol vertices)");
    }
    Ok(())
}
