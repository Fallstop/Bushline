//! Turns a scene into GPU-ready buffers. Pure CPU work with no GPU types, so
//! it can run on a worker thread.
//!
//! Everything becomes one of two things: indexed triangles (fills, symbols,
//! glyphs) or line-segment instances (strokes). Overprinted marks commute
//! (each plate keeps its maximum), so they are batched into one draw of each
//! kind; only knock-outs force an ordered break.

pub use crate::buffers::{Cmd, CmdKind, LineInst, TileMesh, TriVertex};
use crate::sink::{Mesh, Sink};
use anyhow::{Result, bail};
use lyon::math::point;
use lyon::path::Path as LyonPath;
use lyon::tessellation::{FillOptions, FillRule, FillTessellator, LineCap, LineJoin, StrokeOptions, StrokeTessellator};
use std::collections::{BTreeMap, HashMap};
use topo_core::geom::{BBox, Pt};
use topo_core::path::Seg;
use topo_core::scene::{Paint, Prim, Scene, StrokeStyle};
use topo_core::style::{Blend, Cap, Join, Rgba};

/// Caps on one tile's buffers: 60 MB of vertices, 48 MB of indices and
/// 108 MB of line instances at most, each inside every backend's buffer limit.
const MAX_VERTS: usize = 3_000_000;
const MAX_INDICES: usize = 12_000_000;
const MAX_LINES: usize = 3_000_000;

/// Curve flattening tolerance in paper mm.
const TOLERANCE: f32 = 0.004;

/// A symbol or glyph tessellated once in its own space.
struct Shape {
    parts: Vec<(Mesh, u32)>,
}

struct Builder<'a> {
    scene: &'a Scene,
    out: TileMesh,
    /// Pending overprint work, flushed before any knock-out.
    over_tris: Vec<u32>,
    over_patterns: Vec<u32>,
    over_lines: Vec<LineInst>,
    symbols: HashMap<u32, Shape>,
    glyphs: HashMap<(u32, u16), Option<(LyonPath, Mesh)>>,
    /// Halo outlines by font, glyph and stroke width in font units.
    halos: HashMap<(u32, u16, u32), Mesh>,
    dash_ids: BTreeMap<Vec<u32>, f32>,
    /// Set once the tile has outgrown what a renderer should be asked to hold.
    overflow: bool,
    fill: FillTessellator,
    stroke: StrokeTessellator,
}

fn pack(scene: &Scene, c: Rgba) -> u32 {
    let (plate, cov) = scene.inks.assign(c);
    cov as u32 | (plate as u32) << 8
}

fn lyon_path(segs: &[Seg]) -> LyonPath {
    let mut b = LyonPath::builder();
    let mut open = false;
    let p = |q: Pt| point(q.x as f32, q.y as f32);
    for s in segs {
        match *s {
            Seg::Move(q) => {
                if open {
                    b.end(false);
                }
                b.begin(p(q));
                open = true;
            }
            Seg::Line(q) if open => {
                b.line_to(p(q));
            }
            Seg::Quad(a, q) if open => {
                b.quadratic_bezier_to(p(a), p(q));
            }
            Seg::Cubic(a, c, q) if open => {
                b.cubic_bezier_to(p(a), p(c), p(q));
            }
            Seg::Close if open => {
                b.end(true);
                open = false;
            }
            _ => {}
        }
    }
    if open {
        b.end(false);
    }
    b.build()
}

impl Builder<'_> {
    fn fill_mesh(&mut self, path: &LyonPath, even_odd: bool) -> Mesh {
        let mut mesh = Mesh::new();
        let rule = if even_odd { FillRule::EvenOdd } else { FillRule::NonZero };
        let opts = FillOptions::tolerance(TOLERANCE).with_fill_rule(rule);
        let _ = self.fill.tessellate_path(path, &opts, &mut Sink { mesh: &mut mesh, overflow: &mut self.overflow });
        mesh
    }

    fn stroke_mesh(&mut self, path: &LyonPath, s: &StrokeStyle) -> Mesh {
        let mut mesh = Mesh::new();
        let cap = match s.cap {
            Cap::Butt => LineCap::Butt,
            Cap::Round => LineCap::Round,
            Cap::Square => LineCap::Square,
        };
        let join = match s.join {
            Join::Miter => LineJoin::Miter,
            Join::Round => LineJoin::Round,
            Join::Bevel => LineJoin::Bevel,
        };
        let opts = StrokeOptions::tolerance(TOLERANCE).with_line_width(s.width as f32).with_line_cap(cap).with_line_join(join);
        let _ = self.stroke.tessellate_path(path, &opts, &mut Sink { mesh: &mut mesh, overflow: &mut self.overflow });
        mesh
    }

    fn symbol(&mut self, id: u32) {
        if self.symbols.contains_key(&id) {
            return;
        }
        let scene = self.scene;
        let mut parts = Vec::new();
        for part in &scene.symbols[id as usize].parts {
            let path = lyon_path(&part.path.0);
            if let Some(c) = part.fill {
                parts.push((self.fill_mesh(&path, part.even_odd), pack(scene, c)));
            }
            if let Some(s) = &part.stroke {
                parts.push((self.stroke_mesh(&path, s), pack(scene, s.color)));
            }
        }
        self.symbols.insert(id, Shape { parts });
    }

    /// Append triangles, mapping each mesh vertex to tile-local ground coordinates.
    fn emit(&mut self, mesh: &Mesh, ink: u32, mode: u8, place: impl Fn([f32; 2]) -> ([f32; 2], [f32; 2])) {
        let pattern = ink >> 16 != 0;
        // Erasing with no ink (white) clears nothing, whatever kind of mark asks.
        if mode == 2 && !pattern && ink & 0xff == 0 {
            return;
        }
        if self.out.verts.len() + mesh.vertices.len() > MAX_VERTS
            || self.out.indices.len() + self.over_tris.len() + self.over_patterns.len() + mesh.indices.len() > MAX_INDICES
        {
            self.overflow = true;
        }
        if self.overflow {
            return;
        }
        let base = self.out.verts.len() as u32;
        self.out.verts.extend(mesh.vertices.iter().map(|v| {
            let (pos, uv) = place(*v);
            TriVertex { pos, uv, ink }
        }));
        let idx = mesh.indices.iter().map(|i| base + i);
        if mode != 0 {
            self.flush();
            let start = self.out.indices.len() as u32;
            self.out.indices.extend(idx);
            self.cmd(if pattern { CmdKind::Patterns } else { CmdKind::Tris }, mode, start, mesh.indices.len() as u32);
        } else if pattern {
            self.over_patterns.extend(idx);
        } else {
            self.over_tris.extend(idx);
        }
    }

    fn cmd(&mut self, kind: CmdKind, mode: u8, start: u32, count: u32) {
        if count == 0 {
            return;
        }
        // Adjacent ranges of the same kind draw in order within one call.
        if let Some(last) = self.out.cmds.last_mut().filter(|l| l.kind == kind && l.mode == mode && l.start + l.count == start) {
            last.count += count;
            return;
        }
        self.out.cmds.push(Cmd { kind, mode, start, count });
    }

    /// Emit everything overprinted so far as one draw of each kind.
    fn flush(&mut self) {
        let tris = std::mem::take(&mut self.over_tris);
        let start = self.out.indices.len() as u32;
        self.out.indices.extend(&tris);
        self.cmd(CmdKind::Tris, 0, start, tris.len() as u32);
        let pats = std::mem::take(&mut self.over_patterns);
        let start = self.out.indices.len() as u32;
        self.out.indices.extend(&pats);
        self.cmd(CmdKind::Patterns, 0, start, pats.len() as u32);
        let lines = std::mem::take(&mut self.over_lines);
        let start = self.out.lines.len() as u32;
        self.out.lines.extend(&lines);
        self.cmd(CmdKind::Lines, 0, start, lines.len() as u32);
    }

    fn dash(&mut self, s: &StrokeStyle) -> f32 {
        if s.dash.len() < 2 {
            return -1.0;
        }
        let d = |i: usize| s.dash[i % s.dash.len()] as f32;
        let pat = [d(0), d(1), d(2), d(3)];
        let key: Vec<u32> = pat.iter().map(|v| v.to_bits()).collect();
        if let Some(id) = self.dash_ids.get(&key) {
            return *id;
        }
        // The shader's dash table has 32 slots; beyond that a line is drawn solid.
        if self.out.dashes.len() >= 32 || pat.iter().sum::<f32>() <= 0.0 {
            return -1.0;
        }
        let id = self.out.dashes.len() as f32;
        self.out.dashes.push(pat);
        self.dash_ids.insert(key, id);
        id
    }
}

/// Build the buffers for `scene`, with coordinates relative to `origin`.
/// `owns` is the tile's own box; `None` draws everything in the scene.
/// Fails if the tile would need more than the caps above: no real tile comes
/// close, and a renderer must never be handed buffers it cannot allocate.
pub fn build(scene: &Scene, origin: Pt, owns: Option<BBox>, fonts: &BTreeMap<String, Vec<u8>>) -> Result<TileMesh> {
    let mpm = scene.metres_per_mm;
    let faces: Vec<Option<ttf_parser::Face>> = scene.fonts.iter().map(|k| fonts.get(k).and_then(|d| ttf_parser::Face::parse(d, 0).ok())).collect();
    let mut b = Builder {
        scene,
        out: TileMesh {
            origin,
            clip: owns.map_or([-1e30, -1e30, 1e30, 1e30], |b| {
                [(b.min_x - origin.x) as f32, (b.min_y - origin.y) as f32, (b.max_x - origin.x) as f32, (b.max_y - origin.y) as f32]
            }),
            ..TileMesh::default()
        },
        over_tris: Vec::new(),
        over_patterns: Vec::new(),
        over_lines: Vec::new(),
        symbols: HashMap::new(),
        glyphs: HashMap::new(),
        halos: HashMap::new(),
        dash_ids: BTreeMap::new(),
        overflow: false,
        fill: FillTessellator::new(),
        stroke: StrokeTessellator::new(),
    };
    let local = |p: Pt| [(p.x - origin.x) as f32, (p.y - origin.y) as f32];
    for item in &scene.items {
        if b.overflow {
            break;
        }
        // Erasing with no ink (white) clears nothing; skip it as the CPU does.
        let colour = match &item.prim {
            Prim::Fill { paint: Paint::Solid(c), .. } | Prim::Glyphs { color: c, .. } => Some(*c),
            Prim::Stroke { stroke, .. } => Some(stroke.color),
            _ => None,
        };
        if item.blend == Blend::Erase && colour.is_some_and(|c| scene.inks.assign(c).1 == 0) {
            continue;
        }
        let knockout = match item.blend {
            Blend::Multiply => 0u8,
            Blend::Normal => 1,
            Blend::Erase => 2,
        };
        match &item.prim {
            Prim::Fill { polys, paint } => {
                let (ink, tile) = match paint {
                    Paint::Solid(c) => (pack(scene, *c), [1.0, 1.0]),
                    Paint::Pattern(p) => ((p + 1) << 16, scene.patterns[*p as usize].tile),
                };
                // Pattern space is paper mm anchored at ground (0, 0), y down, in units of
                // the pattern's repeat. Start from the tile's own phase so f32 stays precise.
                let (ux, uy) = ((origin.x / mpm / tile[0]).rem_euclid(1.0), (-origin.y / mpm / tile[1]).rem_euclid(1.0));
                // One polygon at a time: holes are even-odd within a polygon, but
                // separate polygons that overlap must both paint.
                for rings in polys {
                    let mut pb = LyonPath::builder();
                    for ring in rings.iter().filter(|r| r.len() >= 3) {
                        let l = local(ring[0]);
                        pb.begin(point(l[0], l[1]));
                        for p in &ring[1..] {
                            let l = local(*p);
                            pb.line_to(point(l[0], l[1]));
                        }
                        pb.end(true);
                    }
                    let mesh = b.fill_mesh(&pb.build(), true);
                    b.emit(&mesh, ink, knockout, |v| (v, [(ux + v[0] as f64 / mpm / tile[0]) as f32, (uy - v[1] as f64 / mpm / tile[1]) as f32]));
                }
            }
            Prim::Stroke { lines, closed, stroke } => {
                let (ink, dash) = (pack(scene, stroke.color), b.dash(stroke));
                let butt = stroke.cap == Cap::Butt && !*closed;
                let mut insts = Vec::new();
                for line in lines {
                    if b.out.lines.len() + b.over_lines.len() + insts.len() > MAX_LINES {
                        b.overflow = true;
                        break;
                    }
                    let n = line.len();
                    let segs = if *closed { n } else { n.saturating_sub(1) };
                    let mut dist = stroke.dash_offset;
                    for i in 0..segs {
                        let (p0, p1) = (line[i], line[(i + 1) % n]);
                        let caps = (butt && i == 0) as u32 | ((butt && i + 1 == segs) as u32) << 1;
                        insts.push(LineInst { p0: local(p0), p1: local(p1), dist0: dist as f32, width: stroke.width as f32, dash, caps: caps as f32, ink });
                        dist += p0.dist(p1) / mpm;
                    }
                }
                if knockout != 0 {
                    b.flush();
                    let start = b.out.lines.len() as u32;
                    b.out.lines.extend(&insts);
                    b.cmd(CmdKind::Lines, knockout, start, insts.len() as u32);
                } else {
                    b.over_lines.extend(insts);
                }
            }
            Prim::Markers { symbol, instances } => {
                b.symbol(*symbol);
                let shape = b.symbols.remove(symbol).expect("just built");
                for inst in instances {
                    let (sn, cs) = inst.angle.sin_cos();
                    let (k, at) = (inst.scale * mpm as f32, local(inst.at));
                    for (mesh, ink) in &shape.parts {
                        // Symbol space is mm with y down; rotate clockwise, then flip to y north.
                        b.emit(mesh, *ink, knockout, |v| ([at[0] + (v[0] * cs - v[1] * sn) * k, at[1] - (v[0] * sn + v[1] * cs) * k], [0.0; 2]));
                    }
                }
                b.symbols.insert(*symbol, shape);
            }
            Prim::Glyphs { font, color, halo, glyphs } => {
                let Some(face) = &faces[*font as usize] else { continue };
                let upm = face.units_per_em() as f32;
                let ink = pack(scene, *color);
                // The halo erases the text's ink round every glyph before the text prints.
                let passes: &[bool] = if *halo > 0.0 { &[true, false] } else { &[false] };
                for &erasing in passes {
                    for g in glyphs {
                        if !b.glyphs.contains_key(&(*font, g.id)) {
                            let mut ob = Outline(LyonPath::builder(), false);
                            let ok = face.outline_glyph(ttf_parser::GlyphId(g.id), &mut ob).is_some();
                            if ob.1 {
                                ob.0.end(false);
                            }
                            // Tessellate in font units; the tolerance scales with a typical 2 mm em.
                            let entry = ok.then(|| {
                                let path = ob.0.build();
                                let mut mesh = Mesh::new();
                                let opts = FillOptions::tolerance(TOLERANCE * upm / 2.0).with_fill_rule(FillRule::NonZero);
                                let _ = b.fill.tessellate_path(&path, &opts, &mut Sink { mesh: &mut mesh, overflow: &mut b.overflow });
                                (path, mesh)
                            });
                            b.glyphs.insert((*font, g.id), entry);
                        }
                        let Some((path, mesh)) = b.glyphs.remove(&(*font, g.id)).flatten() else { continue };
                        let (sn, cs) = g.angle.sin_cos();
                        let (kx, ky, at) = (g.size * g.stretch / upm * mpm as f32, g.size / upm * mpm as f32, local(g.at));
                        // Font units are y up: paper offset is (x, -y), rotated clockwise.
                        let place = |v: [f32; 2]| {
                            let (x, y) = (v[0] * kx, -v[1] * ky);
                            ([at[0] + x * cs - y * sn, at[1] - (x * sn + y * cs)], [0.0; 2])
                        };
                        if erasing {
                            // Halo width in font units for this glyph's size, in coarse steps so meshes are shared.
                            let width = ((2.0 * halo * upm / g.size).min(2.0 * upm) / 8.0).round().max(1.0) * 8.0;
                            let key = (*font, g.id, width as u32);
                            if !b.halos.contains_key(&key) {
                                let mut ring = Mesh::new();
                                let opts = StrokeOptions::tolerance(TOLERANCE * upm / 2.0).with_line_width(width).with_line_join(LineJoin::Round);
                                let _ = b.stroke.tessellate_path(&path, &opts, &mut Sink { mesh: &mut ring, overflow: &mut b.overflow });
                                b.halos.insert(key, ring);
                            }
                            let ring = b.halos.remove(&key).expect("just built");
                            b.emit(&ring, ink, 2, place);
                            b.emit(&mesh, ink, 2, place);
                            b.halos.insert(key, ring);
                        } else {
                            b.emit(&mesh, ink, knockout, place);
                        }
                        b.glyphs.insert((*font, g.id), Some((path, mesh)));
                    }
                }
            }
            Prim::Raster(r) => {
                // An overprinted tint commutes with the pending overprints; anything else is ordered.
                if knockout != 0 {
                    b.flush();
                }
                b.out.cmds.push(Cmd { kind: CmdKind::Raster(*r), mode: knockout, start: 0, count: 1 });
            }
        }
    }
    if b.overflow || b.out.lines.len() + b.over_lines.len() > MAX_LINES {
        bail!("tile needs more geometry than the renderer allows");
    }
    b.flush();
    Ok(b.out)
}

struct Outline(lyon::path::path::Builder, bool);

impl ttf_parser::OutlineBuilder for Outline {
    fn move_to(&mut self, x: f32, y: f32) {
        if self.1 {
            self.0.end(false);
        }
        self.0.begin(point(x, y));
        self.1 = true;
    }
    fn line_to(&mut self, x: f32, y: f32) {
        self.0.line_to(point(x, y));
    }
    fn quad_to(&mut self, x1: f32, y1: f32, x: f32, y: f32) {
        self.0.quadratic_bezier_to(point(x1, y1), point(x, y));
    }
    fn curve_to(&mut self, x1: f32, y1: f32, x2: f32, y2: f32, x: f32, y: f32) {
        self.0.cubic_bezier_to(point(x1, y1), point(x2, y2), point(x, y));
    }
    fn close(&mut self) {
        self.0.end(true);
        self.1 = false;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use topo_core::ink::InkModel;
    use topo_core::scene::Item;

    const BLACK: Rgba = Rgba([0, 0, 0, 255]);

    fn scene(items: Vec<Item>) -> Scene {
        let inks = InkModel::build(&[("black".into(), BLACK)], [BLACK], &[]);
        Scene { metres_per_mm: 50.0, inks, items, ..Scene::default() }
    }

    fn fill(polys: Vec<Vec<Vec<Pt>>>, blend: Blend) -> Item {
        Item { z: 0, class: 0, blend, bbox: BBox::new(-1e9, -1e9, 1e9, 1e9), prim: Prim::Fill { polys, paint: Paint::Solid(BLACK) } }
    }

    #[test]
    fn overprints_batch_and_knock_outs_stay_ordered() {
        let square = |x: f64| vec![vec![Pt::new(x, 0.0), Pt::new(x + 10.0, 0.0), Pt::new(x + 10.0, 10.0), Pt::new(x, 10.0)]];
        let s = scene(vec![
            fill(vec![square(0.0)], Blend::Multiply),
            fill(vec![square(20.0)], Blend::Normal),
            fill(vec![square(40.0)], Blend::Multiply),
            fill(vec![square(60.0)], Blend::Multiply),
        ]);
        let mesh = build(&s, Pt::new(0.0, 0.0), None, &BTreeMap::new()).unwrap();
        // Overprint, then the knock-out, then the two later overprints as one draw.
        let modes: Vec<(u8, u32)> = mesh.cmds.iter().map(|c| (c.mode, c.count)).collect();
        assert_eq!(modes, vec![(0, 6), (1, 6), (0, 12)]);
    }

    #[test]
    fn a_shape_that_tessellates_without_bound_fails_the_tile() {
        // Two interleaved combs: every tooth of one crosses every tooth of the
        // other, so the fill has millions of crossings from a few thousand points.
        let comb = |flip: bool| -> Vec<Pt> {
            let mut ring = Vec::new();
            for i in 0..1500 {
                let (a, b) = (i as f64 * 2.0, if i % 2 == 0 { 0.0 } else { 3000.0 });
                ring.push(if flip { Pt::new(b, a) } else { Pt::new(a, b) });
            }
            ring
        };
        let s = scene(vec![fill(vec![vec![comb(false), comb(true)]], Blend::Multiply)]);
        assert!(build(&s, Pt::new(0.0, 0.0), None, &BTreeMap::new()).is_err());
    }
}
