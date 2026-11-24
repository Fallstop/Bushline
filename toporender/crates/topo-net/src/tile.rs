//! One decoded tile: junctions, the edges that touch them, and their shapes.

use crate::Q;
use crate::class::{Attr, Class};
use crate::file::{Header, MAX_BLOCK, unmorton};
use crate::graph::NodeId;
use crate::wire::Reader;
use anyhow::{Context, Result, bail};
use std::io::Read;

/// Set on `Edge::b` when the far end is a junction of another tile; the rest
/// indexes `Tile::foreign`.
pub const FOREIGN: u32 = 1 << 31;

#[derive(Clone, Copy, Debug)]
pub struct Edge {
    /// The near end, a junction of this tile.
    pub a: u32,
    /// The far end: a junction of this tile, or `FOREIGN | index`.
    pub b: u32,
    pub attr: u32,
    /// Where the edge's shape starts in `Tile::pts`; it runs to the next edge's.
    pub geom: u32,
    /// Metres along the shape.
    pub len: f32,
    /// The shape's bounds on the lattice.
    pub min: Q,
    pub max: Q,
}

pub struct Tile {
    pub nodes: Vec<Q>,
    pub edges: Vec<Edge>,
    /// Every edge's shape end to end, both junctions included.
    pub pts: Vec<Q>,
    pub foreign: Vec<(NodeId, Q)>,
    pub attrs: Vec<Attr>,
    pub names: Vec<String>,
    adj_start: Vec<u32>,
    /// Edge index times two, plus one when the junction is the edge's far end.
    adj: Vec<u32>,
}

impl Tile {
    pub fn line(&self, e: u32) -> &[Q] {
        let end = self.edges.get(e as usize + 1).map_or(self.pts.len(), |n| n.geom as usize);
        &self.pts[self.edges[e as usize].geom as usize..end]
    }
    /// The junction at the edge's far end, wherever it lives.
    pub fn far(&self, tile: u32, e: &Edge) -> NodeId {
        if e.b & FOREIGN != 0 { self.foreign[(e.b & !FOREIGN) as usize].0 } else { NodeId { tile, node: e.b } }
    }
    /// Edges at a junction, each with whether the junction is its far end.
    pub fn edges_at(&self, node: u32) -> impl Iterator<Item = (u32, bool)> + '_ {
        let (a, b) = (self.adj_start[node as usize] as usize, self.adj_start[node as usize + 1] as usize);
        self.adj[a..b].iter().map(|&v| (v >> 1, v & 1 == 1))
    }
    pub fn name(&self, attr: &Attr) -> Option<&str> {
        self.names.get(attr.name as usize).map(String::as_str)
    }

    pub fn decode(header: &Header, index: u32, block: &[u8]) -> Result<Tile> {
        let mut raw = Vec::new();
        ruzstd::decoding::StreamingDecoder::new(block)
            .map_err(|e| anyhow::anyhow!("network tile: {e}"))?
            .take(MAX_BLOCK + 1)
            .read_to_end(&mut raw)
            .context("decompressing a network tile")?;
        if raw.len() as u64 > MAX_BLOCK {
            bail!("network tile is too large");
        }
        let key = header.tiles[index as usize].key;
        let origin = header.grid.origin(key);
        let mut r = Reader::new(&raw);

        let mut nodes = Vec::with_capacity(r.count()?);
        let mut code = 0u64;
        for _ in 0..nodes.capacity() {
            code += r.uint()?;
            let (x, y) = unmorton(code);
            nodes.push((origin.0 + x, origin.1 + y));
        }

        let mut foreign = Vec::with_capacity(r.count()?);
        for _ in 0..foreign.capacity() {
            let far = (key.0 + i32::try_from(r.int()?)?, key.1 + i32::try_from(r.int()?)?);
            let Some(tile) = header.tile_at(far) else { bail!("network tile points at a tile that is not in the file") };
            let node = r.u32()?;
            let at = (origin.0 + i32::try_from(r.int()?)?, origin.1 + i32::try_from(r.int()?)?);
            foreign.push((NodeId { tile, node }, at));
        }

        let mut attrs = Vec::with_capacity(r.count()?);
        for _ in 0..attrs.capacity() {
            let class = Class::from_u8(r.uint()? as u8).context("unknown edge class")?;
            let flags = r.uint()? as u8;
            let name = r.uint()?;
            attrs.push(Attr { class, flags, name: if name == 0 { u32::MAX } else { name as u32 - 1 } });
        }
        let mut names = Vec::with_capacity(r.count()?);
        for _ in 0..names.capacity() {
            names.push(r.str()?);
        }

        // Columns: ends and attributes, then how many points lie between each
        // edge's junctions, then those points as steps from the one before.
        let count = r.count()?;
        let mut heads = Vec::with_capacity(count);
        let mut a = 0u32;
        for _ in 0..count {
            a += r.u32()?;
            let b = r.uint()?;
            let b = if b & 1 == 1 { FOREIGN | (b >> 1) as u32 } else { (i64::from(a) + ((b >> 2) as i64 ^ -((b >> 1 & 1) as i64))) as u32 };
            let attr = r.u32()?;
            let at = |i: u32, n: usize| if (i as usize) < n { Ok(()) } else { Err(anyhow::anyhow!("network tile index out of range")) };
            at(a, nodes.len())?;
            at(attr, attrs.len())?;
            if b & FOREIGN != 0 {
                at(b & !FOREIGN, foreign.len())?
            } else {
                at(b, nodes.len())?
            }
            heads.push((a, b, attr));
        }
        let mut mids = Vec::with_capacity(count);
        for _ in 0..count {
            mids.push(r.count()?);
        }
        let mut edges = Vec::with_capacity(count);
        let mut pts: Vec<Q> = Vec::with_capacity(mids.iter().sum::<usize>() + 2 * count);
        let quantum = header.grid.quantum;
        for (&(a, b, attr), &mid) in heads.iter().zip(&mids) {
            let geom = pts.len() as u32;
            let mut p = nodes[a as usize];
            pts.push(p);
            for _ in 0..mid {
                p = (p.0 + i32::try_from(r.int()?)?, p.1 + i32::try_from(r.int()?)?);
                pts.push(p);
            }
            pts.push(if b & FOREIGN != 0 { foreign[(b & !FOREIGN) as usize].1 } else { nodes[b as usize] });
            let line = &pts[geom as usize..];
            let len: f64 = line.windows(2).map(|w| f64::from(w[1].0 - w[0].0).hypot(f64::from(w[1].1 - w[0].1))).sum();
            let min = line.iter().fold((i32::MAX, i32::MAX), |m, p| (m.0.min(p.0), m.1.min(p.1)));
            let max = line.iter().fold((i32::MIN, i32::MIN), |m, p| (m.0.max(p.0), m.1.max(p.1)));
            edges.push(Edge { a, b, attr, geom, len: (len * quantum) as f32, min, max });
        }
        if !r.done() {
            bail!("network tile has trailing data");
        }

        let mut adj_start = vec![0u32; nodes.len() + 1];
        for e in &edges {
            adj_start[e.a as usize + 1] += 1;
            if e.b & FOREIGN == 0 && e.b != e.a {
                adj_start[e.b as usize + 1] += 1;
            }
        }
        for i in 0..nodes.len() {
            adj_start[i + 1] += adj_start[i];
        }
        let mut fill = adj_start.clone();
        let mut adj = vec![0u32; adj_start[nodes.len()] as usize];
        for (i, e) in edges.iter().enumerate() {
            adj[fill[e.a as usize] as usize] = (i as u32) << 1;
            fill[e.a as usize] += 1;
            if e.b & FOREIGN == 0 && e.b != e.a {
                adj[fill[e.b as usize] as usize] = (i as u32) << 1 | 1;
                fill[e.b as usize] += 1;
            }
        }
        Ok(Tile { nodes, edges, pts, foreign, attrs, names, adj_start, adj })
    }
}
