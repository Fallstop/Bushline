//! Declarative style: what to draw for which features, in paper millimetres at
//! the nominal map scale. Loaded from a directory of YAML files that are merged.

use anyhow::{Context, Result, anyhow, bail};
use serde::Deserialize;
use std::collections::BTreeMap;
use std::path::Path as FsPath;

pub use crate::draw::*;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct Rgba(pub [u8; 4]);

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Blend {
    #[default]
    /// Knock out whatever is underneath, on every plate.
    Normal,
    /// Print over what is there: on its own plate the heavier coverage wins,
    /// and plates multiply together.
    #[serde(alias = "overprint", alias = "darken")]
    Multiply,
    /// Remove the mark's own ink from its plate and leave the other plates
    /// alone: black symbols that clear black linework but not colour.
    Erase,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Cap {
    #[default]
    Butt,
    Round,
    Square,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Join {
    Miter,
    #[default]
    Round,
    Bevel,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Style {
    /// Ground metres per paper millimetre is `scale / 1000`.
    #[serde(default)]
    pub scale: Option<f64>,
    /// Database alias -> GeoPackage path relative to the data directory.
    #[serde(default)]
    pub databases: BTreeMap<String, String>,
    /// The printing inks: name -> full-strength colour (a palette name or hex).
    /// Every colour drawn is treated as a tint of the ink nearest in hue.
    #[serde(default)]
    pub inks: BTreeMap<String, String>,
    #[serde(default)]
    pub palette: BTreeMap<String, String>,
    /// Font key -> file name in the font directory.
    #[serde(default)]
    pub fonts: BTreeMap<String, String>,
    #[serde(default)]
    pub symbols: BTreeMap<String, SymbolDef>,
    #[serde(default)]
    pub patterns: BTreeMap<String, PatternDef>,
    #[serde(default)]
    pub rasters: Vec<RasterDef>,
    #[serde(default)]
    pub layers: Vec<Layer>,
}

/// A single-band tint image (the relief shade) composited at a fixed z.
#[derive(Clone, Debug, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct RasterDef {
    pub id: String,
    pub z: i32,
    #[serde(default)]
    pub blend: Blend,
    /// Per-channel absorption of the ink at full strength: a sample `v` (0-255)
    /// becomes the colour `1 - (1 - v/255) * absorb`.
    pub absorb: [f64; 3],
}

#[derive(Clone, Debug, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Layer {
    pub id: String,
    /// `alias.table`, with the alias defined under `databases`.
    pub source: String,
    /// Layer-wide filter, applied before the rules.
    #[serde(default, rename = "where")]
    pub filter: Option<String>,
    /// By default the first matching rule wins; `all` applies every match.
    #[serde(default)]
    pub all: bool,
    /// Line parts inside any of these shapes are removed.
    #[serde(default)]
    pub cut: Vec<MaskDef>,
    /// Only line parts inside these shapes are kept.
    #[serde(default)]
    pub within: Vec<MaskDef>,
    /// Attributes copied from the nearest feature of another table.
    #[serde(default)]
    pub join: Vec<JoinDef>,
    /// Lines shorter than this (mm) are lengthened about their middle before drawing.
    #[serde(default)]
    pub min_length: f64,
    /// How far (mm) beyond the usual margin this layer's features may draw:
    /// a label can run far from its point, and a tile must fetch every point
    /// whose label reaches it.
    #[serde(default)]
    pub reach: f64,
    /// Points laid along the nearest line of another table, for labels.
    #[serde(default)]
    pub snap: Option<SnapDef>,
    pub rules: Vec<Rule>,
}

/// Copies `columns` from the nearest feature of `source` to each feature of
/// the layer, as new columns named `<prefix><column>` (NULL when none is near).
#[derive(Clone, Debug, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct JoinDef {
    pub source: String,
    #[serde(default, rename = "where")]
    pub filter: Option<String>,
    /// Search distance in mm from the middle of the layer's feature.
    pub radius: f64,
    pub columns: Vec<String>,
    pub prefix: String,
}

/// Lay each point along the nearest line of `source` within `radius` mm,
/// as a stretch `length` mm long (an expression); see `crate::snap`.
#[derive(Clone, Debug, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SnapDef {
    pub source: String,
    #[serde(default, rename = "where")]
    pub filter: Option<String>,
    pub radius: f64,
    pub length: String,
}

/// Shapes taken from another table: its polygons, or boxes around its points.
#[derive(Clone, Debug, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct MaskDef {
    pub source: String,
    #[serde(default, rename = "where")]
    pub filter: Option<String>,
    /// For point tables: a rotated box centred on each point.
    #[serde(default, rename = "box")]
    pub rect: Option<BoxDef>,
    /// For line tables: a band this many mm either side of each line. For
    /// point tables without `box`: a disc of this radius.
    #[serde(default)]
    pub buffer: Option<f64>,
    /// For line tables: lengthen lines shorter than this (mm) first, to match
    /// a layer drawn with the same `min_length`.
    #[serde(default)]
    pub min_length: f64,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct BoxDef {
    /// Expression giving the width in mm.
    pub width: String,
    pub height: f64,
    /// Expression giving clockwise degrees from north-up.
    #[serde(default)]
    pub angle: Option<String>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Rule {
    #[serde(default)]
    pub name: Option<String>,
    #[serde(default)]
    pub when: Option<String>,
    #[serde(default)]
    pub draw: Vec<Draw>,
}

impl Style {
    /// Merge every `*.yaml` in `dir` (sorted by name). Keys must not collide.
    pub fn load_dir(dir: &FsPath) -> Result<Style> {
        let mut files: Vec<_> = std::fs::read_dir(dir)
            .with_context(|| format!("reading style dir {}", dir.display()))?
            .filter_map(|e| e.ok().map(|e| e.path()))
            .filter(|p| p.extension().is_some_and(|x| x == "yaml"))
            .collect();
        files.sort();
        Style::load_files(&files)
    }

    /// Merge the given files, in order. Keys must not collide.
    pub fn load_files(files: &[std::path::PathBuf]) -> Result<Style> {
        let mut out = Style::default();
        for f in files {
            let text = std::fs::read_to_string(f)?;
            let part: Style = serde_yaml_ng::from_str(&text).with_context(|| format!("parsing {}", f.display()))?;
            out.merge(part).with_context(|| format!("merging {}", f.display()))?;
        }
        out.validate()?;
        Ok(out)
    }

    fn merge(&mut self, o: Style) -> Result<()> {
        fn extend<V>(what: &str, into: &mut BTreeMap<String, V>, from: BTreeMap<String, V>) -> Result<()> {
            for (k, v) in from {
                if into.insert(k.clone(), v).is_some() {
                    bail!("duplicate {what} `{k}`");
                }
            }
            Ok(())
        }
        if o.scale.is_some() {
            self.scale = o.scale;
        }
        extend("database", &mut self.databases, o.databases)?;
        extend("ink", &mut self.inks, o.inks)?;
        extend("palette colour", &mut self.palette, o.palette)?;
        extend("font", &mut self.fonts, o.fonts)?;
        extend("symbol", &mut self.symbols, o.symbols)?;
        extend("pattern", &mut self.patterns, o.patterns)?;
        self.rasters.extend(o.rasters);
        self.layers.extend(o.layers);
        Ok(())
    }

    fn validate(&self) -> Result<()> {
        let mut seen = std::collections::BTreeSet::new();
        for l in &self.layers {
            if !seen.insert(&l.id) {
                bail!("duplicate layer id `{}`", l.id);
            }
            for d in l.rules.iter().flat_map(|r| &r.draw) {
                let kinds = [d.line.is_some(), d.fill.is_some(), d.marker.is_some(), d.markers.is_some(), d.text.is_some()];
                if kinds.iter().filter(|k| **k).count() != 1 {
                    bail!("layer `{}`: each draw needs exactly one of line/fill/marker/markers/text", l.id);
                }
                // Both renderers handle exactly these dash shapes.
                if let Some(line) = &d.line {
                    let n = line.dash.len();
                    if !(n == 0 || n == 2 || n == 4) || line.dash.iter().any(|v| !v.is_finite() || *v < 0.0) || (n > 0 && line.dash.iter().sum::<f64>() <= 0.0)
                    {
                        bail!("layer `{}`: dash must be 2 or 4 non-negative lengths with some length in total", l.id);
                    }
                }
                if d.blend == Blend::Erase && d.fill.as_ref().is_some_and(|f| f.pattern.is_some()) {
                    bail!("layer `{}`: a pattern fill cannot use blend erase", l.id);
                }
            }
        }
        Ok(())
    }

    pub fn metres_per_mm(&self) -> f64 {
        self.scale.unwrap_or(50_000.0) / 1000.0
    }

    /// Every colour the style can paint with, independent of what a given map
    /// window contains, so the ink model is the same for every tile.
    pub fn all_colors(&self) -> Vec<Rgba> {
        let mut out: Vec<Rgba> = self.palette.values().chain(self.inks.values()).filter_map(|c| self.color(c).ok()).collect();
        let draws = self.layers.iter().flat_map(|l| &l.rules).flat_map(|r| &r.draw);
        for d in draws {
            let named = [d.line.as_ref().map(|l| &l.color), d.fill.as_ref().and_then(|f| f.color.as_ref()), d.text.as_ref().map(|t| &t.color)];
            out.extend(named.into_iter().flatten().filter_map(|c| self.color(c).ok()));
        }
        for part in self.symbols.values().flat_map(|s| &s.parts) {
            out.extend([&part.fill, &part.stroke].into_iter().flatten().filter_map(|c| self.color(c).ok()));
        }
        out
    }

    /// Resolve a palette name or `#rrggbb[aa]` literal.
    pub fn color(&self, name: &str) -> Result<Rgba> {
        let hex = self.palette.get(name).map_or(name, String::as_str);
        parse_hex(hex).ok_or_else(|| anyhow!("unknown colour `{name}`"))
    }
}

pub fn parse_hex(s: &str) -> Option<Rgba> {
    let h = s.strip_prefix('#')?;
    let byte = |i: usize| u8::from_str_radix(h.get(i..i + 2)?, 16).ok();
    match h.len() {
        6 => Some(Rgba([byte(0)?, byte(2)?, byte(4)?, 255])),
        8 => Some(Rgba([byte(0)?, byte(2)?, byte(4)?, byte(6)?])),
        _ => None,
    }
}
