//! Writes a request list for `load` by sampling map viewports from a store.
use anyhow::{Context, Result, ensure};
use bushline_tiles::{
    coords::zxy,
    store::{Layer, Store},
};
use clap::Parser;
use std::{collections::BTreeSet, io::Write, path::PathBuf};

/// Tile requests per (layer, zoom) seen by the development server from 2026-11-03 to 2026-11-24:
/// 59,809 tiles out of 79,623 requests, from the Android app and the website.
const MIX: &[(&str, &[(u8, u32)])] = &[
    (
        "elevation",
        &[
            (5, 384),
            (6, 1558),
            (7, 254),
            (8, 412),
            (9, 1260),
            (10, 1073),
            (11, 2440),
            (12, 4052),
            (13, 8376),
        ],
    ),
    (
        "osm",
        &[
            (4, 249),
            (5, 486),
            (6, 414),
            (7, 258),
            (8, 501),
            (9, 1198),
            (10, 977),
            (11, 2879),
            (12, 3378),
            (13, 6882),
            (14, 1802),
        ],
    ),
    (
        "topo50",
        &[
            (8, 351),
            (9, 532),
            (10, 1855),
            (11, 2237),
            (12, 3738),
            (13, 5737),
        ],
    ),
    (
        "aerial",
        &[
            (12, 737),
            (13, 658),
            (14, 985),
            (15, 576),
            (16, 434),
            (17, 446),
            (18, 480),
        ],
    ),
    (
        "satellite",
        &[
            (6, 97),
            (7, 166),
            (8, 295),
            (9, 284),
            (10, 329),
            (11, 369),
            (12, 426),
        ],
    ),
];
/// The same log's metadata requests per viewport of twelve tiles: the release pointer, then
/// the chance of each layer JSON, cell index and dataset descriptor following it.
const STARTUP: (f64, f64, f64, f64) = (0.48, 0.72, 0.43, 0.62);

#[derive(Parser)]
struct Args {
    /// Store directory; only read.
    store: PathBuf,
    #[arg(long, default_value_t = 2000)]
    viewports: usize,
    #[arg(long, default_value_t = 1)]
    seed: u64,
    /// Request list: one root-relative path per line.
    #[arg(long)]
    out: PathBuf,
    /// Also list the archive files behind the sampled tiles, for cache eviction before a cold run.
    #[arg(long)]
    objects: Option<PathBuf>,
}
struct Rng(u64);
impl Rng {
    fn next(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9e37_79b9_7f4a_7c15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
        z ^ (z >> 31)
    }
    fn below(&mut self, n: u64) -> u64 {
        self.next() % n
    }
    fn chance(&mut self, p: f64) -> bool {
        (self.next() >> 11) as f64 / (1u64 << 53) as f64 <= p
    }
}
fn object(l: &Layer, z: u8, x: u32, y: u32) -> Option<&serde_json::Value> {
    let cz = l.value["bushline"]["cellZoom"].as_u64()? as u8;
    if z < cz {
        l.value["bushline"].get("overview")
    } else {
        l.cells.get(&(x >> (z - cz), y >> (z - cz)))
    }
}
fn main() -> Result<()> {
    let args = Args::parse();
    let store = Store::new(args.store.clone());
    let snap = store.snapshot()?;
    let pointer: serde_json::Value = serde_json::from_slice(&snap.pointer)?;
    let release = pointer["release"].as_str().context("release")?.to_owned();
    let picks: Vec<(&str, u8, u32)> = MIX
        .iter()
        .filter(|(l, _)| {
            snap.layers
                .contains_key(&(release.clone(), (*l).to_owned()))
        })
        .flat_map(|(l, zooms)| zooms.iter().map(move |(z, n)| (*l, *z, *n)))
        .collect();
    ensure!(!picks.is_empty(), "store has none of the sampled layers");
    let total: u64 = picks.iter().map(|p| u64::from(p.2)).sum();
    let mut rng = Rng(args.seed);
    let mut out = std::io::BufWriter::new(std::fs::File::create(&args.out)?);
    let mut objects = BTreeSet::new();
    let mut done = 0;
    let mut attempts = 0;
    while done < args.viewports {
        attempts += 1;
        ensure!(
            attempts < args.viewports * 200 + 1000,
            "store too sparse to sample"
        );
        let mut at = rng.below(total);
        let (layer, z, _) = *picks
            .iter()
            .find(|p| {
                let hit = at < u64::from(p.2);
                at = at.saturating_sub(u64::from(p.2));
                hit
            })
            .unwrap();
        let l = &snap.layers[&(release.clone(), layer.to_owned())];
        let cz = l.value["bushline"]["cellZoom"].as_u64().unwrap() as u8;
        let source = if z < cz {
            l.value["bushline"].get("overview")
        } else {
            l.cells
                .values()
                .nth(rng.below(l.cells.len().max(1) as u64) as usize)
        };
        let Some(o) = source else { continue };
        let archive = store.archive(
            o["sha256"].as_str().unwrap(),
            o["bytes"].as_u64().unwrap(),
            true,
        )?;
        let entries = archive.entries()?;
        let base = |z: u8| ((1u64 << (2 * z)) - 1) / 3;
        let from = entries.partition_point(|e| e.id + e.run <= base(z));
        let to = entries.partition_point(|e| e.id < base(z + 1));
        if from == to {
            continue;
        }
        // A run may start below this zoom or end above it; the pick stays inside the zoom.
        let e = &entries[from + rng.below((to - from) as u64) as usize];
        let first = e.id.max(base(z));
        let end = (e.id + e.run).min(base(z + 1));
        let (_, x, y) = zxy(first + rng.below(end - first));
        if rng.chance(STARTUP.0) {
            writeln!(out, "/v1/release")?;
            for (r, id) in snap.layers.keys().filter(|k| k.0 == release) {
                if rng.chance(STARTUP.1) {
                    writeln!(out, "/v1/r/{r}/layers/{id}.json")?;
                }
                if rng.chance(STARTUP.2) {
                    writeln!(out, "/v1/r/{r}/layers/{id}/cells.json")?;
                }
            }
            for (r, id) in snap.datasets.keys().filter(|k| k.0 == release) {
                if rng.chance(STARTUP.3) {
                    writeln!(out, "/v1/r/{r}/datasets/{id}.json")?;
                }
            }
        }
        let n = 1u64 << z;
        for ty in (u64::from(y)..n).take(3) {
            for tx in (u64::from(x)..n).take(4) {
                writeln!(out, "/v1/r/{release}/t/{layer}/{z}/{tx}/{ty}")?;
                if let Some(o) = object(l, z, tx as u32, ty as u32) {
                    objects.insert(store.object_path(o["sha256"].as_str().unwrap()));
                }
            }
        }
        done += 1;
    }
    out.flush()?;
    if let Some(path) = args.objects {
        let mut f = std::io::BufWriter::new(std::fs::File::create(path)?);
        for o in &objects {
            writeln!(f, "{}", o.display())?;
        }
        f.flush()?;
    }
    eprintln!(
        "{} viewports over {} archives, release {release}",
        done,
        objects.len()
    );
    Ok(())
}
