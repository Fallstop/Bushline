//! Builds the walking network (`topo-net`) from LINZ Topo50 roads and tracks
//! and DOC's track records.
//!
//! LINZ's lines are the base: they are what the Topo map draws, and their ends
//! meet exactly. DOC adds names, categories and closures to the lines it runs
//! along, and its own shape only where LINZ has no line.

pub mod doc;
mod edges;
mod links;
pub mod linz;
mod motorway;
mod node;
mod segs;

use anyhow::Result;
use std::collections::BTreeMap;
use topo_core::geom::Pt;
use topo_net::encode::{EdgeIn, pack, write_file};
use topo_net::{Class, Grid};

#[derive(Clone, Debug)]
pub struct Line {
    /// NZTM metres.
    pub pts: Vec<Pt>,
    pub class: Class,
    pub flags: u8,
    /// Index into `Input::names`, or `u32::MAX`.
    pub name: u32,
    /// How close one of this line's ends must be to another line to join it.
    pub tol: f64,
}

impl Default for Line {
    fn default() -> Line {
        Line { pts: Vec::new(), class: Class::FootTrack, flags: 0, name: u32::MAX, tol: 0.0 }
    }
}

#[derive(Default)]
pub struct Input {
    pub lines: Vec<Line>,
    pub names: Vec<String>,
    /// Bridges and tunnels: lines crossing at one of these do not meet.
    pub barriers: Vec<Vec<Pt>>,
}

impl Input {
    pub fn name(&mut self, name: &str) -> u32 {
        match self.names.iter().rposition(|n| n == name) {
            Some(i) => i as u32,
            None => {
                self.names.push(name.to_string());
                self.names.len() as u32 - 1
            }
        }
    }
}

#[derive(Clone, Debug)]
pub struct Options {
    pub grid: Grid,
    /// Points of an edge's shape this close to the simplified line are dropped, metres.
    pub simplify: f64,
    /// Junctions on one line this close together are one junction, metres.
    pub tol: f64,
    /// A crossing within this of a bridge or tunnel is not a junction, metres.
    pub clearance: f64,
    /// zstd level for tile blocks.
    pub level: i32,
}

impl Default for Options {
    fn default() -> Options {
        Options { grid: Grid { quantum: 0.5, tile: 32_000 }, simplify: 1.0, tol: 0.5, clearance: 15.0, level: 19 }
    }
}

#[derive(Debug, Default)]
pub struct Stats {
    pub lines: usize,
    pub junctions: usize,
    pub edges: usize,
    pub points: usize,
    pub crossings: usize,
    pub separated: usize,
    pub doc_matched_km: f64,
    pub doc_added_km: f64,
    pub doc_edges: usize,
    pub ramps: usize,
    /// Straight links made between line ends that stop short of each other.
    pub links: usize,
    pub km: BTreeMap<Class, f64>,
}

pub struct Network {
    pub nodes: Vec<topo_net::Q>,
    pub edges: Vec<EdgeIn>,
    pub names: Vec<String>,
    pub stats: Stats,
}

/// Lines in, junction graph out. `tracks` are DOC's records, laid over the lines.
pub fn build(mut input: Input, tracks: &[doc::Track], opts: &Options) -> Network {
    let mut stats = Stats { lines: input.lines.len(), ..Stats::default() };
    let base = input.lines.len();
    let matches = if tracks.is_empty() {
        Vec::new()
    } else {
        let index = segs::SegIndex::new(&input.lines);
        doc::conflate(&mut input, &index, tracks, &mut stats)
    };
    let index = segs::SegIndex::new(&input.lines);
    let sites = node::sites(&input.lines, &index, &input.barriers, opts);
    (stats.crossings, stats.separated) = (sites.crossings, sites.separated);
    drop(index);
    let (at, mut raw) = edges::split(&input.lines, sites, opts);
    stats.doc_edges = doc::attribute(&mut raw, &matches, tracks, base, &mut input);
    stats.links = links::dead_ends(&at, &mut raw);
    stats.ramps = motorway::mark(at.len(), &mut raw);
    let raw = edges::contract(at.len(), raw);
    let (nodes, edges) = edges::finish(&at, raw, opts, &mut stats);
    Network { nodes, edges, names: input.names, stats }
}

/// The network as a file.
pub fn write(net: &Network, opts: &Options, built: &str, sources: &[String]) -> Result<Vec<u8>> {
    write_file(&opts.grid, built, sources, pack(&opts.grid, &net.nodes, &net.edges, &net.names, opts.level)?)
}
