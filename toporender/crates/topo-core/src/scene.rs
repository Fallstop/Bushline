//! Display list: the backend-neutral output of applying a style to features.
//! Geometry stays in ground metres; sizes (widths, symbols) stay in paper mm.

use crate::expr::Value;
use crate::geom::{BBox, Geometry, Pt};
use crate::path::{Affine, Path};
use crate::style::{Blend, Cap, Join, Rgba, Style, SymbolDef};
use anyhow::{Result, anyhow};

#[derive(Clone, Debug, PartialEq)]
pub struct StrokeStyle {
    pub color: Rgba,
    pub width: f64,
    pub cap: Cap,
    pub join: Join,
    pub dash: Vec<f64>,
    pub dash_offset: f64,
}

#[derive(Clone, Debug)]
pub struct SymbolPart {
    pub path: Path,
    pub fill: Option<Rgba>,
    pub even_odd: bool,
    pub stroke: Option<StrokeStyle>,
}

#[derive(Clone, Debug, Default)]
pub struct Symbol {
    pub parts: Vec<SymbolPart>,
}

#[derive(Clone, Debug)]
pub struct Pattern {
    pub tile: [f64; 2],
    /// Symbol index and its placement within the tile (mm).
    pub items: Vec<(u32, Affine)>,
}

#[derive(Clone, Copy, Debug)]
pub struct Instance {
    pub at: Pt,
    /// Clockwise radians on paper.
    pub angle: f32,
    pub scale: f32,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Paint {
    Solid(Rgba),
    Pattern(u32),
}

#[derive(Clone, Debug)]
pub enum Prim {
    Fill {
        polys: Vec<Vec<Vec<Pt>>>,
        paint: Paint,
    },
    Stroke {
        lines: Vec<Vec<Pt>>,
        closed: bool,
        stroke: StrokeStyle,
    },
    Markers {
        symbol: u32,
        instances: Vec<Instance>,
    },
    /// Index into `Scene::rasters`.
    Raster(u32),
    /// Positioned glyphs of `Scene::fonts[font]`. `halo` (mm) first erases the
    /// text's ink in a margin round every glyph.
    Glyphs {
        font: u32,
        color: Rgba,
        halo: f32,
        glyphs: Vec<Glyph>,
    },
}

/// Glyph outlines of one font, in font units with y up.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct GlyphSet {
    pub units_per_em: f32,
    pub glyphs: std::collections::BTreeMap<u16, Path>,
}

#[derive(Clone, Copy, Debug)]
pub struct Glyph {
    pub id: u16,
    /// Ground position of the glyph origin (on the baseline).
    pub at: Pt,
    /// Clockwise radians on paper.
    pub angle: f32,
    /// Em size in mm.
    pub size: f32,
    /// Horizontal scale of the glyph, for type condensed to fit its baseline.
    pub stretch: f32,
}

/// A georeferenced single-band tint image (the relief shade).
#[derive(Clone, Debug)]
pub struct RasterLayer {
    /// NZTM position of the top-left corner of sample (0, 0).
    pub origin: Pt,
    /// Ground metres per sample.
    pub pixel: f64,
    pub width: u32,
    pub height: u32,
    /// Samples; ink coverage is `255 - sample`.
    pub data: Vec<u8>,
    /// Plate this tint prints on.
    pub plate: u8,
}

#[derive(Clone, Debug)]
pub struct Item {
    pub z: i32,
    /// Index into `Scene::classes`, for attributing pixels to style rules.
    pub class: u32,
    pub blend: Blend,
    /// Conservative ground extent including stroke width and symbol size.
    pub bbox: BBox,
    pub prim: Prim,
}

#[derive(Clone, Debug, Default)]
pub struct Scene {
    pub metres_per_mm: f64,
    pub items: Vec<Item>,
    pub symbols: Vec<Symbol>,
    pub patterns: Vec<Pattern>,
    pub rasters: Vec<RasterLayer>,
    /// Font keys (see the style's `fonts`), indexed by `Prim::Glyphs::font`.
    pub fonts: Vec<String>,
    /// Outlines of every glyph the scene draws, one set per font. A scene (and
    /// a pack built from it) carries these rather than font files, so nothing
    /// downstream parses a font.
    pub glyph_sets: std::sync::Arc<Vec<GlyphSet>>,
    pub classes: Vec<String>,
    pub inks: crate::ink::InkModel,
}

pub struct Feature {
    pub geom: Geometry,
    pub values: Vec<Value>,
}

pub struct Table {
    pub columns: Vec<String>,
    pub rows: Vec<Feature>,
}

pub trait FeatureSource {
    /// Features of `db.table` intersecting `bbox` (NZTM metres), geometry in NZTM.
    fn query(&mut self, db: &str, table: &str, bbox: BBox) -> Result<Table>;
}

/// Samples of a tint raster, before it is assigned a plate.
pub struct TintData {
    /// NZTM position of the top-left corner of sample (0, 0).
    pub origin: Pt,
    /// Ground metres per sample.
    pub pixel: f64,
    pub width: u32,
    pub height: u32,
    pub data: Vec<u8>,
}

/// Supplies the tint images a style refers to, e.g. the relief shade.
pub trait RasterSource {
    /// Samples for raster `id` covering `bbox`; `None` when there is no data there.
    fn load(&mut self, id: &str, bbox: BBox) -> Result<Option<TintData>>;
}

impl Symbol {
    /// Build a symbol from inline `parts`. SVG-backed symbols go through `svg`.
    pub fn from_def(style: &Style, def: &SymbolDef, svg: &dyn Fn(&SymbolDef) -> Result<Symbol>) -> Result<Symbol> {
        if def.svg.is_some() {
            return svg(def);
        }
        let mut parts = Vec::new();
        for p in &def.parts {
            let path = match (&p.d, p.circle, p.rect) {
                (Some(d), None, None) => Path::parse_svg(d)?,
                (None, Some([cx, cy, r]), None) => Path::circle(cx, cy, r),
                (None, None, Some([x, y, w, h])) => Path::rect(x, y, w, h),
                _ => return Err(anyhow!("symbol part needs exactly one of d/circle/rect")),
            };
            let fill = p.fill.as_deref().map(|c| style.color(c)).transpose()?;
            let stroke = match &p.stroke {
                Some(c) => {
                    Some(StrokeStyle { color: style.color(c)?, width: p.width.unwrap_or(0.1), cap: p.cap, join: p.join, dash: Vec::new(), dash_offset: 0.0 })
                }
                None => None,
            };
            parts.push(SymbolPart { path, fill, even_odd: false, stroke });
        }
        Ok(Symbol { parts })
    }

    /// Radius in mm of a circle about the anchor containing the whole symbol.
    pub fn radius(&self) -> f64 {
        use crate::path::Seg;
        let mut r: f64 = 0.0;
        for part in &self.parts {
            let w = part.stroke.as_ref().map_or(0.0, |s| s.width / 2.0);
            for seg in &part.path.0 {
                let pts: &[Pt] = match seg {
                    Seg::Move(p) | Seg::Line(p) => &[*p],
                    Seg::Quad(a, p) => &[*a, *p],
                    Seg::Cubic(a, b, p) => &[*a, *b, *p],
                    Seg::Close => &[],
                };
                for p in pts {
                    r = r.max(p.x.hypot(p.y) + w);
                }
            }
        }
        r
    }
}
