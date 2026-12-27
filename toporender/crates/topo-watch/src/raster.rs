//! Draws a scene as classes, pixel by pixel. One style millimetre is one
//! pixel: each level's style sets its scale so that widths are whole pixels.

use crate::class::{self, Ink};
use crate::line::{self, Step};
use topo_core::clip;
use topo_core::geom::{BBox, Pt};
use topo_core::path::Seg;
use topo_core::scene::{Paint, Prim, RasterLayer, Scene, StrokeStyle, Symbol};
use topo_core::style::Rgba;

pub struct Canvas {
    pub w: i32,
    pub h: i32,
    /// Position of pixel (0, 0) on the level's national pixel grid.
    pub gx: i64,
    pub gy: i64,
    pub px: Vec<u8>,
}

/// Relief samples darker than this are drawn as shade. LINZ's shade runs from 201
/// on slopes facing away from the light to 254, and flat ground is near 240.
const SHADE_BELOW: f32 = 216.0;

impl Canvas {
    pub fn new(gx: i64, gy: i64, w: i32, h: i32) -> Canvas {
        Canvas { w, h, gx, gy, px: vec![class::PAPER; (w * h) as usize] }
    }

    fn put(&mut self, x: i32, y: i32, ink: Ink) {
        if x >= 0 && y >= 0 && x < self.w && y < self.h && class::marks(ink.pattern, self.gx + x as i64, self.gy + y as i64) {
            self.px[(y * self.w + x) as usize] = ink.class;
        }
    }

    fn block(&mut self, x: i32, y: i32, w: i32, h: i32, ink: Ink) {
        for yy in y..y + h {
            for xx in x..x + w {
                self.put(xx, yy, ink);
            }
        }
    }

    /// A pen `width` pixels across centred on a pixel.
    fn dab(&mut self, x: i32, y: i32, width: i32, ink: Ink) {
        match width {
            ..=1 => self.put(x, y, ink),
            2 => self.block(x, y, 2, 2, ink),
            3 => {
                self.block(x - 1, y, 3, 1, ink);
                self.block(x, y - 1, 1, 3, ink);
            }
            n => {
                let r = n as f32 / 2.0;
                let c = (n - 1) as f32 / 2.0;
                for j in 0..n {
                    for i in 0..n {
                        if (i as f32 - c).hypot(j as f32 - c) < r {
                            self.put(x + i - (n - 1) / 2, y + j - (n - 1) / 2, ink);
                        }
                    }
                }
            }
        }
    }

    pub fn draw(&mut self, scene: &Scene, metres_per_px: f64) {
        let k = 1.0 / metres_per_px;
        // National grid: x grows east from NZTM 0, y grows south from NZTM 0.
        let (gx, gy) = (self.gx as f64, self.gy as f64);
        let to = move |p: Pt| (p.x * k - gx, -p.y * k - gy);
        let view = BBox::new(
            self.gx as f64 * metres_per_px,
            -(self.gy as f64 + self.h as f64) * metres_per_px,
            (self.gx as f64 + self.w as f64) * metres_per_px,
            -(self.gy as f64) * metres_per_px,
        );
        let reach = view.grow(16.0 * metres_per_px);
        let mut shaded = false;
        for item in &scene.items {
            if !item.bbox.intersects(&reach) {
                continue;
            }
            match &item.prim {
                Prim::Fill { polys, paint: Paint::Solid(c) } => {
                    for rings in polys {
                        let rings: Vec<Vec<(f64, f64)>> =
                            rings.iter().map(|r| clip::ring_to_box(r, &reach)).filter(|r| r.len() >= 3).map(|r| r.into_iter().map(to).collect()).collect();
                        self.fill(&rings, (*c).into());
                    }
                }
                Prim::Stroke { lines, closed, stroke } => {
                    for l in lines {
                        for run in clip::line_runs(l, *closed, stroke.dash.is_empty(), &reach) {
                            let mut pts: Vec<(f64, f64)> = run.points.iter().map(|p| to(*p)).collect();
                            if run.whole_ring && pts.first() != pts.last() {
                                pts.push(pts[0]);
                            }
                            self.stroke(&line::trace(&line::simplify(&pts, 0.35), run.start * k), stroke);
                        }
                    }
                }
                Prim::Markers { symbol, instances } => {
                    let Some((w, h, ink)) = stamp(&scene.symbols[*symbol as usize]) else { continue };
                    for i in instances {
                        let (x, y) = to(i.at);
                        self.block((x - w as f64 / 2.0).round() as i32, (y - h as f64 / 2.0).round() as i32, w, h, ink);
                    }
                }
                Prim::Raster(r) if !shaded => {
                    shaded = true;
                    self.shade(&scene.rasters[*r as usize], metres_per_px);
                }
                _ => {}
            }
        }
    }

    /// Even-odd fill of the pixels whose middles are inside.
    fn fill(&mut self, rings: &[Vec<(f64, f64)>], ink: Ink) {
        let mut rows: Vec<Vec<f64>> = vec![Vec::new(); self.h as usize];
        for r in rings {
            for i in 0..r.len() {
                let (a, b) = (r[i], r[(i + 1) % r.len()]);
                let (a, b) = if a.1 <= b.1 { (a, b) } else { (b, a) };
                let first = (a.1 - 0.5).ceil().max(0.0) as i64;
                let last = ((b.1 - 0.5).ceil() as i64).min(self.h as i64);
                for y in first..last {
                    let t = (y as f64 + 0.5 - a.1) / (b.1 - a.1);
                    rows[y as usize].push(a.0 + (b.0 - a.0) * t);
                }
            }
        }
        for (y, xs) in rows.iter_mut().enumerate() {
            xs.sort_by(f64::total_cmp);
            for s in xs.as_chunks::<2>().0 {
                let (x0, x1) = ((s[0] - 0.5).ceil().max(0.0) as i32, ((s[1] - 0.5).ceil() as i32).min(self.w));
                for x in x0..x1 {
                    self.put(x, y as i32, ink);
                }
            }
        }
    }

    fn stroke(&mut self, steps: &[Step], s: &StrokeStyle) {
        let ink = s.color.into();
        let width = s.width.round() as i32;
        let period: f64 = s.dash.iter().sum();
        for st in steps {
            if period > 0.0 {
                let mut d = (st.at + s.dash_offset).rem_euclid(period);
                let on = s.dash.iter().enumerate().find_map(|(i, len)| {
                    if d < *len {
                        return Some(i % 2 == 0);
                    }
                    d -= len;
                    None
                });
                if on != Some(true) {
                    continue;
                }
            }
            self.dab(st.x, st.y, width, ink);
        }
    }

    /// Turns the land tints under dark relief into their shaded classes.
    /// Smoothed first, so the shade is a few clean shapes and not speckle.
    fn shade(&mut self, r: &RasterLayer, metres_per_px: f64) {
        let blurred = blur(r, (metres_per_px * 2.2).max(30.0));
        for y in 0..self.h {
            for x in 0..self.w {
                let gx = (self.gx as f64 + x as f64 + 0.5) * metres_per_px;
                let gy = -(self.gy as f64 + y as f64 + 0.5) * metres_per_px;
                let (sx, sy) = (((gx - r.origin.x) / r.pixel) as i64, ((r.origin.y - gy) / r.pixel) as i64);
                if sx < 0 || sy < 0 || sx >= r.width as i64 || sy >= r.height as i64 {
                    continue;
                }
                if blurred[(sy * r.width as i64 + sx) as usize] < SHADE_BELOW {
                    let p = &mut self.px[(y * self.w + x) as usize];
                    *p = class::shaded(*p);
                }
            }
        }
    }
}

/// Two passes of a box blur `radius` metres either way.
fn blur(r: &RasterLayer, radius: f64) -> Vec<f32> {
    let (w, h) = (r.width as usize, r.height as usize);
    let n = (radius / r.pixel).round().max(1.0) as usize;
    let mut a: Vec<f32> = r.data.iter().map(|v| *v as f32).collect();
    let mut b = vec![0.0; a.len()];
    let pass = |src: &[f32], dst: &mut [f32], len: usize, count: usize, step: usize, stride: usize| {
        for c in 0..count {
            let at = |i: usize| c * stride + i * step;
            let mut sum = 0.0;
            for i in 0..(n + 1).min(len) {
                sum += src[at(i)];
            }
            for i in 0..len {
                let (lo, hi) = (i.saturating_sub(n), (i + n).min(len - 1));
                dst[at(i)] = sum / (hi - lo + 1) as f32;
                if i + n + 1 < len {
                    sum += src[at(i + n + 1)];
                }
                if i >= n {
                    sum -= src[at(i - n)];
                }
            }
        }
    };
    for _ in 0..2 {
        pass(&a, &mut b, w, h, 1, w);
        pass(&b, &mut a, h, w, w, 1);
    }
    a
}

/// A marker is a block of pixels: the first part's box, in its own colour.
fn stamp(s: &Symbol) -> Option<(i32, i32, Ink)> {
    let part = s.parts.first()?;
    let mut b = BBox::EMPTY;
    for seg in &part.path.0 {
        if let Seg::Move(p) | Seg::Line(p) = seg {
            b.add(*p);
        }
    }
    let colour: Rgba = part.fill?;
    Some(((b.width().round() as i32).max(1), (b.height().round() as i32).max(1), colour.into()))
}
