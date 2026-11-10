//! The plate canvas and the mapping from scene colours to plate paints.

use crate::Mode;
use tiny_skia::{BlendMode, Color, FillRule, FilterQuality, LineCap, LineJoin, Paint, PathBuilder, Pattern, Pixmap, SpreadMode, Stroke, StrokeDash, Transform};
use topo_core::geom::Pt;
use topo_core::path::{Path, Seg};
use topo_core::scene::{Item, Scene, StrokeStyle, Symbol};
use topo_core::style::{Blend, Cap, Join, Rgba};

/// Two opaque pixmaps; RGB of the first holds plates 0-2, of the second 3-5.
/// In class-id mode only the first is used, as an ordinary transparent image.
pub struct Canvas {
    pms: [Pixmap; 2],
}

impl Canvas {
    pub fn new(w: u32, h: u32, mode: Mode) -> Canvas {
        let mut pms = [Pixmap::new(w, h).expect("tile size"), Pixmap::new(w, h).expect("tile size")];
        if mode != Mode::ClassId {
            // Opaque black: every plate starts with no ink.
            pms.iter_mut().for_each(|pm| pm.fill(Color::BLACK));
        }
        Canvas { pms }
    }
    pub fn width(&self) -> usize {
        self.pms[0].width() as usize
    }
    pub fn height(&self) -> usize {
        self.pms[0].height() as usize
    }

    /// Set one pixel's coverage on a plate.
    pub fn print(&mut self, x: usize, y: usize, plate: u8, coverage: u8, blend: Blend) {
        let o = (y * self.width() + x) * 4;
        let (pm, ch) = (plate as usize / 3, plate as usize % 3);
        match blend {
            Blend::Multiply => {
                let d = &mut self.pms[pm].data_mut()[o + ch];
                *d = (*d).max(coverage);
            }
            Blend::Normal => {
                for (i, p) in self.pms.iter_mut().enumerate() {
                    let px = &mut p.data_mut()[o..o + 3];
                    px.fill(0);
                    if i == pm {
                        px[ch] = coverage;
                    }
                }
            }
            Blend::Erase => self.pms[pm].data_mut()[o + ch] = 0,
        }
    }

    /// Compose the plates to RGBA (colour mode) or hand back the id image.
    pub fn finish(self, scene: &Scene, mode: Mode) -> Vec<u8> {
        if mode == Mode::ClassId {
            return self.pms[0].data().to_vec();
        }
        let (a, b) = (self.pms[0].data(), self.pms[1].data());
        let mut out = Vec::with_capacity(a.len());
        for (pa, pb) in a.as_chunks::<4>().0.iter().zip(b.as_chunks::<4>().0) {
            let c = scene.inks.compose(&[pa[0], pa[1], pa[2], pb[0], pb[1], pb[2]]);
            out.extend_from_slice(&[c[0], c[1], c[2], 255]);
        }
        out
    }
}

/// One part of a symbol: its path, fill colour, even-odd flag and stroke.
type SymPart = (Option<tiny_skia::Path>, Option<Rgba>, bool, Option<StrokeStyle>);

pub struct SymPaths {
    parts: Vec<SymPart>,
}

impl SymPaths {
    pub fn new(sym: &Symbol) -> Self {
        Self { parts: sym.parts.iter().map(|p| (to_skia(&p.path), p.fill, p.even_odd, p.stroke.clone())).collect() }
    }
}

fn to_skia(path: &Path) -> Option<tiny_skia::Path> {
    let mut pb = PathBuilder::new();
    for s in &path.0 {
        match *s {
            Seg::Move(p) => pb.move_to(p.x as f32, p.y as f32),
            Seg::Line(p) => pb.line_to(p.x as f32, p.y as f32),
            Seg::Quad(a, p) => pb.quad_to(a.x as f32, a.y as f32, p.x as f32, p.y as f32),
            Seg::Cubic(a, b, p) => pb.cubic_to(a.x as f32, a.y as f32, b.x as f32, b.y as f32, p.x as f32, p.y as f32),
            Seg::Close => pb.close(),
        }
    }
    pb.finish()
}

pub struct Painter<'a> {
    pub scene: &'a Scene,
    pub symbols: &'a [SymPaths],
    pub mode: Mode,
    /// Ground metres -> tile pixels.
    pub k: f64,
    pub ox: f64,
    pub oy: f64,
    pub ppm: f32,
    /// Anti-alias edges. Off for print mode, which is bilevel like the originals.
    pub aa: bool,
}

/// Paint for one pixmap: the plate's coverage in its channel, zero elsewhere.
fn plate_paint(pixmap: usize, plate: u8, coverage: u8, overprint: bool, aa: bool) -> Paint<'static> {
    let mut rgb = [0u8; 3];
    if plate as usize / 3 == pixmap {
        rgb[plate as usize % 3] = coverage;
    }
    let mut p = Paint::default();
    p.set_color_rgba8(rgb[0], rgb[1], rgb[2], 255);
    p.anti_alias = aa;
    // Lighten is a per-channel maximum: zero channels leave their plate alone.
    p.blend_mode = if overprint { BlendMode::Lighten } else { BlendMode::SourceOver };
    p
}

impl Painter<'_> {
    pub fn px(&self, p: Pt) -> (f32, f32) {
        (((p.x - self.ox) * self.k) as f32, ((self.oy - p.y) * self.k) as f32)
    }

    pub fn rings(&self, rings: impl Iterator<Item = impl AsRef<[Pt]>>, close: bool) -> Option<tiny_skia::Path> {
        let mut pb = PathBuilder::new();
        for ring in rings {
            for (i, p) in ring.as_ref().iter().enumerate() {
                let (x, y) = self.px(*p);
                if i == 0 { pb.move_to(x, y) } else { pb.line_to(x, y) }
            }
            if close {
                pb.close();
            }
        }
        pb.finish()
    }

    /// Run `draw` on each pixmap `color` affects, with the paint for that pixmap.
    pub fn each(&self, canvas: &mut Canvas, color: Rgba, item: &Item, mut draw: impl FnMut(&mut Pixmap, &Paint)) {
        if self.mode == Mode::ClassId {
            let id = item.class + 1;
            let mut p = Paint::default();
            p.set_color_rgba8((id >> 16) as u8, (id >> 8) as u8, id as u8, 255);
            p.anti_alias = false;
            return draw(&mut canvas.pms[0], &p);
        }
        let (plate, coverage) = self.scene.inks.assign(color);
        match item.blend {
            // Printing no ink changes nothing.
            Blend::Multiply if coverage == 0 => {}
            Blend::Multiply => draw(&mut canvas.pms[plate as usize / 3], &plate_paint(plate as usize / 3, plate, coverage, true, self.aa)),
            Blend::Normal => {
                for i in 0..2 {
                    draw(&mut canvas.pms[i], &plate_paint(i, plate, coverage, false, self.aa));
                }
            }
            // Erasing with no ink (white) clears nothing.
            Blend::Erase if coverage == 0 => {}
            Blend::Erase => {
                // Darken is a per-channel minimum: zero the plate's channel, keep the rest.
                let mut rgb = [255u8; 3];
                rgb[plate as usize % 3] = 0;
                let mut p = Paint::default();
                p.set_color_rgba8(rgb[0], rgb[1], rgb[2], 255);
                p.anti_alias = self.aa;
                p.blend_mode = BlendMode::Darken;
                draw(&mut canvas.pms[plate as usize / 3], &p);
            }
        }
    }

    pub fn stroke(&self, s: &StrokeStyle, scale: f32) -> Stroke {
        let mut st = Stroke {
            width: s.width as f32 * scale,
            line_cap: match s.cap {
                Cap::Butt => LineCap::Butt,
                Cap::Round => LineCap::Round,
                Cap::Square => LineCap::Square,
            },
            line_join: match s.join {
                Join::Miter => LineJoin::Miter,
                Join::Round => LineJoin::Round,
                Join::Bevel => LineJoin::Bevel,
            },
            ..Stroke::default()
        };
        if s.dash.len() >= 2 && s.dash.len().is_multiple_of(2) {
            st.dash = StrokeDash::new(s.dash.iter().map(|d| *d as f32 * scale).collect(), s.dash_offset as f32 * scale);
        }
        st
    }

    pub fn symbol(&self, canvas: &mut Canvas, sym: u32, t: Transform, item: &Item) {
        for (path, fill, even_odd, stroke) in &self.symbols[sym as usize].parts {
            let Some(path) = path else { continue };
            if let Some(c) = fill {
                let rule = if *even_odd { FillRule::EvenOdd } else { FillRule::Winding };
                self.each(canvas, *c, item, |pm, paint| pm.fill_path(path, paint, rule, t, None));
            }
            if let Some(s) = stroke {
                let st = self.stroke(s, 1.0);
                self.each(canvas, s.color, item, |pm, paint| pm.stroke_path(path, paint, &st, t, None));
            }
        }
    }

    /// Pattern `id` drawn across the tile on transparent layers, one per plate
    /// pixmap. Each mark knocks out within the layer, so later marks sit on top.
    pub fn pattern_layers(&self, id: u32, w: u32, h: u32) -> [Pixmap; 2] {
        let pat = &self.scene.patterns[id as usize];
        let mut layers = [Pixmap::new(w, h).expect("tile size"), Pixmap::new(w, h).expect("tile size")];
        let mpm = self.scene.metres_per_mm;
        // Paper mm of the tile's top-left corner; patterns are anchored at ground (0, 0).
        let (x0, y0) = (self.ox / mpm, -self.oy / mpm);
        let (x1, y1) = (x0 + w as f64 / self.ppm as f64, y0 + h as f64 / self.ppm as f64);
        let (tw, th) = (pat.tile[0], pat.tile[1]);
        for j in (y0 / th).floor() as i64 - 1..=(y1 / th).floor() as i64 + 1 {
            for i in (x0 / tw).floor() as i64 - 1..=(x1 / tw).floor() as i64 + 1 {
                for (sym, place) in &pat.items {
                    let m = place.0;
                    let (ex, ey) = (i as f64 * tw + m[4] - x0, j as f64 * th + m[5] - y0);
                    let t = Transform::from_row(m[0] as f32, m[1] as f32, m[2] as f32, m[3] as f32, ex as f32, ey as f32).post_scale(self.ppm, self.ppm);
                    for (path, fill, even_odd, stroke) in &self.symbols[*sym as usize].parts {
                        let Some(path) = path else { continue };
                        for (pm, layer) in layers.iter_mut().enumerate() {
                            if let Some(c) = fill {
                                let (plate, cov) = self.scene.inks.assign(*c);
                                let rule = if *even_odd { FillRule::EvenOdd } else { FillRule::Winding };
                                layer.fill_path(path, &plate_paint(pm, plate, cov, false, self.aa), rule, t, None);
                            }
                            if let Some(s) = stroke {
                                let (plate, cov) = self.scene.inks.assign(s.color);
                                layer.stroke_path(path, &plate_paint(pm, plate, cov, false, self.aa), &self.stroke(s, 1.0), t, None);
                            }
                        }
                    }
                }
            }
        }
        layers
    }

    /// Fill `path` with pattern layers, overprinting or knocking out.
    pub fn fill_with_layers(&self, canvas: &mut Canvas, layers: &[Pixmap; 2], path: &tiny_skia::Path, blend: Blend) {
        for (pm, layer) in canvas.pms.iter_mut().zip(layers) {
            let mut paint = Paint { anti_alias: self.aa, ..Paint::default() };
            paint.blend_mode = if blend == Blend::Normal { BlendMode::SourceOver } else { BlendMode::Lighten };
            paint.shader = Pattern::new(layer.as_ref(), SpreadMode::Pad, FilterQuality::Nearest, 1.0, Transform::identity());
            pm.fill_path(path, &paint, FillRule::EvenOdd, Transform::identity(), None);
        }
    }
}
