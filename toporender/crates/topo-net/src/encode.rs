//! Writing a network file. The builder decides what is in each tile; this
//! turns it into bytes.

use crate::Q;
use crate::class::Attr;
use crate::file::{Grid, MAGIC, PREFIX, VERSION};
use crate::wire::Writer;
use anyhow::{Result, bail};

/// An encoded tile: its key and its block.
pub type Block = ((i32, i32), Vec<u8>);

/// Where an edge's far end is.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Far {
    Local(u32),
    /// Index into `TileData::foreign`.
    Foreign(u32),
}

pub struct EdgeData {
    pub a: u32,
    pub b: Far,
    pub attr: u32,
    /// Points between the two junctions, from `a` to `b`.
    pub mid: Vec<Q>,
}

pub struct ForeignData {
    pub key: (i32, i32),
    pub node: u32,
    pub at: Q,
}

pub struct TileData {
    pub key: (i32, i32),
    /// In Z-order through the tile (`Grid::morton`), which is the order their
    /// indices are known by everywhere else.
    pub nodes: Vec<Q>,
    /// Sorted by `a`.
    pub edges: Vec<EdgeData>,
    pub foreign: Vec<ForeignData>,
    pub attrs: Vec<Attr>,
    pub names: Vec<String>,
}

pub fn encode_tile(grid: &Grid, t: &TileData, level: i32) -> Result<Vec<u8>> {
    let origin = grid.origin(t.key);
    let mut w = Writer::default();
    w.uint(t.nodes.len() as u64);
    let mut last = 0u64;
    for (i, &q) in t.nodes.iter().enumerate() {
        let code = grid.morton(q);
        if grid.key(q) != t.key || (i > 0 && code < last) {
            bail!("tile {:?}: junctions must lie in the tile, in Z-order", t.key);
        }
        w.uint(code - last);
        last = code;
    }
    w.uint(t.foreign.len() as u64);
    for f in &t.foreign {
        w.int(i64::from(f.key.0 - t.key.0));
        w.int(i64::from(f.key.1 - t.key.1));
        w.uint(u64::from(f.node));
        w.int(i64::from(f.at.0 - origin.0));
        w.int(i64::from(f.at.1 - origin.1));
    }
    w.uint(t.attrs.len() as u64);
    for a in &t.attrs {
        w.uint(a.class as u64);
        w.uint(u64::from(a.flags));
        w.uint(if a.name == u32::MAX { 0 } else { u64::from(a.name) + 1 });
    }
    w.uint(t.names.len() as u64);
    for n in &t.names {
        w.str(n);
    }
    w.uint(t.edges.len() as u64);
    let mut a = 0u32;
    for e in &t.edges {
        if e.a < a {
            bail!("tile {:?}: edges must be sorted by their near junction", t.key);
        }
        w.uint(u64::from(e.a - a));
        a = e.a;
        match e.b {
            Far::Foreign(i) => w.uint(u64::from(i) << 1 | 1),
            Far::Local(b) => {
                let d = i64::from(b) - i64::from(a);
                w.uint((((d << 1) ^ (d >> 63)) as u64) << 1);
            }
        }
        w.uint(u64::from(e.attr));
    }
    for e in &t.edges {
        w.uint(e.mid.len() as u64);
    }
    for e in &t.edges {
        let mut p = t.nodes[e.a as usize];
        for &q in &e.mid {
            w.int(i64::from(q.0 - p.0));
            w.int(i64::from(q.1 - p.1));
            p = q;
        }
    }
    Ok(zstd::bulk::compress(&w.buf, level)?)
}

/// The whole file from encoded tiles, which are written in key order.
pub fn write_file(grid: &Grid, built: &str, sources: &[String], mut tiles: Vec<Block>) -> Result<Vec<u8>> {
    tiles.sort_by_key(|t| (t.0.1, t.0.0));
    let mut w = Writer::default();
    w.uint(VERSION);
    w.f64(grid.quantum);
    w.uint(grid.tile as u64);
    w.str(built);
    w.uint(sources.len() as u64);
    for s in sources {
        w.str(s);
    }
    w.uint(tiles.len() as u64);
    let mut key = (0, 0);
    for (k, block) in &tiles {
        w.int(i64::from(k.0 - key.0));
        w.int(i64::from(k.1 - key.1));
        w.uint(block.len() as u64);
        key = *k;
    }
    let mut out = Vec::with_capacity(PREFIX + w.buf.len() + tiles.iter().map(|t| t.1.len()).sum::<usize>());
    out.extend_from_slice(MAGIC);
    out.extend_from_slice(&u32::try_from(PREFIX + w.buf.len())?.to_le_bytes());
    out.extend_from_slice(&w.buf);
    for (_, block) in &tiles {
        out.extend_from_slice(block);
    }
    Ok(out)
}

/// An edge between two junctions of the whole network.
pub struct EdgeIn {
    pub a: u32,
    pub b: u32,
    pub class: crate::Class,
    pub flags: u8,
    /// Index into the names given to `pack`, or `u32::MAX`.
    pub name: u32,
    pub mid: Vec<Q>,
}

/// Cuts a network into tiles and encodes each one. Junction numbers are the
/// builder's own; they are renumbered per tile here, and edges are cut where
/// they leave a tile, so each lies in one tile and is written in it.
pub fn pack(grid: &Grid, nodes: &[Q], edges: &[EdgeIn], names: &[String], level: i32) -> Result<Vec<Block>> {
    use std::collections::{BTreeMap, HashMap};
    let mut nodes = nodes.to_vec();
    let edges = &crate::split::by_tile(grid, &mut nodes, edges);
    let nodes = &nodes[..];
    let mut tiles: BTreeMap<(i32, i32), Vec<u32>> = BTreeMap::new();
    for (i, &q) in nodes.iter().enumerate() {
        tiles.entry(grid.key(q)).or_default().push(i as u32);
    }
    let mut local = vec![0u32; nodes.len()];
    for members in tiles.values_mut() {
        members.sort_by_key(|&i| grid.morton(nodes[i as usize]));
        for (n, &i) in members.iter().enumerate() {
            local[i as usize] = n as u32;
        }
    }
    let mut owned: BTreeMap<(i32, i32), Vec<(u32, bool)>> = BTreeMap::new();
    for (i, e) in edges.iter().enumerate() {
        let (ka, kb) = (grid.key(nodes[e.a as usize]), grid.key(nodes[e.b as usize]));
        owned.entry(ka).or_default().push((i as u32, false));
        if kb != ka {
            owned.entry(kb).or_default().push((i as u32, true));
        }
    }
    let mut out = Vec::new();
    for (&key, members) in &tiles {
        let mut t = TileData {
            key,
            nodes: members.iter().map(|&i| nodes[i as usize]).collect(),
            edges: Vec::new(),
            foreign: Vec::new(),
            attrs: Vec::new(),
            names: Vec::new(),
        };
        let (mut foreign, mut attrs, mut named) = (HashMap::new(), HashMap::new(), HashMap::new());
        for &(i, rev) in owned.get(&key).map_or(&[][..], Vec::as_slice) {
            let e = &edges[i as usize];
            let (a, b) = if rev { (e.b, e.a) } else { (e.a, e.b) };
            let kb = grid.key(nodes[b as usize]);
            let far = if kb == key {
                Far::Local(local[b as usize])
            } else {
                Far::Foreign(*foreign.entry(b).or_insert_with(|| {
                    t.foreign.push(ForeignData { key: kb, node: local[b as usize], at: nodes[b as usize] });
                    t.foreign.len() as u32 - 1
                }))
            };
            let name = if e.name == u32::MAX {
                u32::MAX
            } else {
                *named.entry(e.name).or_insert_with(|| {
                    t.names.push(names[e.name as usize].clone());
                    t.names.len() as u32 - 1
                })
            };
            let attr = Attr { class: e.class, flags: e.flags, name };
            let attr = *attrs.entry(attr.clone()).or_insert_with(|| {
                t.attrs.push(attr);
                t.attrs.len() as u32 - 1
            });
            let mut mid = e.mid.clone();
            if rev {
                mid.reverse();
            }
            t.edges.push(EdgeData { a: local[a as usize], b: far, attr, mid });
        }
        t.edges.sort_by_key(|e| e.a);
        out.push((key, encode_tile(grid, &t, level)?));
    }
    Ok(out)
}
