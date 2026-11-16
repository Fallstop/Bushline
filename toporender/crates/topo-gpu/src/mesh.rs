//! Turns a scene into GPU-ready buffers. Pure CPU work with no GPU types, so
//! it can run on a worker thread.
//!
//! Everything becomes one of two things: indexed triangles (fills, symbols,
//! glyphs) or line-segment instances (strokes). Overprinted marks commute
//! (each plate keeps its maximum), so they are batched into one draw of each
//! kind; only knock-outs force an ordered break.

pub use crate::buffers::{Cmd, CmdKind, LineInst, TileMesh, TriVertex};
use crate::quant::{DraftLine, cut_segment, quantise};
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
/// Points in one polygon. Tessellation time grows faster than linearly with a
/// polygon's crossings; real polygons cut to a tile are far smaller.
const MAX_FILL_POINTS: usize = 60_000;
/// A tile that takes longer than this to mesh is abandoned, whatever it is
/// doing: the limit is checked between marks and inside every tessellation.
/// Real tiles take tens of milliseconds on a desktop.
pub const DEADLINE: std::time::Duration = std::time::Duration::from_secs(5);

/// Curve flattening tolerance in paper mm.
const TOLERANCE: f32 = 0.004;

/// A symbol or glyph tessellated once in its own space.
struct Shape {
    parts: Vec<(Mesh, u32)>,
}

struct Builder<'a> {
    scene: &'a Scene,
    out: TileMesh,
    /// Vertices and line segments in tile-local metres, put on a grid once
    /// the tile's extent is known.
    verts: Vec<([f32; 2], u32)>,
    lines: Vec<DraftLine>,
    /// Pending overprint work, flushed before any knock-out.
    over_tris: Vec<u32>,
    over_patterns: Vec<u32>,
    over_lines: Vec<DraftLine>,
    /// Whether everything pending is type, printed since the last halo.
    pending_type_only: bool,
    /// What part of a label is being emitted: its halo (`Some(true)`), its
    /// type (`Some(false)`), or neither.
    label: Option<bool>,
    symbols: HashMap<u32, Shape>,
    glyphs: HashMap<(u32, u16), Option<(LyonPath, Mesh)>>,
    /// Halo outlines by font, glyph and stroke width in font units.
    halos: HashMap<(u32, u16, u32), Mesh>,
    dash_ids: BTreeMap<Vec<u32>, u32>,
    /// Set once the tile has outgrown what a renderer should be asked to hold.
    overflow: bool,
    /// Vertices tessellated so far, whether or not they were drawn.
    total: usize,
    deadline: web_time::Instant,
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
        let _ = self.fill.tessellate_path(
            path,
            &opts,
            &mut Sink { mesh: &mut mesh, overflow: &mut self.overflow, total: &mut self.total, deadline: self.deadline },
        );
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
        let _ = self.stroke.tessellate_path(
            path,
            &opts,
            &mut Sink { mesh: &mut mesh, overflow: &mut self.overflow, total: &mut self.total, deadline: self.deadline },
        );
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
    fn emit(&mut self, mesh: &Mesh, ink: u32, mode: u8, place: impl Fn([f32; 2]) -> [f32; 2]) {
        let pattern = ink >> 16 != 0;
        // Erasing with no ink (white) clears nothing, whatever kind of mark asks.
        if mode == 2 && !pattern && ink & 0xff == 0 {
            return;
        }
        if self.verts.len() + mesh.vertices.len() > MAX_VERTS
            || self.out.indices.len() + self.over_tris.len() + self.over_patterns.len() + mesh.indices.len() > MAX_INDICES
        {
            self.overflow = true;
        }
        if self.overflow {
            return;
        }
        let base = self.verts.len() as u32;
        self.verts.extend(mesh.vertices.iter().map(|v| (place(*v), ink)));
        let idx = mesh.indices.iter().map(|i| base + i);
        if mode == 2 && self.label == Some(true) && self.halo_joins_last() {
            // The previous label's halo is the last command and only its type
            // is pending: this halo joins that one, ahead of the type.
            let start = self.out.indices.len() as u32;
            self.out.indices.extend(idx);
            self.cmd(CmdKind::Tris, 2, start, mesh.indices.len() as u32);
        } else if mode != 0 {
            self.flush();
            let start = self.out.indices.len() as u32;
            self.out.indices.extend(idx);
            self.cmd(if pattern { CmdKind::Patterns } else { CmdKind::Tris }, mode, start, mesh.indices.len() as u32);
        } else if pattern {
            self.pending_type_only = false;
            self.over_patterns.extend(idx);
        } else {
            self.pending_type_only &= self.label == Some(false);
            self.over_tris.extend(idx);
        }
    }

    /// Whether an erase can join the last command instead of following the
    /// pending overprints: they are only type, and the last command is an
    /// erase they follow. Halos erase what lies beneath a label; moved ahead
    /// of the labels printed since the last halo, one no longer erases
    /// another label's type where the two touch, and nothing else changes.
    fn halo_joins_last(&self) -> bool {
        self.pending_type_only
            && self.over_patterns.is_empty()
            && self.over_lines.is_empty()
            && self.out.cmds.last().is_some_and(|c| c.kind == CmdKind::Tris && c.mode == 2 && c.start + c.count == self.out.indices.len() as u32)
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
        self.pending_type_only = true;
        let tris = std::mem::take(&mut self.over_tris);
        let start = self.out.indices.len() as u32;
        self.out.indices.extend(&tris);
        self.cmd(CmdKind::Tris, 0, start, tris.len() as u32);
        let pats = std::mem::take(&mut self.over_patterns);
        let start = self.out.indices.len() as u32;
        self.out.indices.extend(&pats);
        self.cmd(CmdKind::Patterns, 0, start, pats.len() as u32);
        let lines = std::mem::take(&mut self.over_lines);
        let start = self.lines.len() as u32;
        self.lines.extend(&lines);
        self.cmd(CmdKind::Lines, 0, start, lines.len() as u32);
    }

    /// The dash pattern's index in `TileMesh::dashes` plus one, or 0 for a solid line.
    fn dash(&mut self, s: &StrokeStyle) -> u32 {
        if s.dash.len() < 2 {
            return 0;
        }
        let d = |i: usize| s.dash[i % s.dash.len()] as f32;
        let pat = [d(0), d(1), d(2), d(3)];
        let key: Vec<u32> = pat.iter().map(|v| v.to_bits()).collect();
        if let Some(id) = self.dash_ids.get(&key) {
            return *id;
        }
        // The shader's dash table has 32 slots; beyond that a line is drawn solid.
        if self.out.dashes.len() >= 32 || pat.iter().sum::<f32>() <= 0.0 {
            return 0;
        }
        let id = self.out.dashes.len() as u32 + 1;
        self.out.dashes.push(pat);
        self.dash_ids.insert(key, id);
        id
    }
}

/// Build the buffers for `scene`, with coordinates relative to `origin`.
/// `owns` is the tile's own box; `None` draws everything in the scene.
/// Fails if the tile would need more than the caps above: no real tile comes
/// close, and a renderer must never be handed buffers it cannot allocate.
pub fn build(scene: &Scene, origin: Pt, owns: Option<BBox>) -> Result<TileMesh> {
    build_until(scene, origin, owns, web_time::Instant::now() + DEADLINE)
}

/// `build` with the caller's deadline, for work that spans several builds.
pub fn build_until(scene: &Scene, origin: Pt, owns: Option<BBox>, deadline: web_time::Instant) -> Result<TileMesh> {
    let mpm = scene.metres_per_mm;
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
        pending_type_only: false,
        label: None,
        verts: Vec::new(),
        lines: Vec::new(),
        symbols: HashMap::new(),
        glyphs: HashMap::new(),
        halos: HashMap::new(),
        dash_ids: BTreeMap::new(),
        overflow: false,
        total: 0,
        deadline,
        fill: FillTessellator::new(),
        stroke: StrokeTessellator::new(),
    };
    let local = |p: Pt| [(p.x - origin.x) as f32, (p.y - origin.y) as f32];
    // Line segments are cut to the tile's box and an eighth of a tile round it.
    let reach = owns.map(|b| b.grow((b.max_x - b.min_x).max(b.max_y - b.min_y) / 8.0));
    for item in &scene.items {
        // Stop at the first limit: size, or time (a hostile shape can be slow well below the size caps).
        if b.overflow || web_time::Instant::now() > b.deadline {
            b.overflow = true;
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
                // Pattern coordinates come from the position (see `Renderer::upload`).
                let ink = match paint {
                    Paint::Solid(c) => pack(scene, *c),
                    Paint::Pattern(p) => (p + 1) << 16,
                };
                // One polygon at a time: holes are even-odd within a polygon, but
                // separate polygons that overlap must both paint.
                for rings in polys {
                    if rings.iter().map(Vec::len).sum::<usize>() > MAX_FILL_POINTS {
                        b.overflow = true;
                        break;
                    }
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
                    b.emit(&mesh, ink, knockout, |v| v);
                }
            }
            Prim::Stroke { lines, closed, stroke } => {
                let (ink, dash) = (pack(scene, stroke.color), b.dash(stroke) << 18);
                let butt = stroke.cap == Cap::Butt && !*closed;
                let mut insts = Vec::new();
                for line in lines {
                    if b.lines.len() + b.over_lines.len() + insts.len() > MAX_LINES {
                        b.overflow = true;
                        break;
                    }
                    let n = line.len();
                    let segs = if *closed { n } else { n.saturating_sub(1) };
                    let mut dist = stroke.dash_offset;
                    for i in 0..segs {
                        let (p0, p1) = (line[i], line[(i + 1) % n]);
                        let len = p0.dist(p1) / mpm;
                        // A segment can run far past the tile (grid lines cross the
                        // country); keep the part near it, so the vertex grid stays fine.
                        if let Some((t0, t1)) = reach.map_or(Some((0.0, 1.0)), |r| cut_segment(p0, p1, &r)) {
                            let at = |t: f64| {
                                if t == 0.0 {
                                    p0
                                } else if t == 1.0 {
                                    p1
                                } else {
                                    Pt::new(p0.x + (p1.x - p0.x) * t, p0.y + (p1.y - p0.y) * t)
                                }
                            };
                            // A cut end is far outside the tile, so its cap never shows.
                            let caps = (butt && i == 0 && t0 == 0.0) as u32 | ((butt && i + 1 == segs && t1 == 1.0) as u32) << 1;
                            let style = ink | caps << 16 | dash;
                            let dist0 = (dist + t0 * len) as f32;
                            insts.push(DraftLine { p0: local(at(t0)), p1: local(at(t1)), dist0, width: stroke.width as f32, style });
                        }
                        dist += len;
                    }
                }
                if knockout != 0 {
                    b.flush();
                    let start = b.lines.len() as u32;
                    b.lines.extend(&insts);
                    b.cmd(CmdKind::Lines, knockout, start, insts.len() as u32);
                } else {
                    b.over_lines.extend(insts);
                }
            }
            Prim::Markers { symbol, instances } => {
                // Nothing to draw: do not spend tessellation on it.
                if instances.is_empty() {
                    continue;
                }
                b.symbol(*symbol);
                let shape = b.symbols.remove(symbol).expect("just built");
                for inst in instances {
                    let (sn, cs) = inst.angle.sin_cos();
                    let (k, at) = (inst.scale * mpm as f32, local(inst.at));
                    for (mesh, ink) in &shape.parts {
                        // Symbol space is mm with y down; rotate clockwise, then flip to y north.
                        b.emit(mesh, *ink, knockout, |v| [at[0] + (v[0] * cs - v[1] * sn) * k, at[1] - (v[0] * sn + v[1] * cs) * k]);
                    }
                }
                b.symbols.insert(*symbol, shape);
            }
            Prim::Glyphs { font, color, halo, glyphs } => {
                let Some(set) = scene.glyph_sets.get(*font as usize) else { continue };
                let upm = set.units_per_em;
                let ink = pack(scene, *color);
                // The halo erases the text's ink round every glyph before the text prints.
                let passes: &[bool] = if *halo > 0.0 { &[true, false] } else { &[false] };
                for &erasing in passes {
                    b.label = Some(erasing);
                    for g in glyphs {
                        if !b.glyphs.contains_key(&(*font, g.id)) {
                            // Tessellate in font units; the tolerance scales with a typical 2 mm em.
                            let entry = set.glyphs.get(&g.id).filter(|p| !p.0.is_empty()).map(|outline| {
                                let path = lyon_path(&outline.0);
                                let mut mesh = Mesh::new();
                                let opts = FillOptions::tolerance(TOLERANCE * upm / 2.0).with_fill_rule(FillRule::NonZero);
                                let _ = b.fill.tessellate_path(
                                    &path,
                                    &opts,
                                    &mut Sink { mesh: &mut mesh, overflow: &mut b.overflow, total: &mut b.total, deadline: b.deadline },
                                );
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
                            [at[0] + x * cs - y * sn, at[1] - (x * sn + y * cs)]
                        };
                        if erasing {
                            // Halo width in font units for this glyph's size, in coarse steps so meshes are shared.
                            let width = ((2.0 * halo * upm / g.size).min(2.0 * upm) / 8.0).round().max(1.0) * 8.0;
                            let key = (*font, g.id, width as u32);
                            if !b.halos.contains_key(&key) {
                                let mut ring = Mesh::new();
                                let opts = StrokeOptions::tolerance(TOLERANCE * upm / 2.0).with_line_width(width).with_line_join(LineJoin::Round);
                                let _ = b.stroke.tessellate_path(
                                    &path,
                                    &opts,
                                    &mut Sink { mesh: &mut ring, overflow: &mut b.overflow, total: &mut b.total, deadline: b.deadline },
                                );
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
                b.label = None;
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
    if b.overflow || b.lines.len() + b.over_lines.len() > MAX_LINES {
        bail!("tile needs more geometry than the renderer allows");
    }
    b.flush();
    let mut out = b.out;
    quantise(&mut out, &b.verts, &b.lines);
    Ok(out)
}

#[cfg(test)]
#[path = "mesh_tests.rs"]
mod tests;
