//! Digests of what the pack decoder produces, for comparing another decoder with it.
//! Usage: scene_digest PACK [LEVEL/X/Y ...]. Prints `style,HASH`, then `level/x/y,HASH` for the
//! tiles named, or for every tile in index order.
//!
//! The hashed stream is described in `blood/topo/pack/digest.blood`. The decoder yields ground
//! positions, so points are turned back into grid steps; one off the grid is an error.
use anyhow::{Context, Result, ensure};
use std::path::Path;
use std::sync::atomic::{AtomicUsize, Ordering};
use topo_core::geom::Pt;
use topo_core::path::{Path as Outline, Seg};
use topo_core::scene::{Paint, Prim, Scene, StrokeStyle};
use topo_core::style::{Blend, Cap, Join, Rgba};
use topo_pack::codec::{STEP, StyleBlock};
use topo_pack::{Entry, Header, PackFile};

const WORKERS: usize = 6;

struct Digest(u64);

impl Digest {
    fn new() -> Self {
        Digest(0xcbf2_9ce4_8422_2325)
    }
    fn bytes(&mut self, bytes: &[u8]) {
        for b in bytes {
            self.0 = (self.0 ^ u64::from(*b)).wrapping_mul(0x100_0000_01b3);
        }
    }
    fn u8(&mut self, v: u8) {
        self.bytes(&[v]);
    }
    fn u32(&mut self, v: u32) {
        self.bytes(&v.to_le_bytes());
    }
    fn i32(&mut self, v: i32) {
        self.bytes(&v.to_le_bytes());
    }
    fn len(&mut self, n: usize) -> Result<()> {
        self.u32(n.try_into()?);
        Ok(())
    }
    fn f32(&mut self, v: f32) {
        self.u32(v.to_bits());
    }
    fn f64(&mut self, v: f64) {
        self.bytes(&v.to_bits().to_le_bytes());
    }
    /// A value the pack stores as `f32` and the decoder widened.
    fn narrow(&mut self, v: f64) -> Result<()> {
        ensure!(f64::from(v as f32) == v, "{v} was not an f32");
        self.f32(v as f32);
        Ok(())
    }
    fn str(&mut self, s: &str) -> Result<()> {
        self.len(s.len())?;
        self.bytes(s.as_bytes());
        Ok(())
    }
    /// A ground position as steps from `origin`.
    fn step(&mut self, origin: Pt, p: Pt) -> Result<()> {
        for (o, v) in [(origin.x, p.x), (origin.y, p.y)] {
            let q = (v - o) / STEP;
            let n = q.round();
            ensure!(o + n * STEP == v && f64::from(n as i32) == n, "{v} is off the grid of {o}");
            self.i32(n as i32);
        }
        Ok(())
    }
    fn lines(&mut self, origin: Pt, lines: &[Vec<Pt>]) -> Result<()> {
        self.len(lines.len())?;
        for line in lines {
            self.len(line.len())?;
            line.iter().try_for_each(|p| self.step(origin, *p))?;
        }
        Ok(())
    }
    fn pen(&mut self, s: &StrokeStyle) -> Result<()> {
        self.bytes(&s.color.0);
        self.narrow(s.width)?;
        self.u8(match s.cap {
            Cap::Butt => 0,
            Cap::Round => 1,
            Cap::Square => 2,
        });
        self.u8(match s.join {
            Join::Miter => 0,
            Join::Round => 1,
            Join::Bevel => 2,
        });
        Ok(())
    }
    /// An outline: its verbs, then every coordinate through `put`.
    fn outline(&mut self, path: &Outline, mut put: impl FnMut(&mut Self, f64) -> Result<()>) -> Result<()> {
        let mut nodes = Vec::new();
        self.len(path.0.len())?;
        for seg in &path.0 {
            self.u8(match seg {
                Seg::Move(_) => 0,
                Seg::Line(_) => 1,
                Seg::Quad(..) => 2,
                Seg::Cubic(..) => 3,
                Seg::Close => 4,
            });
            match seg {
                Seg::Move(a) | Seg::Line(a) => nodes.push(*a),
                Seg::Quad(a, b) => nodes.extend([*a, *b]),
                Seg::Cubic(a, b, c) => nodes.extend([*a, *b, *c]),
                Seg::Close => {}
            }
        }
        self.len(nodes.len())?;
        nodes.iter().try_for_each(|p| put(self, p.x).and_then(|()| put(self, p.y)))
    }
}

fn scene_digest(scene: &Scene, origin: Pt) -> Result<u64> {
    let mut d = Digest::new();
    d.f64(origin.x);
    d.f64(origin.y);
    d.len(scene.rasters.len())?;
    for r in &scene.rasters {
        [r.origin.x, r.origin.y, r.pixel].into_iter().for_each(|v| d.f64(v));
        d.u32(r.width);
        d.u32(r.height);
        d.u8(r.plate);
        ensure!(r.data.len() == r.width as usize * r.height as usize, "raster size");
        d.bytes(&r.data);
    }
    d.len(scene.items.len())?;
    for item in &scene.items {
        d.i32(item.z);
        d.u8(match item.blend {
            Blend::Multiply => 0,
            Blend::Normal => 1,
            Blend::Erase => 2,
        });
        match &item.prim {
            Prim::Fill { polys, paint } => {
                match paint {
                    Paint::Solid(Rgba(c)) => {
                        d.u8(0);
                        d.bytes(c);
                    }
                    Paint::Pattern(p) => {
                        d.u8(1);
                        d.u32(*p);
                    }
                }
                d.len(polys.len())?;
                polys.iter().try_for_each(|rings| d.lines(origin, rings))?;
            }
            Prim::Stroke { lines, closed, stroke } => {
                d.u8(2);
                d.pen(stroke)?;
                d.u8(u8::from(*closed));
                d.len(stroke.dash.len())?;
                stroke.dash.iter().try_for_each(|v| d.narrow(*v))?;
                d.narrow(stroke.dash_offset)?;
                d.lines(origin, lines)?;
            }
            Prim::Markers { symbol, instances } => {
                d.u8(3);
                d.u32(*symbol);
                d.len(instances.len())?;
                for i in instances {
                    d.step(origin, i.at)?;
                    d.f32(i.angle);
                    d.f32(i.scale);
                }
            }
            Prim::Raster(i) => {
                d.u8(4);
                d.u32(*i);
            }
            Prim::Glyphs { font, color, halo, glyphs } => {
                d.u8(5);
                d.u32(*font);
                d.bytes(&color.0);
                d.f32(*halo);
                d.len(glyphs.len())?;
                for g in glyphs {
                    d.u32(u32::from(g.id));
                    d.step(origin, g.at)?;
                    [g.angle, g.size, g.stretch].into_iter().for_each(|v| d.f32(v));
                }
            }
        }
    }
    Ok(d.0)
}

fn style_digest(style: &StyleBlock) -> Result<u64> {
    let mut d = Digest::new();
    d.f64(style.metres_per_mm);
    d.len(style.fonts.len())?;
    for (name, set) in style.fonts.iter().zip(style.glyph_sets.iter()) {
        d.str(name)?;
        d.f32(set.units_per_em);
        d.len(set.glyphs.len())?;
        for (id, path) in &set.glyphs {
            d.u32(u32::from(*id));
            // Stored in quarter font units.
            d.outline(path, |d, v| {
                let q = v * 4.0;
                ensure!(f64::from(q as i32) == q, "glyph node {v} is off its grid");
                d.i32(q as i32);
                Ok(())
            })?;
        }
    }
    d.len(style.symbols.len())?;
    for symbol in &style.symbols {
        d.len(symbol.parts.len())?;
        for part in &symbol.parts {
            d.u8(u8::from(part.fill.is_some()) | u8::from(part.stroke.is_some()) << 1 | u8::from(part.even_odd) << 2);
            if let Some(Rgba(c)) = &part.fill {
                d.bytes(c);
            }
            if let Some(s) = &part.stroke {
                ensure!(s.dash.is_empty(), "a symbol has a dashed stroke");
                d.pen(s)?;
            }
            d.outline(&part.path, Digest::narrow)?;
        }
    }
    d.len(style.patterns.len())?;
    for p in &style.patterns {
        p.tile.iter().try_for_each(|v| d.narrow(*v))?;
        d.len(p.items.len())?;
        for (symbol, place) in &p.items {
            d.u32(*symbol);
            place.0.iter().try_for_each(|v| d.narrow(*v))?;
        }
    }
    d.len(style.inks.plates.len())?;
    for (name, ramp) in style.inks.plates.iter().zip(&style.inks.ramps) {
        d.str(name)?;
        ensure!(ramp.len() == 256, "ramp size");
        ramp.iter().for_each(|c| d.bytes(c));
    }
    d.len(style.inks.assignments().count())?;
    style.inks.assignments().for_each(|(c, (plate, coverage))| d.bytes(&[c[0], c[1], c[2], plate, coverage]));
    Ok(d.0)
}

fn find(header: &Header, key: &str) -> Result<Entry> {
    let parts: Vec<_> = key.split('/').collect();
    ensure!(parts.len() == 3, "expected level/x/y, not {key}");
    header.entry(parts[0].parse()?, parts[1].parse()?, parts[2].parse()?).copied().with_context(|| format!("no tile {key}"))
}

fn main() -> Result<()> {
    let mut args = std::env::args().skip(1);
    let (header, file) = PackFile::open(Path::new(&args.next().context("usage: scene_digest PACK [LEVEL/X/Y ...]")?))?;
    let keys: Vec<String> = args.collect();
    let entries: Vec<Entry> = if keys.is_empty() { header.tiles.clone() } else { keys.iter().map(|k| find(&header, k)).collect::<Result<_>>()? };
    println!("style,{:016x}", style_digest(&header.style)?);
    let next = AtomicUsize::new(0);
    let work = || {
        let mut done = Vec::new();
        while let Some((i, e)) = Some(next.fetch_add(1, Ordering::Relaxed)).and_then(|i| Some((i, entries.get(i)?))) {
            let bbox = header.grid.at(e.level).bbox(e.tx, e.ty);
            // The writer puts each block's origin at its tile's corner. Another decoder reads it from the block,
            // so its digest differs if that is ever untrue.
            let digest = file.block(e).and_then(|b| header.tile(&b)).and_then(|scene| scene_digest(&scene, Pt::new(bbox.min_x, bbox.min_y)));
            done.push((i, digest.with_context(|| format!("tile {}/{}/{}", e.level, e.tx, e.ty))?));
        }
        Ok(done)
    };
    let mut digests = vec![0; entries.len()];
    let parts: Vec<Result<Vec<(usize, u64)>>> =
        std::thread::scope(|s| (0..WORKERS).map(|_| s.spawn(work)).collect::<Vec<_>>().into_iter().map(|t| t.join().expect("worker panicked")).collect());
    for part in parts {
        part?.into_iter().for_each(|(i, d)| digests[i] = d);
    }
    for (e, d) in entries.iter().zip(digests) {
        println!("{}/{}/{},{d:016x}", e.level, e.tx, e.ty);
    }
    Ok(())
}
