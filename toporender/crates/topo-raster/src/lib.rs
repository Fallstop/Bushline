//! CPU reference rasteriser for a `Scene`, built on tiny-skia. This is the
//! ground truth the GPU renderer is checked against.
//!
//! Drawing happens on ink plates (see `topo_core::ink`): two opaque pixmaps
//! whose RGB channels hold the coverage of up to six plates. Overprinting is
//! a per-channel maximum, a knock-out replaces every plate, and the plates
//! are composed to colour at the end.

mod paint;
pub mod svg;

use paint::{Canvas, Painter, SymPaths};
use rayon::prelude::*;
use std::collections::{BTreeMap, HashMap};
use tiny_skia::{FillRule, PathBuilder, Pixmap, StrokeDash, Transform};
use topo_core::clip;
use topo_core::geom::{BBox, Pt};
use topo_core::scene::{Paint as ScenePaint, Prim, Scene};
use topo_core::style::{Blend, Rgba};

const TILE: u32 = 512;

#[derive(Clone, Copy, Debug)]
pub struct View {
    /// NZTM position of the top-left corner of pixel (0, 0).
    pub origin: Pt,
    pub px_per_mm: f64,
    pub width: u32,
    pub height: u32,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Mode {
    /// The map as styled, with smooth edges.
    Color,
    /// The map as LINZ's rasters were made: bilevel artwork at twice the
    /// resolution, averaged down 2x2. Use this to compare with the rasters.
    Print,
    /// Each pixel holds the class index of the topmost item (RGB = index + 1, 0 = none).
    ClassId,
}

impl View {
    pub fn ground_bbox(&self, mpm: f64) -> BBox {
        let k = mpm / self.px_per_mm;
        BBox::new(self.origin.x, self.origin.y - self.height as f64 * k, self.origin.x + self.width as f64 * k, self.origin.y)
    }
}

/// Render to RGBA, row-major. Colour and print modes are opaque.
pub fn render(scene: &Scene, view: &View, mode: Mode, fonts: &BTreeMap<String, Vec<u8>>) -> Vec<u8> {
    if mode == Mode::Print {
        let big = View { px_per_mm: view.px_per_mm * 2.0, width: view.width * 2, height: view.height * 2, ..*view };
        let fine = render_at(scene, &big, mode, fonts);
        let (w, h) = (view.width as usize, view.height as usize);
        let mut out = vec![255u8; w * h * 4];
        for y in 0..h {
            for x in 0..w {
                for c in 0..3 {
                    let at = |dx: usize, dy: usize| fine[((y * 2 + dy) * w * 2 + x * 2 + dx) * 4 + c] as u32;
                    out[(y * w + x) * 4 + c] = ((at(0, 0) + at(1, 0) + at(0, 1) + at(1, 1) + 2) / 4) as u8;
                }
            }
        }
        return out;
    }
    render_at(scene, view, mode, fonts)
}

fn render_at(scene: &Scene, view: &View, mode: Mode, fonts: &BTreeMap<String, Vec<u8>>) -> Vec<u8> {
    let symbols: Vec<SymPaths> = scene.symbols.iter().map(SymPaths::new).collect();
    let faces: Vec<Option<ttf_parser::Face>> = scene.fonts.iter().map(|k| fonts.get(k).and_then(|d| ttf_parser::Face::parse(d, 0).ok())).collect();
    let (symbols, faces) = (&symbols, &faces);
    let tiles: Vec<(u32, u32)> = (0..view.height).step_by(TILE as usize).flat_map(|y| (0..view.width).step_by(TILE as usize).map(move |x| (x, y))).collect();
    let rendered: Vec<((u32, u32), u32, Vec<u8>)> = tiles
        .par_iter()
        .map(|&(tx, ty)| {
            let w = TILE.min(view.width - tx);
            ((tx, ty), w, render_tile(scene, symbols, faces, view, mode, tx, ty))
        })
        .collect();
    let mut out = vec![0u8; view.width as usize * view.height as usize * 4];
    for ((tx, ty), w, data) in rendered {
        for (row, src) in data.chunks_exact(w as usize * 4).enumerate() {
            let at = ((ty as usize + row) * view.width as usize + tx as usize) * 4;
            out[at..at + src.len()].copy_from_slice(src);
        }
    }
    out
}

fn render_tile(scene: &Scene, symbols: &[SymPaths], faces: &[Option<ttf_parser::Face>], view: &View, mode: Mode, tx: u32, ty: u32) -> Vec<u8> {
    let (w, h) = (TILE.min(view.width - tx), TILE.min(view.height - ty));
    let mpm = scene.metres_per_mm;
    let k = view.px_per_mm / mpm;
    let p = Painter {
        scene,
        symbols,
        mode,
        k,
        ox: view.origin.x + tx as f64 / k,
        oy: view.origin.y - ty as f64 / k,
        ppm: view.px_per_mm as f32,
        aa: mode == Mode::Color,
    };
    let mut canvas = Canvas::new(w, h, mode);
    let tile_box = BBox::new(p.ox, p.oy - h as f64 / k, p.ox + w as f64 / k, p.oy);
    let id = Transform::identity();
    let mut pattern_cache: HashMap<u32, [Pixmap; 2]> = HashMap::new();
    let mut glyph_cache: HashMap<(u32, u16), Option<tiny_skia::Path>> = HashMap::new();
    for item in scene.items.iter().filter(|i| i.bbox.intersects(&tile_box)) {
        match &item.prim {
            Prim::Fill { polys, paint } => {
                // Clip big polygons to the tile so each tile only walks its own edges.
                let margin = tile_box.grow(2.0 / k);
                // One polygon at a time: holes are even-odd within a polygon, but
                // separate polygons that overlap must both paint.
                for rings in polys {
                    let clipped: Vec<Vec<Pt>> = rings.iter().map(|r| clip::ring_to_box(r, &margin)).filter(|r| r.len() >= 3).collect();
                    let Some(path) = p.rings(clipped.iter(), true) else { continue };
                    match (paint, mode) {
                        (ScenePaint::Solid(c), _) => p.each(&mut canvas, *c, item, |pm, paint| pm.fill_path(&path, paint, FillRule::EvenOdd, id, None)),
                        (ScenePaint::Pattern(_), Mode::ClassId) => {
                            p.each(&mut canvas, Rgba([0, 0, 0, 255]), item, |pm, paint| pm.fill_path(&path, paint, FillRule::EvenOdd, id, None))
                        }
                        (ScenePaint::Pattern(pat), _) => {
                            let layers = pattern_cache.entry(*pat).or_insert_with(|| p.pattern_layers(*pat, w, h));
                            p.fill_with_layers(&mut canvas, layers, &path, item.blend);
                        }
                    }
                }
            }
            Prim::Stroke { lines, closed, stroke } => {
                let reach = tile_box.grow((stroke.width * 2.0 + 1.0) * mpm);
                for line in lines {
                    // Each run keeps its distance from the line start so dashes stay in phase.
                    for run in clip::line_runs(line, *closed, stroke.dash.is_empty(), &reach) {
                        let (start, whole) = (run.start, run.whole_ring);
                        let Some(path) = p.rings(std::iter::once(&run.points), whole) else { continue };
                        let mut st = p.stroke(stroke, p.ppm);
                        if st.dash.is_some() {
                            st.dash =
                                StrokeDash::new(stroke.dash.iter().map(|v| *v as f32 * p.ppm).collect(), ((stroke.dash_offset + start / mpm) as f32) * p.ppm);
                        }
                        p.each(&mut canvas, stroke.color, item, |pm, paint| pm.stroke_path(&path, paint, &st, id, None));
                    }
                }
            }
            Prim::Markers { symbol, instances } => {
                for inst in instances {
                    let (x, y) = p.px(inst.at);
                    let s = inst.scale * p.ppm;
                    let t = Transform::from_scale(s, s).post_rotate(inst.angle.to_degrees()).post_translate(x, y);
                    p.symbol(&mut canvas, *symbol, t, item);
                }
            }
            Prim::Glyphs { font, color, halo, glyphs } => {
                let Some(face) = &faces[*font as usize] else { continue };
                let upm = face.units_per_em() as f32;
                // Halo pass first (erasing the text's ink round every glyph), then the text.
                let erase = topo_core::scene::Item { blend: Blend::Erase, prim: Prim::Raster(0), ..*item_header(item) };
                let passes: &[bool] = if *halo > 0.0 && mode != Mode::ClassId { &[true, false] } else { &[false] };
                for &pass in passes {
                    for g in glyphs {
                        let path = glyph_cache.entry((*font, g.id)).or_insert_with(|| {
                            let mut ob = Outline(PathBuilder::new());
                            face.outline_glyph(ttf_parser::GlyphId(g.id), &mut ob);
                            ob.0.finish()
                        });
                        let Some(path) = path else { continue };
                        let (x, y) = p.px(g.at);
                        // Font units are y-up; flip, scale to pixels, rotate about the origin.
                        let s = g.size * p.ppm / upm;
                        let t = Transform::from_scale(s * g.stretch, -s).post_rotate(g.angle.to_degrees()).post_translate(x, y);
                        if pass {
                            // Stroke width is in font units, so undo the glyph scale.
                            // Never wider than the em, as on the GPU: a halo round invisible type would swamp it.
                            let st = tiny_skia::Stroke {
                                width: (2.0 * halo * upm / g.size).min(2.0 * upm),
                                line_join: tiny_skia::LineJoin::Round,
                                ..Default::default()
                            };
                            p.each(&mut canvas, *color, &erase, |pm, paint| {
                                pm.fill_path(path, paint, FillRule::Winding, t, None);
                                pm.stroke_path(path, paint, &st, t, None);
                            });
                        } else {
                            p.each(&mut canvas, *color, item, |pm, paint| pm.fill_path(path, paint, FillRule::Winding, t, None));
                        }
                    }
                }
            }
            Prim::Raster(r) if mode != Mode::ClassId => tint(&mut canvas, &scene.rasters[*r as usize], &p, item.blend),
            Prim::Raster(_) => {}
        }
    }
    canvas.finish(scene, mode)
}

/// Print a tint raster onto its plate, sampling bilinearly in ground space.
fn tint(canvas: &mut Canvas, r: &topo_core::scene::RasterLayer, p: &Painter, blend: Blend) {
    let (w, h) = (canvas.width(), canvas.height());
    let sample = |sx: f64, sy: f64| -> Option<f64> {
        // Sample centres sit at half-integer positions.
        let (fx, fy) = (sx - 0.5, sy - 0.5);
        if fx < -0.5 || fy < -0.5 || fx > r.width as f64 - 0.5 || fy > r.height as f64 - 0.5 {
            return None;
        }
        let (x0, y0) = (fx.floor().clamp(0.0, r.width as f64 - 1.0) as usize, fy.floor().clamp(0.0, r.height as f64 - 1.0) as usize);
        let (x1, y1) = ((x0 + 1).min(r.width as usize - 1), (y0 + 1).min(r.height as usize - 1));
        let (tx, ty) = ((fx - x0 as f64).clamp(0.0, 1.0), (fy - y0 as f64).clamp(0.0, 1.0));
        let at = |x: usize, y: usize| r.data[y * r.width as usize + x] as f64;
        Some((at(x0, y0) * (1.0 - tx) + at(x1, y0) * tx) * (1.0 - ty) + (at(x0, y1) * (1.0 - tx) + at(x1, y1) * tx) * ty)
    };
    for py in 0..h {
        let gy = p.oy - (py as f64 + 0.5) / p.k;
        for px in 0..w {
            let gx = p.ox + (px as f64 + 0.5) / p.k;
            let Some(v) = sample((gx - r.origin.x) / r.pixel, (r.origin.y - gy) / r.pixel) else { continue };
            canvas.print(px, py, r.plate, (255.0 - v).round().clamp(0.0, 255.0) as u8, blend);
        }
    }
}

/// The parts of an item that do not own geometry, for a derived item.
fn item_header(i: &topo_core::scene::Item) -> Box<topo_core::scene::Item> {
    Box::new(topo_core::scene::Item { z: i.z, class: i.class, blend: i.blend, bbox: i.bbox, prim: Prim::Raster(0) })
}

struct Outline(PathBuilder);

impl ttf_parser::OutlineBuilder for Outline {
    fn move_to(&mut self, x: f32, y: f32) {
        self.0.move_to(x, y);
    }
    fn line_to(&mut self, x: f32, y: f32) {
        self.0.line_to(x, y);
    }
    fn quad_to(&mut self, x1: f32, y1: f32, x: f32, y: f32) {
        self.0.quad_to(x1, y1, x, y);
    }
    fn curve_to(&mut self, x1: f32, y1: f32, x2: f32, y2: f32, x: f32, y: f32) {
        self.0.cubic_to(x1, y1, x2, y2, x, y);
    }
    fn close(&mut self) {
        self.0.close();
    }
}
