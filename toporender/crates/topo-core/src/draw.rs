//! The drawable parts of a style: draw items, symbols and patterns.

use crate::style::{Blend, Cap, Join};
use serde::Deserialize;

#[derive(Clone, Debug, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Draw {
    /// Global paint order; higher is drawn later (on top).
    pub z: i32,
    #[serde(default)]
    pub blend: Blend,
    #[serde(default)]
    pub line: Option<LineDraw>,
    #[serde(default)]
    pub fill: Option<FillDraw>,
    #[serde(default)]
    pub marker: Option<MarkerDraw>,
    #[serde(default)]
    pub markers: Option<MarkersDraw>,
    #[serde(default)]
    pub text: Option<TextDraw>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct LineDraw {
    pub color: String,
    pub width: f64,
    /// Alternating on/off lengths in mm.
    #[serde(default)]
    pub dash: Vec<f64>,
    #[serde(default)]
    pub dash_offset: f64,
    #[serde(default)]
    pub cap: Cap,
    #[serde(default)]
    pub join: Join,
    /// Parallel offset in mm, positive to the left of the digitised direction.
    #[serde(default)]
    pub offset: f64,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct FillDraw {
    #[serde(default)]
    pub color: Option<String>,
    #[serde(default)]
    pub pattern: Option<String>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct MarkerDraw {
    pub symbol: String,
    #[serde(default = "one")]
    pub scale: f64,
    /// Expression giving the clockwise rotation in degrees; 0 leaves the symbol as drawn.
    #[serde(default)]
    pub angle: Option<String>,
    /// Offset in mm, applied before rotation (x right, y down).
    #[serde(default)]
    pub offset: [f64; 2],
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Placement {
    #[default]
    Interval,
    /// One marker at each end and the rest evenly between, as near `interval` apart as fits.
    Fit,
    Vertex,
    First,
    Last,
    Ends,
    Center,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct MarkersDraw {
    pub symbol: String,
    #[serde(default)]
    pub placement: Placement,
    /// Spacing in mm for `interval` placement.
    #[serde(default)]
    pub interval: f64,
    /// Distance of the first marker from the line start, in mm. Defaults to half the interval.
    #[serde(default)]
    pub start: Option<f64>,
    /// Rotate markers to follow the line (symbol x axis along travel direction).
    #[serde(default = "yes")]
    pub rotate: bool,
    /// Perpendicular offset in mm, positive to the left.
    #[serde(default)]
    pub offset: f64,
    #[serde(default = "one")]
    pub scale: f64,
    /// Take each marker's direction from the chord this many mm either side
    /// of it, so small wiggles in the data do not spin it. 0: the segment's own.
    #[serde(default)]
    pub smooth: f64,
    /// Polygon outlines only: the symbol's depth in mm along its +y. Rings are
    /// turned so +y points into the polygon, and a marker shrinks where the
    /// polygon is too narrow to hold that depth.
    #[serde(default)]
    pub inward: Option<f64>,
    /// With `inward`: where the polygon is narrower than that depth (to a
    /// cut part of its outline, or to halfway across to a drawn one), the
    /// outline moves outward by this many mm and markers keep their size
    /// instead of shrinking.
    #[serde(default)]
    pub narrow: Option<f64>,
    /// Bend the symbol to follow the line instead of placing it rigid: a
    /// symbol point (x, y) lies x mm along the line and y mm to its right.
    /// Stroked parts only, repeated every `interval` (round a ring, stretched
    /// to a whole number of repeats); `smooth` rounds the line's corners.
    #[serde(default)]
    pub bend: bool,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum TextLayout {
    /// The geometry is the text baseline, start to end; text is spaced to fill it.
    /// Multi-line text takes consecutive point pairs, one per line.
    #[default]
    Baseline,
    /// Centred on a point and rotated by `angle`.
    Point,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct TextDraw {
    /// Expression giving the text.
    pub text: String,
    /// Expression giving a key of the style's `fonts` map.
    pub font: String,
    /// Expression giving the em size in mm.
    pub size: String,
    pub color: String,
    #[serde(default)]
    pub layout: TextLayout,
    /// Expression for fitted text. NULL means the label is not fitted to its
    /// baseline (see `align`); a value containing `Character` spreads every
    /// gap of a long baseline; anything else spreads the word gaps.
    #[serde(default)]
    pub fit: Option<String>,
    /// Expression giving `start`, `centre` or `end`: where text that is not
    /// fitted sits on its baseline (rows of a multi-line label, and labels
    /// whose `fit` value is NULL). Default centre.
    #[serde(default)]
    pub align: Option<String>,
    /// Expression: when true, the baseline has one segment per character and
    /// each character is drawn on its own segment.
    #[serde(default)]
    pub chars: Option<String>,
    /// Point layout: expression giving clockwise degrees.
    #[serde(default)]
    pub angle: Option<String>,
    /// Extra letter spacing in mm.
    #[serde(default)]
    pub tracking: f64,
    /// Baseline shift in mm, positive up.
    #[serde(default)]
    pub rise: f64,
    /// Multiplies `size`; calibrates a font against the original type.
    #[serde(default = "one")]
    pub scale: f64,
    /// Margin in mm round each glyph in which the text's own ink is erased
    /// first, so labels clear the linework beneath them.
    #[serde(default)]
    pub halo: f64,
    /// Point layout: shift in paper mm (x right, y down), turned with `angle`.
    #[serde(default)]
    pub offset: [f64; 2],
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SymbolDef {
    /// SVG file name, relative to the symbol directory.
    #[serde(default)]
    pub svg: Option<String>,
    /// Width in mm that the SVG view box is scaled to.
    #[serde(default)]
    pub size: Option<f64>,
    /// Values substituted for `param(fill)` / `param(outline)` / `param(outline-width)` in the SVG.
    #[serde(default)]
    pub fill: Option<String>,
    #[serde(default)]
    pub stroke: Option<String>,
    #[serde(default)]
    pub width: Option<f64>,
    #[serde(default)]
    pub parts: Vec<PartDef>,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct PartDef {
    /// SVG path data in mm.
    #[serde(default)]
    pub d: Option<String>,
    /// `[cx, cy, r]`
    #[serde(default)]
    pub circle: Option<[f64; 3]>,
    /// `[x, y, w, h]`
    #[serde(default)]
    pub rect: Option<[f64; 4]>,
    #[serde(default)]
    pub fill: Option<String>,
    #[serde(default)]
    pub stroke: Option<String>,
    #[serde(default)]
    pub width: Option<f64>,
    #[serde(default)]
    pub cap: Cap,
    #[serde(default)]
    pub join: Join,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct PatternDef {
    /// Repeat size in mm.
    pub tile: [f64; 2],
    pub items: Vec<PatternItem>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct PatternItem {
    pub symbol: String,
    pub at: [f64; 2],
    #[serde(default)]
    pub angle: f64,
    #[serde(default = "one")]
    pub scale: f64,
}

fn one() -> f64 {
    1.0
}
fn yes() -> bool {
    true
}
