mod common;
use bushline_tiles::{
    archive::Archive,
    assemble::{LayerConfig, assemble},
    coords::zxy,
    store::Store,
};
use common::*;
use serde_json::Value;
use std::{collections::BTreeMap, path::Path};
fn verify(store: &Path, release: &str, configs: &[LayerConfig]) -> BTreeMap<String, u64> {
    let state = Store::new(store.to_owned()).snapshot().unwrap();
    for cfg in configs {
        let input = Archive::open(&cfg.input).unwrap();
        let layer = &state.layers[&(release.to_owned(), cfg.id.clone())];
        let mut count = 0;
        for entry in input.entries().unwrap() {
            for id in entry.id..entry.id + entry.run {
                let (z, x, y) = zxy(id);
                let record = if z < cfg.cell_zoom {
                    &layer.value["bushline"]["overview"]
                } else {
                    &layer.cells[&(x >> (z - cfg.cell_zoom), y >> (z - cfg.cell_zoom))]
                };
                let h = record["sha256"].as_str().unwrap();
                let output =
                    Archive::open(&store.join("objects").join(format!("{h}.pmtiles"))).unwrap();
                assert_eq!(
                    input.tile(id).unwrap(),
                    output.tile(id).unwrap(),
                    "{} {z}/{x}/{y}",
                    cfg.id
                );
                count += 1;
            }
        }
        let mut output_count = 0;
        let records = layer
            .cells
            .values()
            .chain(layer.value["bushline"].get("overview"));
        for record in records {
            let h = record["sha256"].as_str().unwrap();
            let output =
                Archive::open(&store.join("objects").join(format!("{h}.pmtiles"))).unwrap();
            let entries = output.entries().unwrap();
            output_count += entries.iter().map(|e| e.run).sum::<u64>();
            assert_eq!(
                entries.iter().map(|e| zxy(e.id).0).min().unwrap(),
                record["minzoom"].as_u64().unwrap() as u8
            );
            assert_eq!(
                entries
                    .iter()
                    .map(|e| zxy(e.id + e.run - 1).0)
                    .max()
                    .unwrap(),
                record["maxzoom"].as_u64().unwrap() as u8
            );
        }
        assert_eq!(count, output_count);
        let index: Value = serde_json::from_slice(&layer.index.bytes).unwrap();
        let keys: Vec<_> = index["cells"]
            .as_array()
            .unwrap()
            .iter()
            .map(|v| (v["x"].as_u64().unwrap(), v["y"].as_u64().unwrap()))
            .collect();
        assert!(keys.windows(2).all(|w| w[0] < w[1]));
    }
    state.objects.clone()
}
#[test]
fn synthetic_equality_determinism_cell_maxzoom() {
    let a = tempfile::tempdir().unwrap();
    let b = tempfile::tempdir().unwrap();
    let vector = a.path().join("vector.pmtiles");
    let raster = a.path().join("raster.pmtiles");
    source(&vector, true);
    source(&raster, false);
    let configs = [config(&vector, true), config(&raster, false)];
    for (store, release) in [(a.path(), "r1"), (b.path(), "r2")] {
        assemble(store, release, "2026-11-01T00:00:00Z", &configs, &[]).unwrap();
    }
    let hashes = verify(a.path(), "r1", &configs);
    assert_eq!(hashes, verify(b.path(), "r2", &configs));
    for h in hashes.keys() {
        assert_eq!(
            std::fs::read(a.path().join("objects").join(format!("{h}.pmtiles"))).unwrap(),
            std::fs::read(b.path().join("objects").join(format!("{h}.pmtiles"))).unwrap()
        );
    }
    let state = Store::new(a.path().to_owned()).snapshot().unwrap();
    assert_eq!(
        state.layers[&("r1".into(), "osm".into())].cells[&(0, 0)]["maxzoom"],
        12
    );
    assert!(assemble(a.path(), "r1", "same", &configs, &[]).is_err());
}
#[tokio::test]
#[ignore = "requires BUSHLINE_FIXTURE_ROOT; no private data in CI"]
async fn real_fixture_equality_and_determinism() {
    let root = std::env::var("BUSHLINE_FIXTURE_ROOT").expect("set fixture root");
    let configs: Vec<LayerConfig> = ["osm", "topo50", "aerial"]
        .iter()
        .map(|id| {
            let path = Path::new(env!("CARGO_MANIFEST_DIR"))
                .join("fixtures")
                .join(format!("{id}.json"));
            let mut c: LayerConfig = serde_json::from_slice(&std::fs::read(path).unwrap()).unwrap();
            c.input = Path::new(&root).join(c.input);
            c
        })
        .collect();
    let a = tempfile::tempdir().unwrap();
    let b = tempfile::tempdir().unwrap();
    assemble(a.path(), "dev1", "2026-11-01T00:00:00Z", &configs, &[]).unwrap();
    assemble(b.path(), "dev2", "2026-11-01T00:00:00Z", &configs, &[]).unwrap();
    let hashes = verify(a.path(), "dev1", &configs);
    assert_eq!(hashes, verify(b.path(), "dev2", &configs));
    let server = Server::start(a.path()).await;
    let mut checked = 0;
    for cfg in &configs {
        let input = Archive::open(&cfg.input).unwrap();
        for entry in input.entries().unwrap() {
            for id in entry.id..entry.id + entry.run {
                let (z, x, y) = zxy(id);
                let r = server
                    .get(&format!("/v1/r/dev1/t/{}/{z}/{x}/{y}", cfg.id))
                    .await;
                assert_eq!(r.status(), 200);
                assert_eq!(
                    r.headers()
                        .get("content-encoding")
                        .map(|v| v.to_str().unwrap()),
                    if cfg.id == "osm" { Some("gzip") } else { None }
                );
                assert_eq!(
                    r.headers()["content-type"],
                    match cfg.id.as_str() {
                        "osm" => "application/vnd.mapbox-vector-tile",
                        "aerial" => "image/avif",
                        _ => "image/png",
                    }
                );
                assert_eq!(r.bytes().await.unwrap(), input.tile(id).unwrap().unwrap());
                checked += 1;
            }
        }
    }
    println!("verified {checked} real HTTP tile bodies");
    println!(
        "verified all input/output tiles in 3 fixture layers; {} deterministic objects",
        hashes.len()
    );
}

#[test]
fn published_must_be_utc_z_with_valid_calendar() {
    use bushline_tiles::assemble::valid_published;
    for ok in ["2026-11-01T00:00:00Z", "2024-02-29T23:59:59.123456789Z"] {
        assert!(valid_published(ok), "{ok}");
    }
    for bad in [
        "2026-11-01T13:00:00+13:00",
        "2026-11-01 00:00:00Z",
        "2026-02-29T00:00:00Z",
        "2026-11-01T24:00:00Z",
        "2026-11-01T00:00:60Z",
        "2026-11-01T00:00:00.Z",
        "2026-11-01T00:00:00.1234567890Z",
        "2026-11-01",
    ] {
        assert!(!valid_published(bad), "{bad}");
    }
}
