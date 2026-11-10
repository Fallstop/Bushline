//! Import an SVG symbol as a core `Symbol`, scaled to millimetres and centred
//! on its view box. Handles QGIS `param(...)` placeholders.

use anyhow::{Context, Result};
use std::path::Path as FsPath;
use topo_core::geom::Pt;
use topo_core::path::{Path, Seg};
use topo_core::scene::{StrokeStyle, Symbol, SymbolPart};
use topo_core::style::{Cap, Join, Rgba, Style, SymbolDef};
use usvg::tiny_skia_path::PathSegment;

pub fn load(style: &Style, dir: &FsPath, def: &SymbolDef) -> Result<Symbol> {
    let name = def.svg.as_deref().context("symbol has no svg")?;
    let file = dir.join(name);
    let text = std::fs::read_to_string(&file).with_context(|| format!("reading {}", file.display()))?;
    let hex = |c: &Option<String>| -> Result<Option<String>> {
        Ok(match c {
            Some(c) => {
                let Rgba([r, g, b, _]) = style.color(c)?;
                Some(format!("#{r:02x}{g:02x}{b:02x}"))
            }
            None => None,
        })
    };
    let text = substitute_params(&text, &[("fill", hex(&def.fill)?), ("outline", hex(&def.stroke)?), ("outline-width", def.width.map(|w| w.to_string()))]);
    let tree = usvg::Tree::from_str(&text, &usvg::Options::default()).with_context(|| format!("parsing {}", file.display()))?;
    let (w, h) = (tree.size().width() as f64, tree.size().height() as f64);
    let scale = def.size.unwrap_or(w) / w;
    let mut parts = Vec::new();
    collect(tree.root(), scale, w / 2.0, h / 2.0, &mut parts);
    Ok(Symbol { parts })
}

fn collect(group: &usvg::Group, scale: f64, cx: f64, cy: f64, out: &mut Vec<SymbolPart>) {
    for node in group.children() {
        match node {
            usvg::Node::Group(g) => collect(g, scale, cx, cy, out),
            usvg::Node::Path(p) if p.is_visible() => {
                let t = p.abs_transform();
                let map = |x: f32, y: f32| {
                    let (x, y) = (x as f64, y as f64);
                    let (tx, ty) = (t.sx as f64 * x + t.kx as f64 * y + t.tx as f64, t.ky as f64 * x + t.sy as f64 * y + t.ty as f64);
                    Pt::new((tx - cx) * scale, (ty - cy) * scale)
                };
                let segs = p
                    .data()
                    .segments()
                    .map(|s| match s {
                        PathSegment::MoveTo(a) => Seg::Move(map(a.x, a.y)),
                        PathSegment::LineTo(a) => Seg::Line(map(a.x, a.y)),
                        PathSegment::QuadTo(a, b) => Seg::Quad(map(a.x, a.y), map(b.x, b.y)),
                        PathSegment::CubicTo(a, b, c) => Seg::Cubic(map(a.x, a.y), map(b.x, b.y), map(c.x, c.y)),
                        PathSegment::Close => Seg::Close,
                    })
                    .collect();
                let rgba = |paint: &usvg::Paint, opacity: f32| match paint {
                    usvg::Paint::Color(c) => Some(Rgba([c.red, c.green, c.blue, (opacity * 255.0).round() as u8])),
                    _ => None,
                };
                let fill = p.fill().and_then(|f| rgba(f.paint(), f.opacity().get()));
                let even_odd = p.fill().is_some_and(|f| f.rule() == usvg::FillRule::EvenOdd);
                // Stroke width follows the transform's uniform scale.
                let ts = ((t.sx * t.sy - t.kx * t.ky).abs() as f64).sqrt();
                let stroke = p.stroke().and_then(|s| {
                    Some(StrokeStyle {
                        color: rgba(s.paint(), s.opacity().get())?,
                        width: s.width().get() as f64 * ts * scale,
                        cap: match s.linecap() {
                            usvg::LineCap::Butt => Cap::Butt,
                            usvg::LineCap::Round => Cap::Round,
                            usvg::LineCap::Square => Cap::Square,
                        },
                        join: match s.linejoin() {
                            usvg::LineJoin::Round => Join::Round,
                            usvg::LineJoin::Bevel => Join::Bevel,
                            _ => Join::Miter,
                        },
                        dash: Vec::new(),
                        dash_offset: 0.0,
                    })
                });
                out.push(SymbolPart { path: Path(segs), fill, even_odd, stroke });
            }
            _ => {}
        }
    }
}

/// Replace `param(name) default` attribute values with the supplied value, or
/// with the default when none is supplied.
fn substitute_params(svg: &str, values: &[(&str, Option<String>)]) -> String {
    let mut out = String::with_capacity(svg.len());
    let mut rest = svg;
    while let Some(i) = rest.find("param(") {
        out.push_str(&rest[..i]);
        let after = &rest[i + 6..];
        let Some(close) = after.find(')') else { break };
        let name = &after[..close];
        let tail = &after[close + 1..];
        // The default runs to the end of the attribute value or CSS declaration.
        let end = tail.find(['"', '\'', ';']).unwrap_or(tail.len());
        let default = tail[..end].trim();
        let value = values.iter().find(|(n, _)| *n == name).and_then(|(_, v)| v.clone());
        out.push_str(&value.unwrap_or_else(|| if default.is_empty() { "none".into() } else { default.to_string() }));
        rest = &tail[end..];
    }
    out.push_str(rest);
    out
}
