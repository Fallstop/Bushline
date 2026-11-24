//! What a host that is not Rust drives: one network, one search at a time,
//! everything in and out as longitude and latitude and plain bytes.

use crate::class::Profile;
use crate::file::read_header;
use crate::graph::Graph;
use crate::route::Route;
use crate::search::{Outcome, Search};
use anyhow::Result;
use topo_core::proj::{from_nztm, to_nztm};

/// Decoded tiles kept between searches before they are all dropped.
const MOST_TILES: usize = 96;

pub struct Session {
    graph: Graph,
    search: Option<Search>,
}

impl Session {
    /// `head` is the start of a network file, at least its header.
    pub fn open(head: &[u8]) -> Result<Session> {
        Ok(Session { graph: Graph::new(read_header(head)?), search: None })
    }
    /// Starts a search between two points in degrees, replacing any in progress.
    pub fn begin(&mut self, from: (f64, f64), to: (f64, f64)) {
        if self.graph.loaded() > MOST_TILES {
            self.graph.clear();
        }
        self.search = Some(Search::new(&self.graph.header.grid, to_nztm(from.0, from.1), to_nztm(to.0, to.1), Profile::foot()));
    }
    pub fn insert(&mut self, tile: u32, block: &[u8]) -> Result<()> {
        self.graph.insert(tile, block)
    }
    /// The nearest place on the network within `within` metres of a point in
    /// degrees. The bytes are the tiles needed first (as from `step`), or `2`,
    /// whether a place was found (u8) and its latitude and longitude (f64).
    pub fn snap(&mut self, at: (f64, f64), within: f64) -> Vec<u8> {
        let grid = self.graph.header.grid;
        let p = to_nztm(at.0, at.1);
        match crate::snap::nearest(&self.graph, &Profile::foot(), (p.x / grid.quantum, p.y / grid.quantum), within) {
            Err(tiles) => encode_need(&self.graph, &tiles),
            Ok(found) => {
                let mut out = vec![2u8, u8::from(found.is_some())];
                let (lon, lat) = found.map_or(at, |s| from_nztm(topo_core::geom::Pt::new(s.at.0 * grid.quantum, s.at.1 * grid.quantum)));
                out.extend(lat.to_le_bytes());
                out.extend(lon.to_le_bytes());
                out
            }
        }
    }
    /// Runs the search as far as it can go. The bytes are either the tiles it
    /// needs next (`insert` them and call again) or the finished route; see
    /// `encode_need` and `encode_route`. `None` without a search.
    pub fn step(&mut self) -> Option<Vec<u8>> {
        let search = self.search.as_mut()?;
        Some(match search.run(&self.graph) {
            Outcome::Need(tiles) => encode_need(&self.graph, &tiles),
            Outcome::Done(route) => {
                self.search = None;
                encode_route(&route)
            }
        })
    }
}

/// `0`, a count, then for each tile its index (u32) and the byte range of its
/// block in the file (u64 offset, u32 length). Little-endian, like the route.
fn encode_need(g: &Graph, tiles: &[u32]) -> Vec<u8> {
    let mut out = vec![0u8];
    out.extend((tiles.len() as u32).to_le_bytes());
    for &t in tiles {
        let e = g.header.tiles[t as usize];
        out.extend(t.to_le_bytes());
        out.extend(e.offset.to_le_bytes());
        out.extend((e.len as u32).to_le_bytes());
    }
    out
}

/// `1`, whether the network was followed (u8), total metres (f64), a count of
/// runs, then for each run: class (u8), flags (u8), metres (f64), the name's
/// length (u16) and UTF-8, a count of points and each point as latitude and
/// longitude (f64 degrees).
pub fn encode_route(r: &Route) -> Vec<u8> {
    let mut out = vec![1u8, u8::from(r.followed)];
    out.extend(r.metres.to_le_bytes());
    out.extend((r.runs.len() as u32).to_le_bytes());
    for run in &r.runs {
        out.extend([run.class as u8, run.flags]);
        out.extend(run.metres.to_le_bytes());
        let name = run.name.as_deref().unwrap_or("").as_bytes();
        let name = &name[..name.len().min(usize::from(u16::MAX))];
        out.extend((name.len() as u16).to_le_bytes());
        out.extend(name);
        out.extend((run.points.len() as u32).to_le_bytes());
        for &p in &run.points {
            let (lon, lat) = from_nztm(p);
            out.extend(lat.to_le_bytes());
            out.extend(lon.to_le_bytes());
        }
    }
    out
}
