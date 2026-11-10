//! Validation of decoded blocks. A pack may come over the network, so every
//! index, size and number is checked before a renderer sees it; the renderers
//! index and allocate on trust.

use crate::codec::StyleBlock;
use anyhow::{Result, bail};
use topo_core::ink::MAX_PLATES;
use topo_core::path::Seg;
use topo_core::scene::*;

/// Largest tint raster edge accepted, in samples.
const MAX_RASTER: u32 = 8192;

fn finite(what: &str, v: &[f64]) -> Result<()> {
    if v.iter().all(|x| x.is_finite()) { Ok(()) } else { bail!("{what} is not a finite number") }
}

fn stroke(s: &StrokeStyle) -> Result<()> {
    finite("stroke", &[s.width, s.dash_offset])?;
    finite("dash", &s.dash)?;
    let n = s.dash.len();
    if s.width < 0.0 || !(n == 0 || n == 2 || n == 4) || s.dash.iter().any(|d| *d < 0.0) || (n > 0 && s.dash.iter().sum::<f64>() <= 0.0) {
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
                finite("symbol path", &pts.iter().flat_map(|p| [p.x, p.y]).collect::<Vec<_>>())?;
            }
            part.stroke.as_ref().map(stroke).transpose()?;
        }
    }
    for p in &s.patterns {
        finite("pattern", &p.tile)?;
        // A repeat far below a printable size would make renderers loop forever.
        if p.tile.iter().any(|t| *t < 0.01) || p.items.iter().any(|(sym, t)| *sym as usize >= s.symbols.len() || !t.0.iter().all(|v| v.is_finite())) {
            bail!("pattern is not usable");
        }
    }
    Ok(())
}

pub fn tile(style: &StyleBlock, scene: &Scene) -> Result<()> {
    let plates = style.inks.plates.len();
    for r in &scene.rasters {
        finite("raster", &[r.origin.x, r.origin.y, r.pixel])?;
        let samples = r.width as u64 * r.height as u64;
        if r.pixel <= 0.0 || r.width > MAX_RASTER || r.height > MAX_RASTER || samples != r.data.len() as u64 || r.plate as usize >= plates {
            bail!("tint raster is not usable");
        }
    }
    for item in &scene.items {
        match &item.prim {
            Prim::Fill { paint: Paint::Pattern(p), .. } if *p as usize >= style.patterns.len() => bail!("tile refers to pattern {p}"),
            Prim::Fill { .. } => {}
            Prim::Stroke { stroke: s, .. } => stroke(s)?,
            Prim::Markers { symbol, instances } => {
                if *symbol as usize >= style.symbols.len() || instances.iter().any(|i| !(i.angle.is_finite() && i.scale.is_finite())) {
                    bail!("tile has an unusable marker");
                }
            }
            Prim::Glyphs { font, halo, glyphs, .. } => {
                let ok = |g: &Glyph| g.angle.is_finite() && g.size.is_finite() && g.size > 0.0 && g.stretch.is_finite();
                if *font as usize >= style.fonts.len() || !halo.is_finite() || !glyphs.iter().all(ok) {
                    bail!("tile has unusable text");
                }
            }
            Prim::Raster(i) if *i as usize >= scene.rasters.len() => bail!("tile refers to raster {i}"),
            Prim::Raster(_) => {}
        }
    }
    Ok(())
}
