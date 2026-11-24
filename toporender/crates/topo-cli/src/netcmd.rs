//! `topo network`, `net-info` and `route`: build the walking network, describe
//! it, and find a way through it.

use anyhow::{Context, Result, bail};
use std::fs::File;
use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::time::Instant;
use topo_core::geom::Pt;
use topo_core::proj::{from_nztm, to_nztm};
use topo_net::{Graph, Outcome, PREFIX, Profile, Route, Search, header_len, read_header};
use topo_netbuild::{Options, doc, linz};

pub(crate) struct Build {
    pub data: PathBuf,
    pub doc: Option<PathBuf>,
    pub tile: f64,
    pub quantum: f64,
    pub simplify: f64,
    pub out: PathBuf,
}

pub(crate) fn build(b: &Build) -> Result<()> {
    let start = Instant::now();
    let grid = topo_net::Grid { quantum: b.quantum, tile: (b.tile / b.quantum).round() as i32 };
    let opts = Options { grid, simplify: b.simplify, ..Options::default() };
    let input = linz::read(&b.data)?;
    eprintln!("LINZ: {} lines, {} bridges and tunnels ({:.1} s)", input.lines.len(), input.barriers.len(), start.elapsed().as_secs_f64());
    let tracks = match &b.doc {
        Some(path) => doc::read(path)?,
        None => Vec::new(),
    };
    let net = topo_netbuild::build(input, &tracks, &opts);
    let s = &net.stats;
    eprintln!("graph: {} junctions, {} edges, {} shape points ({:.1} s)", s.junctions, s.edges, s.points, start.elapsed().as_secs_f64());
    eprintln!(
        "crossings joined {}, kept apart by a bridge or tunnel {}, motorway ramps {}, gaps between line ends linked {}",
        s.crossings, s.separated, s.ramps, s.links
    );
    if !tracks.is_empty() {
        eprintln!("DOC: {} tracks, {:.0} km on LINZ lines ({} edges named), {:.0} km added", tracks.len(), s.doc_matched_km, s.doc_edges, s.doc_added_km);
    }
    for (class, km) in &s.km {
        eprintln!("  {:16} {:>9.0} km", class.name(), km);
    }
    let mut sources = vec!["Roads and tracks: LINZ NZ Topo50, CC BY 4.0".to_string()];
    if !tracks.is_empty() {
        sources.push("Track names, categories and closures: Department of Conservation, CC BY 4.0".to_string());
    }
    // The newest input's time, not now: the same data builds the same file, byte for byte.
    let inputs = [Some(b.data.join("topographic-data/topographic-data.gpkg")), b.doc.clone()];
    let newest = inputs.iter().flatten().filter_map(|p| std::fs::metadata(p).ok()?.modified().ok()).max();
    let built = rfc3339(newest.unwrap_or_else(std::time::SystemTime::now));
    let bytes = topo_netbuild::write(&net, &opts, &built, &sources)?;
    std::fs::write(&b.out, &bytes).with_context(|| format!("writing {}", b.out.display()))?;
    eprintln!("{}: {:.2} MB ({:.1} s)", b.out.display(), bytes.len() as f64 / 1e6, start.elapsed().as_secs_f64());
    Ok(())
}

/// Seconds since the epoch as a UTC timestamp, without a date library.
fn rfc3339(t: std::time::SystemTime) -> String {
    let secs = t.duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_secs()) as i64;
    let (days, rem) = (secs.div_euclid(86_400), secs.rem_euclid(86_400));
    // Civil-from-days (Howard Hinnant).
    let z = days + 719_468;
    let (era, doe) = (z.div_euclid(146_097), z.rem_euclid(146_097));
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let (d, m) = (doy - (153 * mp + 2) / 5 + 1, if mp < 10 { mp + 3 } else { mp - 9 });
    let y = yoe + era * 400 + i64::from(m <= 2);
    format!("{y:04}-{m:02}-{d:02}T{:02}:{:02}:{:02}Z", rem / 3600, rem % 3600 / 60, rem % 60)
}

/// A network file read the way a device reads it: the header, then tiles by byte range.
pub(crate) struct NetFile {
    file: File,
    pub graph: Graph,
    pub bytes_read: u64,
}

impl NetFile {
    pub fn open(path: &Path) -> Result<NetFile> {
        let mut file = File::open(path).with_context(|| format!("opening {}", path.display()))?;
        let mut prefix = [0u8; PREFIX];
        file.read_exact(&mut prefix)?;
        let mut head = vec![0u8; header_len(&prefix)?];
        file.seek(SeekFrom::Start(0))?;
        file.read_exact(&mut head)?;
        Ok(NetFile { file, graph: Graph::new(read_header(&head)?), bytes_read: head.len() as u64 })
    }
    pub fn load(&mut self, tile: u32) -> Result<()> {
        let e = self.graph.header.tiles[tile as usize];
        let mut block = vec![0u8; e.len as usize];
        self.file.seek(SeekFrom::Start(e.offset))?;
        self.file.read_exact(&mut block)?;
        self.bytes_read += e.len;
        self.graph.insert(tile, &block)
    }
    /// Routes between two NZTM points, loading tiles as the search asks.
    pub fn route(&mut self, from: Pt, to: Pt, profile: Profile) -> Result<(Route, usize)> {
        let mut search = Search::new(&self.graph.header.grid.clone(), from, to, profile);
        loop {
            match search.run(&self.graph) {
                Outcome::Done(r) => return Ok((r, search.settled)),
                Outcome::Need(tiles) => tiles.into_iter().try_for_each(|t| self.load(t))?,
            }
        }
    }
}

pub(crate) fn info(path: &Path) -> Result<()> {
    let mut net = NetFile::open(path)?;
    let h = net.graph.header.clone();
    println!("built {}; lattice {} m; tiles {} km", h.built, h.grid.quantum, f64::from(h.grid.tile) * h.grid.quantum / 1000.0);
    h.sources.iter().for_each(|s| println!("  {s}"));
    let start = Instant::now();
    let (mut nodes, mut edges, mut pts, mut names) = (0, 0, 0, 0);
    let mut largest = (0u64, (0, 0));
    for (i, t) in h.tiles.iter().enumerate() {
        net.load(i as u32)?;
        let tile = net.graph.tile(i as u32).expect("just loaded");
        nodes += tile.nodes.len();
        edges += tile.edges.len();
        pts += tile.pts.len();
        names += tile.names.len();
        largest = largest.max((t.len, t.key));
    }
    let bytes: u64 = h.tiles.iter().map(|t| t.len).sum();
    println!("{} tiles, {:.2} MB; header {:.1} kB", h.tiles.len(), bytes as f64 / 1e6, h.tiles[0].offset as f64 / 1e3);
    println!("{nodes} junctions, {edges} edge records, {pts} points, {names} names");
    println!("largest tile {:?}: {:.0} kB; every tile decoded in {:.2} s", largest.1, largest.0 as f64 / 1e3, start.elapsed().as_secs_f64());
    Ok(())
}

/// "lat,lon" in degrees, or "east,north" in NZTM metres.
fn point(s: &str) -> Result<Pt> {
    let v: Vec<f64> = s.split(',').map(|v| v.trim().parse()).collect::<std::result::Result<_, _>>().with_context(|| format!("`{s}` is not two numbers"))?;
    match v[..] {
        [lat, lon] if lat.abs() <= 90.0 => Ok(to_nztm(lon, lat)),
        [x, y] => Ok(Pt::new(x, y)),
        _ => bail!("`{s}` is not two numbers"),
    }
}

pub(crate) fn route(path: &Path, from: &str, to: &str, closed: bool, geojson: Option<&Path>) -> Result<()> {
    let mut net = NetFile::open(path)?;
    let (a, b) = (point(from)?, point(to)?);
    let start = Instant::now();
    let (route, settled) = net.route(a, b, Profile { closed: if closed { 1.0 } else { Profile::foot().closed }, ..Profile::foot() })?;
    let took = start.elapsed();
    println!(
        "{:.2} km{}, {:.2} km in a straight line",
        route.metres / 1000.0,
        if route.followed { "" } else { " (straight: the network does not help)" },
        a.dist(b) / 1000.0
    );
    for r in &route.runs {
        let closed = if r.flags & topo_net::flag::CLOSED != 0 { " (closed)" } else { "" };
        println!("  {:>7.0} m  {}{}{closed}", r.metres, r.class.name(), r.name.as_deref().map(|n| format!(", {n}")).unwrap_or_default());
    }
    println!("{} tiles and {:.0} kB read, {settled} junctions settled, {:.1} ms", net.graph.loaded(), net.bytes_read as f64 / 1e3, took.as_secs_f64() * 1e3);
    if let Some(out) = geojson {
        let features: Vec<serde_json::Value> = route
            .runs
            .iter()
            .map(|r| {
                let coords: Vec<[f64; 2]> = r.points.iter().map(|&p| from_nztm(p)).map(|(lon, lat)| [(lon * 1e6).round() / 1e6, (lat * 1e6).round() / 1e6]).collect();
                serde_json::json!({"type": "Feature", "properties": {"class": r.class.name(), "name": r.name, "metres": r.metres.round()}, "geometry": {"type": "LineString", "coordinates": coords}})
            })
            .collect();
        std::fs::write(out, serde_json::to_vec(&serde_json::json!({"type": "FeatureCollection", "features": features}))?)?;
    }
    Ok(())
}
