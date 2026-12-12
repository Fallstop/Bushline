//! Turns a scene into GPU-ready buffers. Pure CPU work with no GPU types, so
//! it can run on a worker thread.
//!
//! Everything becomes one of two things: indexed triangles (fills, symbols,
//! glyphs) or line-segment instances (strokes). Overprinted marks commute
//! (each plate keeps its maximum), so they are batched into one draw of each
//! kind; only knock-outs force an ordered break.

pub use crate::buffers::{Cmd, CmdKind, LineInst, TileMesh, TriVertex};
use crate::lines::Strokes;
use crate::quant::Grid;
use crate::sink::{Mesh, Sink};
use anyhow::{Result, bail};
use lyon::math::point;
use lyon::path::Path as LyonPath;
use lyon::path::iterator::FromPolyline;
use lyon::tessellation::{FillOptions, FillRule, FillTessellator, LineCap, LineJoin, StrokeOptions, StrokeTessellator};
use std::collections::{BTreeMap, HashMap};
use topo_core::geom::{BBox, Pt};
use topo_core::path::Seg;
use topo_core::scene::{Paint, Prim, Scene, StrokeStyle};
use topo_core::style::{Blend, Cap, Join, Rgba};

/// Caps on one tile's buffers: 24 MB of vertices, 48 MB of indices and
/// 60 MB of line instances at most, each inside every backend's buffer limit.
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
    /// Positions go onto one grid once the whole tile's extent is known.
    verts: Vec<([f32; 2], u32)>,
    lines: Strokes<'a>,
    /// Pending overprint work, flushed before any knock-out.
    over_tris: Vec<u32>,
    over_patterns: Vec<u32>,
    over_lines: usize,
    /// Whether everything pending is type, printed since the last halo.
    pending_type_only: bool,
    /// What part of a label is being emitted: its halo (`Some(true)`), its
    /// type (`Some(false)`), or neither.
    label: Option<bool>,
    dash_ids: BTreeMap<[u32; 4], u32>,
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
        let mut mesh = Mesh::with_capacity(64, 192);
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
        let mut mesh = Mesh::with_capacity(64, 192);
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

    fn symbol(&mut self, id: u32) -> Shape {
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
        Shape { parts }
    }

    /// Append triangles, mapping each mesh vertex to tile-local ground coordinates.
    fn emit(&mut self, mesh: &Mesh, ink: u32, mode: u8, place: impl Fn([f32; 2]) -> [f32; 2]) {
        let pattern = ink >> 16 != 0;
        // Erasing with no ink (white) clears nothing, whatever kind of mark asks.
        if mode == 2 && !pattern && ink & 0xff == 0 {
            return;
        }
        if self.verts.len() + mesh.vertices.len() > MAX_VERTS {
            self.overflow = true;
        }
        if self.overflow {
            return;
        }
        let base = self.verts.len() as u32;
        self.verts.extend(mesh.vertices.iter().map(|v| (place(*v), ink)));
        self.indices(&mesh.indices, base, pattern, mode);
    }

    fn indices(&mut self, indices: &[u32], base: u32, pattern: bool, mode: u8) {
        if self.out.indices.len() + self.over_tris.len() + self.over_patterns.len() + indices.len() > MAX_INDICES {
            self.overflow = true;
        }
        if self.overflow {
            return;
        }
        let idx = indices.iter().map(|i| base + i);
        if mode == 2 && self.label == Some(true) && self.halo_joins_last() {
            // The previous label's halo is the last command and only its type
            // is pending: this halo joins that one, ahead of the type.
            let start = self.out.indices.len() as u32;
            self.out.indices.extend(idx);
            self.cmd(CmdKind::Tris, 2, start, indices.len() as u32);
        } else if mode != 0 {
            self.flush();
            let start = self.out.indices.len() as u32;
            self.out.indices.extend(idx);
            self.cmd(if pattern { CmdKind::Patterns } else { CmdKind::Tris }, mode, start, indices.len() as u32);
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
            && self.over_lines == 0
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
        let start = self.out.indices.len() as u32;
        let tris = self.over_tris.len() as u32;
        if self.out.indices.is_empty() {
            std::mem::swap(&mut self.out.indices, &mut self.over_tris);
        } else {
            self.out.indices.append(&mut self.over_tris);
        }
        self.cmd(CmdKind::Tris, 0, start, tris);
        let start = self.out.indices.len() as u32;
        let pats = self.over_patterns.len() as u32;
        self.out.indices.append(&mut self.over_patterns);
        self.cmd(CmdKind::Patterns, 0, start, pats);
        self.cmd(CmdKind::Lines, 0, (self.lines.count - self.over_lines) as u32, self.over_lines as u32);
        self.over_lines = 0;
    }

    /// The dash pattern's index in `TileMesh::dashes` plus one, or 0 for a solid line.
    fn dash(&mut self, s: &StrokeStyle) -> u32 {
        if s.dash.len() < 2 {
            return 0;
        }
        let d = |i: usize| s.dash[i % s.dash.len()] as f32;
        let pat = [d(0), d(1), d(2), d(3)];
        let key = pat.map(f32::to_bits);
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
        over_lines: 0,
        pending_type_only: false,
        label: None,
        verts: Vec::new(),
        lines: Strokes::new(),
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
    let mut polygon = Mesh::with_capacity(0, 0);
    let mut symbols = HashMap::new();
    let mut letters = HashMap::new();
    // Halo outlines by font, glyph and stroke width in font units.
    let mut halos = HashMap::new();
    let mut type_runs = Vec::new();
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
                    let path = rings.iter().filter(|r| r.len() >= 3).flat_map(|ring| {
                        FromPolyline::closed(ring.iter().map(|p| {
                            let [x, y] = local(*p);
                            point(x, y)
                        }))
                    });
                    polygon.clear();
                    let opts = FillOptions::tolerance(TOLERANCE).with_fill_rule(FillRule::EvenOdd);
                    let _ =
                        b.fill.tessellate(path, &opts, &mut Sink { mesh: &mut polygon, overflow: &mut b.overflow, total: &mut b.total, deadline: b.deadline });
                    b.emit(&polygon, ink, knockout, |v| v);
                }
            }
            Prim::Stroke { lines, closed, stroke } => {
                let style = pack(scene, stroke.color) | b.dash(stroke) << 18;
                if knockout != 0 {
                    b.flush();
                }
                let start = b.lines.count;
                b.lines.add(lines, *closed, stroke, style, reach);
                if b.lines.count > MAX_LINES {
                    b.overflow = true;
                    break;
                }
                let count = b.lines.count - start;
                if knockout != 0 {
                    b.cmd(CmdKind::Lines, knockout, start as u32, count as u32);
                } else {
                    b.over_lines += count;
                }
            }
            Prim::Markers { symbol, instances } => {
                // Nothing to draw: do not spend tessellation on it.
                if instances.is_empty() {
                    continue;
                }
                let shape = symbols.entry(*symbol).or_insert_with(|| b.symbol(*symbol));
                for inst in instances {
                    let (sn, cs) = inst.angle.sin_cos();
                    let (k, at) = (inst.scale * mpm as f32, local(inst.at));
                    for (mesh, ink) in &shape.parts {
                        // Symbol space is mm with y down; rotate clockwise, then flip to y north.
                        b.emit(mesh, *ink, knockout, |v| [at[0] + (v[0] * cs - v[1] * sn) * k, at[1] - (v[0] * sn + v[1] * cs) * k]);
                    }
                }
            }
            Prim::Glyphs { font, color, halo, glyphs } => {
                let Some(set) = scene.glyph_sets.get(*font as usize) else { continue };
                let upm = set.units_per_em;
                let ink = pack(scene, *color);
                // The halo erases the text's ink round every glyph before
                // the type prints. Both passes use the same fill vertices.
                let erase = *halo > 0.0 && ink & 0xff != 0;
                b.label = Some(erase);
                for g in glyphs {
                    if b.overflow {
                        break;
                    }
                    let letter = letters.entry((*font, g.id)).or_insert_with(|| {
                        // Tessellate in font units; scale the tolerance with a typical 2 mm em.
                        let outline = set.glyphs.get(&g.id).filter(|p| !p.0.is_empty())?;
                        let path = lyon_path(&outline.0);
                        let mut mesh = Mesh::with_capacity(64, 192);
                        let opts = FillOptions::tolerance(TOLERANCE * upm / 2.0).with_fill_rule(FillRule::NonZero);
                        let _ = b.fill.tessellate_path(
                            &path,
                            &opts,
                            &mut Sink { mesh: &mut mesh, overflow: &mut b.overflow, total: &mut b.total, deadline: b.deadline },
                        );
                        Some((path, mesh))
                    });
                    let Some((path, mesh)) = letter.as_ref() else { continue };
                    let (sn, cs) = g.angle.sin_cos();
                    let (kx, ky, at) = (g.size * g.stretch / upm * mpm as f32, g.size / upm * mpm as f32, local(g.at));
                    // Font units are y up: paper offset is (x, -y), rotated clockwise.
                    let place = |v: [f32; 2]| {
                        let (x, y) = (v[0] * kx, -v[1] * ky);
                        [at[0] + x * cs - y * sn, at[1] - (x * sn + y * cs)]
                    };
                    if erase {
                        // Coarse steps in font units so meshes are shared.
                        let width = ((2.0 * halo * upm / g.size).min(2.0 * upm) / 8.0).round().max(1.0) * 8.0;
                        let ring = halos.entry((*font, g.id, width as u32)).or_insert_with(|| {
                            let mut ring = Mesh::with_capacity(128, 384);
                            let opts = StrokeOptions::tolerance(TOLERANCE * upm / 2.0).with_line_width(width).with_line_join(LineJoin::Round);
                            let _ = b.stroke.tessellate_path(
                                path,
                                &opts,
                                &mut Sink { mesh: &mut ring, overflow: &mut b.overflow, total: &mut b.total, deadline: b.deadline },
                            );
                            ring
                        });
                        b.emit(ring, ink, 2, place);
                        type_runs.push((g.id, b.verts.len() as u32));
                        b.emit(mesh, ink, 2, place);
                    } else {
                        b.emit(mesh, ink, knockout, place);
                    }
                }
                b.label = Some(false);
                for (id, base) in type_runs.drain(..) {
                    let (_, mesh) = letters[&(*font, id)].as_ref().expect("placed glyph");
                    b.indices(&mesh.indices, base, false, knockout);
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
    if b.overflow {
        bail!("tile needs more geometry than the renderer allows");
    }
    b.flush();
    // Release tessellation scratch and cached outlines before constructing
    // the final vertex and instance arrays.
    drop((polygon, symbols, letters, halos, type_runs, b.fill, b.stroke, b.over_tris, b.over_patterns));
    let mut out = b.out;
    let grid = Grid::quantise(&mut out, &b.verts, b.lines.bounds);
    drop(b.verts);
    out.lines = b.lines.finish(grid, origin, mpm);
    Ok(out)
}

#[cfg(test)]
#[path = "mesh_tests.rs"]
mod tests;
