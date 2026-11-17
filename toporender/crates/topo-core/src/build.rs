//! Applies a style to features, producing the scene.

use crate::clip::{self, Mask};
use crate::expr::{Expr, Value};
use crate::geom::{BBox, Geometry, Pt, SegmentGrid, centroid, inward_rings, line_length, offset_line, point_at};
use crate::masks::{masks, split_source};
use crate::path::Affine;
use crate::scene::*;
use crate::style::{Blend, Draw, Layer, Placement, Rgba, Style, SymbolDef, TextLayout};
use crate::text::{self, Fit};
use anyhow::{Context, Result, anyhow};
use std::collections::BTreeMap;
use ttf_parser::Face;

pub struct Inputs<'a> {
    pub source: &'a mut dyn FeatureSource,
    pub rasters: &'a mut dyn RasterSource,
    /// Loads an SVG-backed symbol.
    pub svg: &'a dyn Fn(&SymbolDef) -> Result<Symbol>,
    /// Font file bytes by style font key.
    pub fonts: &'a BTreeMap<String, Vec<u8>>,
    /// Restricts which layer and raster ids are drawn.
    pub only: Option<&'a dyn Fn(&str) -> bool>,
}

struct Builder<'a> {
    style: &'a Style,
    scene: Scene,
    symbol_ids: BTreeMap<String, u32>,
    symbol_radius: Vec<f64>,
    pattern_ids: BTreeMap<String, u32>,
    faces: Vec<Face<'a>>,
    /// Everything that can reach the scene's box.
    query: BBox,
}

/// A draw with its expressions compiled against one table.
struct Compiled<'s> {
    draw: &'s Draw,
    class: u32,
    angle: Option<Expr>,
    text: Option<[Expr; 3]>,
    fit: Option<Expr>,
    align: Option<Expr>,
    chars: Option<Expr>,
}

/// Apply `style` to everything the inputs have inside `bbox`.
pub fn build_scene<'a>(style: &'a Style, bbox: BBox, inputs: Inputs<'a>) -> Result<Scene> {
    let mpm = style.metres_per_mm();
    let mut b = Builder {
        style,
        scene: Scene { metres_per_mm: mpm, ..Scene::default() },
        symbol_ids: BTreeMap::new(),
        symbol_radius: Vec::new(),
        pattern_ids: BTreeMap::new(),
        faces: Vec::new(),
        query: bbox,
    };
    for (name, def) in &style.symbols {
        let sym = Symbol::from_def(style, def, inputs.svg).with_context(|| format!("symbol `{name}`"))?;
        b.symbol_ids.insert(name.clone(), b.scene.symbols.len() as u32);
        b.symbol_radius.push(sym.radius());
        b.scene.symbols.push(sym);
    }
    for (name, def) in &style.patterns {
        let mut items = Vec::new();
        for it in &def.items {
            let t = Affine::translate(it.at[0], it.at[1]).after(Affine::rotate(it.angle.to_radians())).after(Affine::scale(it.scale));
            items.push((b.symbol(&it.symbol)?, t));
        }
        b.pattern_ids.insert(name.clone(), b.scene.patterns.len() as u32);
        b.scene.patterns.push(Pattern { tile: def.tile, items });
    }
    for key in style.fonts.keys() {
        let data = inputs.fonts.get(key).ok_or_else(|| anyhow!("font `{key}` was not loaded"))?;
        b.faces.push(Face::parse(data, 0).map_err(|e| anyhow!("font `{key}`: {e}"))?);
        b.scene.fonts.push(key.clone());
    }
    // Symbols and wide strokes just outside the window still paint into it.
    let query = bbox.grow(8.0 * mpm);
    b.query = query;
    let wanted = |id: &str| inputs.only.is_none_or(|f| f(id));
    for layer in style.layers.iter().filter(|l| wanted(&l.id)) {
        let run = |b: &mut Builder, source: &mut dyn FeatureSource| -> Result<()> {
            let (db, table) = split_source(&layer.source)?;
            let mut tbl = source.query(db, table, query.grow(layer.reach * mpm))?;
            for def in &layer.join {
                let (jdb, jtable) = split_source(&def.source)?;
                let other = source.query(jdb, jtable, query)?;
                crate::prep::join(&mut tbl, &other, def, mpm)?;
            }
            if let Some(def) = &layer.snap {
                let (sdb, stable) = split_source(&def.source)?;
                let other = source.query(sdb, stable, query.grow((layer.reach + def.radius) * mpm))?;
                crate::snap::snap(&mut tbl, &other, def, mpm)?;
            }
            if layer.min_length > 0.0 {
                for f in &mut tbl.rows {
                    if let Geometry::Lines(lines) = &mut f.geom {
                        lines.iter_mut().for_each(|l| *l = crate::prep::extend_min(l, layer.min_length * mpm));
                    }
                }
            }
            let cut = masks(&layer.cut, source, query, mpm)?;
            // A layer with `within` keeps only what is inside, even when no shape is in view.
            let within = if layer.within.is_empty() { None } else { Some(masks(&layer.within, source, query, mpm)?) };
            b.layer(layer, &tbl, &cut, within.as_deref())
        };
        run(&mut b, inputs.source).with_context(|| format!("layer `{}`", layer.id))?;
    }
    let mut loaded = Vec::new();
    for def in style.rasters.iter().filter(|r| wanted(&r.id)) {
        let Some(TintData { origin, pixel, width, height, data }) = inputs.rasters.load(&def.id, bbox)? else { continue };
        let extent = BBox::new(origin.x, origin.y - height as f64 * pixel, origin.x + width as f64 * pixel, origin.y);
        b.scene.classes.push(format!("{}/raster", def.id));
        let class = b.scene.classes.len() as u32 - 1;
        b.scene.items.push(Item { z: def.z, class, blend: def.blend, bbox: extent, prim: Prim::Raster(b.scene.rasters.len() as u32) });
        b.scene.rasters.push(RasterLayer { origin, pixel, width, height, data, plate: 0 });
        loaded.push(def.id.clone());
    }
    // Outlines of the glyphs actually drawn, so the scene needs no font files.
    let mut sets: Vec<GlyphSet> = b.faces.iter().map(|f| GlyphSet { units_per_em: f.units_per_em() as f32, glyphs: BTreeMap::new() }).collect();
    for item in &b.scene.items {
        if let Prim::Glyphs { font, glyphs, .. } = &item.prim {
            for g in glyphs {
                let face = &b.faces[*font as usize];
                sets[*font as usize].glyphs.entry(g.id).or_insert_with(|| text::outline(face, g.id).unwrap_or_default());
            }
        }
    }
    b.scene.glyph_sets = std::sync::Arc::new(sets);
    // Stable: equal z keeps style order, then feature order.
    b.scene.items.sort_by_key(|i| i.z);
    // Every tint raster gets a plate whether or not this window has data for it.
    let tints: Vec<(String, [f64; 3])> = style.rasters.iter().map(|r| (r.id.clone(), r.absorb)).collect();
    let inks = style.inks.iter().map(|(name, c)| Ok((name.clone(), style.color(c)?))).collect::<Result<Vec<_>>>()?;
    // SVG symbols bring colours the style file does not name.
    let sym = b.scene.symbols.iter().flat_map(|s| &s.parts).flat_map(|p| p.fill.into_iter().chain(p.stroke.as_ref().map(|s| s.color)));
    b.scene.inks = crate::ink::InkModel::build(&inks, style.all_colors().into_iter().chain(sym).collect::<Vec<_>>(), &tints);
    for (i, id) in loaded.iter().enumerate() {
        b.scene.rasters[i].plate = b.scene.inks.plate(id).expect("raster plate");
    }
    Ok(b.scene)
}

impl<'a> Builder<'a> {
    fn symbol(&self, name: &str) -> Result<u32> {
        self.symbol_ids.get(name).copied().ok_or_else(|| anyhow!("unknown symbol `{name}`"))
    }

    fn layer(&mut self, layer: &Layer, tbl: &Table, cut: &[Mask], within: Option<&[Mask]>) -> Result<()> {
        let cols = &tbl.columns;
        let parse = |e: &str| Expr::parse(e, cols);
        let filter = layer.filter.as_deref().map(parse).transpose()?;
        let mut rules = Vec::new();
        for (ri, rule) in layer.rules.iter().enumerate() {
            let when = rule.when.as_deref().map(parse).transpose()?;
            let mut draws = Vec::new();
            for (di, d) in rule.draw.iter().enumerate() {
                let label = rule.name.clone().unwrap_or_else(|| ri.to_string());
                self.scene.classes.push(format!("{}/{}/{}", layer.id, label, di));
                let angle = d.marker.as_ref().and_then(|m| m.angle.as_deref()).or(d.text.as_ref().and_then(|t| t.angle.as_deref()));
                draws.push(Compiled {
                    draw: d,
                    class: self.scene.classes.len() as u32 - 1,
                    angle: angle.map(parse).transpose()?,
                    text: d.text.as_ref().map(|t| Ok::<_, anyhow::Error>([parse(&t.text)?, parse(&t.font)?, parse(&t.size)?])).transpose()?,
                    fit: d.text.as_ref().and_then(|t| t.fit.as_deref()).map(parse).transpose()?,
                    align: d.text.as_ref().and_then(|t| t.align.as_deref()).map(parse).transpose()?,
                    chars: d.text.as_ref().and_then(|t| t.chars.as_deref()).map(parse).transpose()?,
                });
            }
            rules.push((when, draws));
        }
        let plain = |c: &Compiled| c.draw.marker.is_none() && c.draw.markers.is_none() && c.draw.text.is_none();
        for f in &tbl.rows {
            if filter.as_ref().is_some_and(|e| !e.matches(&f.values)) {
                continue;
            }
            let mut matched = rules.iter().filter(|(when, _)| when.as_ref().is_none_or(|e| e.matches(&f.values))).map(|(_, d)| d);
            let matched: Vec<&Vec<Compiled>> = if layer.all { matched.collect() } else { matched.next().into_iter().collect() };
            // Masks split lines, and keep or drop whole points. Lines that are
            // only stroked may be cut to the area first; markers and text are
            // placed from a line's ends, which must not move.
            let masked = !cut.is_empty() || within.is_some();
            let bounds = matched.iter().copied().flatten().all(plain).then_some(self.query);
            let lines: Option<Vec<clip::Piece>> = match &f.geom {
                Geometry::Lines(l) if masked => Some(clip::apply(l.clone(), bounds, cut, within)),
                // A polygon's outline, turned as inward markers expect; its fill stays whole.
                Geometry::Polygons(p) if masked => Some(clip::apply(inward_rings(p), None, cut, within)),
                _ => None,
            };
            let points = match &f.geom {
                Geometry::Points(pts) if masked => {
                    let keep = |p: &Pt| !cut.iter().any(|m| m.contains(*p)) && within.is_none_or(|w| w.iter().any(|m| m.contains(*p)));
                    Some(Feature { geom: Geometry::Points(pts.iter().copied().filter(keep).collect()), values: f.values.clone() })
                }
                _ => None,
            };
            let f = points.as_ref().unwrap_or(f);
            for c in matched.into_iter().flatten() {
                self.draw(c, f, lines.as_deref())?;
            }
        }
        Ok(())
    }

    fn push(&mut self, c: &Compiled, bbox: BBox, prim: Prim) {
        // Solid black looks the same knocked out or overprinted, but only
        // overprinted black leaves the colour plates intact beneath it, which
        // is what a later erase (a label's halo, a symbol's clearing) must
        // reveal. Overprints also batch into fewer GPU draws.
        const BLACK: Rgba = Rgba([0, 0, 0, 255]);
        let black = match &prim {
            Prim::Fill { paint: Paint::Solid(col), .. } | Prim::Glyphs { color: col, .. } => *col == BLACK,
            Prim::Stroke { stroke, .. } => stroke.color == BLACK,
            Prim::Markers { symbol, .. } => {
                let parts = &self.scene.symbols[*symbol as usize].parts;
                !parts.is_empty() && parts.iter().all(|p| p.fill.is_none_or(|f| f == BLACK) && p.stroke.as_ref().is_none_or(|s| s.color == BLACK))
            }
            _ => false,
        };
        let blend = if black && c.draw.blend == Blend::Normal { Blend::Multiply } else { c.draw.blend };
        self.scene.items.push(Item { z: c.draw.z, class: c.class, blend, bbox, prim });
    }

    fn draw(&mut self, c: &Compiled, f: &Feature, clipped: Option<&[clip::Piece]>) -> Result<()> {
        let mpm = self.scene.metres_per_mm;
        let d = c.draw;
        let (lines, closed): (Vec<Vec<Pt>>, bool) = match (&f.geom, clipped) {
            (_, Some(l)) => (l.iter().map(|p| p.points.clone()).collect(), false),
            (Geometry::Lines(l), None) => (l.clone(), false),
            (Geometry::Polygons(p), None) => (p.iter().flatten().cloned().collect(), true),
            (Geometry::Points(_), None) => (Vec::new(), false),
        };
        if let Some(l) = &d.line {
            let lines: Vec<Vec<Pt>> = if l.offset != 0.0 { lines.iter().map(|x| offset_line(x, l.offset * mpm)).collect() } else { lines };
            if lines.is_empty() {
                return Ok(());
            }
            let stroke =
                StrokeStyle { color: self.style.color(&l.color)?, width: l.width, cap: l.cap, join: l.join, dash: l.dash.clone(), dash_offset: l.dash_offset };
            let reach = (l.width / 2.0 + 0.2) * mpm;
            match clipped.filter(|_| !l.dash.is_empty()) {
                // Pieces of a masked, dashed line each start where they sit on the
                // whole line, so the pattern carries on across the gaps.
                Some(pieces) => {
                    for (line, piece) in lines.into_iter().zip(pieces) {
                        let stroke = StrokeStyle { dash_offset: l.dash_offset + piece.start / mpm, ..stroke.clone() };
                        self.push(c, BBox::of(line.iter().copied()).grow(reach), Prim::Stroke { lines: vec![line], closed: false, stroke });
                    }
                }
                None => {
                    let bbox = BBox::of(lines.iter().flatten().copied()).grow(reach);
                    self.push(c, bbox, Prim::Stroke { lines, closed, stroke });
                }
            }
        } else if let Some(fill) = &d.fill {
            let Geometry::Polygons(polys) = &f.geom else { return Ok(()) };
            let paint = match (&fill.color, &fill.pattern) {
                (Some(col), None) => Paint::Solid(self.style.color(col)?),
                (None, Some(p)) => Paint::Pattern(*self.pattern_ids.get(p).ok_or_else(|| anyhow!("unknown pattern `{p}`"))?),
                _ => return Err(anyhow!("fill needs exactly one of color/pattern")),
            };
            self.push(c, f.geom.bbox(), Prim::Fill { polys: polys.clone(), paint });
        } else if let Some(m) = &d.marker {
            let symbol = self.symbol(&m.symbol)?;
            let deg = c.angle.as_ref().and_then(|e| e.eval(&f.values).as_f64()).unwrap_or(0.0);
            let pts: Vec<Pt> = match &f.geom {
                Geometry::Points(p) => p.clone(),
                Geometry::Lines(l) => l.iter().filter_map(|x| point_at(x, line_length(x) / 2.0).map(|t| t.0)).collect(),
                Geometry::Polygons(p) => p.iter().filter_map(|rings| rings.first().map(|r| centroid(r))).collect(),
            };
            let off = Affine::rotate(deg.to_radians()).apply(Pt::new(m.offset[0], m.offset[1]));
            let instances = pts
                .iter()
                .map(|p| Instance { at: Pt::new(p.x + off.x * mpm, p.y - off.y * mpm), angle: deg.to_radians() as f32, scale: m.scale as f32 })
                .collect();
            self.push_markers(c, symbol, instances);
        } else if let Some(m) = &d.markers {
            const GAP: f64 = 0.05;
            let symbol = self.symbol(&m.symbol)?;
            let mut instances = Vec::new();
            // Inward markers: every ring runs with the polygon's inside on its
            // right, which is where a turned symbol's +y points. A masked
            // outline arrives already turned. Room is measured to the whole
            // outline either way.
            let (lines, grid) = match (&f.geom, m.inward) {
                (Geometry::Polygons(p), Some(depth)) => {
                    let rings = inward_rings(p);
                    let grid = SegmentGrid::new(rings.iter().map(|r| &r[..]), (depth + GAP) * mpm);
                    (if clipped.is_some() { lines } else { rings }, Some((grid, depth * mpm)))
                }
                _ => (lines, None),
            };
            for line in &lines {
                let line = if m.offset != 0.0 { offset_line(line, m.offset * mpm) } else { line.clone() };
                let total = line_length(&line);
                let ring = closed && line.len() > 3 && line[0].dist(line[line.len() - 1]) <= 1e-9;
                let dists: Vec<f64> = match m.placement {
                    Placement::Interval if m.interval > 0.0 => {
                        let step = m.interval * mpm;
                        let first = m.start.map_or(step / 2.0, |s| s * mpm);
                        (0..).map(|i| first + i as f64 * step).take_while(|x| *x <= total).collect()
                    }
                    Placement::Interval => Vec::new(),
                    Placement::Fit if m.interval <= 0.0 => Vec::new(),
                    Placement::Fit => {
                        let gaps = (total / (m.interval * mpm)).ceil().max(1.0);
                        (0..=gaps as usize).map(|i| total * i as f64 / gaps).collect()
                    }
                    Placement::First => vec![0.0],
                    Placement::Last => vec![total],
                    Placement::Ends => vec![0.0, total],
                    Placement::Center => vec![total / 2.0],
                    Placement::Vertex => std::iter::once(0.0)
                        .chain(line.windows(2).scan(0.0, |acc, w| {
                            Some({
                                *acc += w[0].dist(w[1]);
                                *acc
                            })
                        }))
                        .collect(),
                };
                // Distance along the line, wrapped round a ring, clamped on a line.
                let along = |d: f64| if ring { d.rem_euclid(total) } else { d.clamp(0.0, total) };
                for dist in dists {
                    let Some((p, mut t)) = point_at(&line, dist.min(total)) else { continue };
                    if m.smooth > 0.0 {
                        let s = m.smooth * mpm;
                        if let (Some((a, _)), Some((b, _))) = (point_at(&line, along(dist - s)), point_at(&line, along(dist + s))) {
                            let len = a.dist(b);
                            if len > 1e-9 {
                                t = Pt::new((b.x - a.x) / len, (b.y - a.y) / len);
                            }
                        }
                    }
                    let mut scale = m.scale;
                    if let Some((grid, reach)) = &grid {
                        // Right of travel; the first 0.05 mm skips the outline the
                        // marker sits on. It stops short of the far side by GAP.
                        let room = grid.ray(p, Pt::new(t.y, -t.x), 0.05 * mpm, reach + GAP * mpm) - GAP * mpm;
                        // Never below half size: a narrow rock still prints as rock.
                        scale *= (room / reach).clamp(0.5, 1.0);
                    }
                    // Ground y is north, paper y is down, so the paper tangent is (tx, -ty).
                    let angle = if m.rotate { (-t.y).atan2(t.x) as f32 } else { 0.0 };
                    instances.push(Instance { at: p, angle, scale: scale as f32 });
                }
            }
            self.push_markers(c, symbol, instances);
        } else if let (Some(t), Some([text, font, size])) = (&d.text, &c.text) {
            // Numbers (spot heights) print as they are: whole ones without a point.
            let string = match text.eval(&f.values) {
                Value::Text(s) => s,
                Value::Num(n) if n.is_finite() => format!("{n}"),
                _ => return Ok(()),
            };
            // A row with no usable font is skipped, not fatal: one bad label must not lose the map.
            let key = font.eval(&f.values);
            let Some(fi) = key.as_str().and_then(|k| self.scene.fonts.iter().position(|f| f == k)) else { return Ok(()) };
            let em = size.eval(&f.values).as_f64().unwrap_or(0.0) * t.scale;
            if em <= 0.0 {
                return Ok(());
            }
            // Rows of a multi-line label, and labels the data does not fit to
            // their baseline, sit at natural width where `align` says.
            let aligned = match c.align.as_ref().map(|e| e.eval(&f.values)) {
                Some(Value::Text(a)) if a == "start" => Fit::Start,
                Some(Value::Text(a)) if a == "end" => Fit::End,
                _ => Fit::Centre,
            };
            let fit = match c.fit.as_ref().map(|e| e.eval(&f.values)) {
                Some(Value::Null) => aligned,
                Some(Value::Text(s)) if s.contains("Character") => Fit::Character,
                _ => Fit::Word,
            };
            let per_char = c.chars.as_ref().is_some_and(|e| e.matches(&f.values));
            let face = &self.faces[fi];
            let mut glyphs = Vec::new();
            match (t.layout, &f.geom) {
                (TextLayout::Baseline, Geometry::Lines(parts)) => {
                    let rows: Vec<&str> = string.split('\n').collect();
                    let pts: Vec<Pt> = parts.iter().flatten().copied().collect();
                    // One point pair per row. With fewer pairs than rows the rows
                    // share the single baseline rather than vanish.
                    if rows.len() > 1 && pts.len() < rows.len() * 2 {
                        text::on_baseline(face, &rows.join(" "), em, &pts, mpm, fit, t.tracking, t.rise, &mut glyphs);
                    } else if rows.len() > 1 {
                        for (row, seg) in rows.iter().zip(pts.chunks(2)) {
                            text::on_baseline(face, row, em, seg, mpm, aligned, t.tracking, t.rise, &mut glyphs);
                        }
                    } else if !(per_char && text::on_segments(face, &string, em, &pts, mpm, t.rise, &mut glyphs)) {
                        text::on_baseline(face, &string, em, &pts, mpm, fit, t.tracking, t.rise, &mut glyphs);
                    }
                }
                // A baseline label whose point found no line to lie along stays a point label.
                (_, Geometry::Points(pts)) => {
                    let deg = c.angle.as_ref().and_then(|e| e.eval(&f.values).as_f64()).unwrap_or(0.0);
                    for p in pts {
                        let anchor = match aligned {
                            Fit::Start => 0.0,
                            Fit::End => 1.0,
                            _ => 0.5,
                        };
                        text::on_point(face, &string, em, *p, deg, anchor, t.offset, mpm, t.tracking, t.rise, &mut glyphs);
                    }
                }
                _ => {}
            }
            if !glyphs.is_empty() {
                let bbox = BBox::of(glyphs.iter().map(|g| g.at)).grow((em * 1.5 + t.halo) * mpm);
                self.push(c, bbox, Prim::Glyphs { font: fi as u32, color: self.style.color(&t.color)?, halo: t.halo as f32, glyphs });
            }
        }
        Ok(())
    }

    fn push_markers(&mut self, c: &Compiled, symbol: u32, instances: Vec<Instance>) {
        if instances.is_empty() {
            return;
        }
        let scale = instances.iter().map(|i| i.scale as f64).fold(0.0, f64::max);
        let r = (self.symbol_radius[symbol as usize] * scale + 0.2) * self.scene.metres_per_mm;
        let bbox = BBox::of(instances.iter().map(|i| i.at)).grow(r);
        self.push(c, bbox, Prim::Markers { symbol, instances });
    }
}
