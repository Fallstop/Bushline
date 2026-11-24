mod common;
use bushline_tiles::{assemble::assemble, store::Store};
use common::*;
use serde_json::Value;
use std::fs;
#[tokio::test]
async fn dropped_objects_and_missing_tile_storage() {
    let dir = tempfile::tempdir().unwrap();
    build(dir.path(), "r1", &[]);
    let old = Store::new(dir.path().to_owned()).snapshot().unwrap();
    let old_hash = old.layers[&("r1".into(), "osm".into())].cells[&(1, 0)]["sha256"]
        .as_str()
        .unwrap()
        .to_owned();
    let source = dir.path().join("input.pmtiles");
    let mut bytes = fs::read(&source).unwrap();
    *bytes.last_mut().unwrap() ^= 1;
    fs::write(&source, bytes).unwrap();
    let configs = [config(&source, true)];
    assemble(
        dir.path(),
        "r2",
        "2026-11-01T00:00:00Z",
        &configs,
        &["r1".into()],
    )
    .unwrap();
    let s = Server::start(dir.path()).await;
    let path = format!("/v1/o/{old_hash}.pmtiles");
    assert_eq!(s.get(&path).await.status(), 200);
    assemble(dir.path(), "r3", "2026-11-01T00:00:00Z", &configs, &[]).unwrap();
    assert_eq!(s.get(&path).await.status(), 404);
    let snap = Store::new(dir.path().to_owned()).snapshot().unwrap();
    let hash = snap.layers[&("r3".into(), "osm".into())].cells[&(1, 0)]["sha256"]
        .as_str()
        .unwrap();
    // An archive cut short in place while its handle is cached no longer matches its record.
    let other = snap.layers[&("r3".into(), "osm".into())].cells[&(0, 0)]["sha256"]
        .as_str()
        .unwrap();
    let other = dir.path().join("objects").join(format!("{other}.pmtiles"));
    for _ in 0..2 {
        assert_eq!(s.get("/v1/r/r3/t/osm/12/0/0").await.status(), 200);
    }
    let cut = fs::metadata(&other).unwrap().len() - 1;
    fs::OpenOptions::new()
        .write(true)
        .open(&other)
        .unwrap()
        .set_len(cut)
        .unwrap();
    assert_eq!(s.get("/v1/r/r3/t/osm/12/0/0").await.status(), 503);
    // Served twice first, so the archive is open and cached when its file goes away.
    for _ in 0..2 {
        assert_eq!(s.get("/v1/r/r3/t/osm/12/1/0").await.status(), 200);
    }
    fs::remove_file(dir.path().join("objects").join(format!("{hash}.pmtiles"))).unwrap();
    assert_eq!(s.get("/v1/r/r3/t/osm/12/1/0").await.status(), 503);
    assert_eq!(s.get(&format!("/v1/o/{hash}.pmtiles")).await.status(), 404);
}
#[tokio::test]
async fn inconsistent_metadata_fails_closed() {
    for corrupt in [
        "missing-index",
        "bad-index",
        "oversized-layer",
        "invalid-reference",
        "missing-release",
    ] {
        let dir = tempfile::tempdir().unwrap();
        build(dir.path(), "r1", &[]);
        let s = Server::strict(dir.path()).await;
        assert_eq!(s.get("/v1/release").await.status(), 200);
        match corrupt {
            "missing-index" => {
                fs::remove_file(dir.path().join("releases/r1/layers/osm/cells.json")).unwrap()
            }
            "bad-index" => {
                fs::write(dir.path().join("releases/r1/layers/osm/cells.json"), "{}").unwrap()
            }
            "oversized-layer" => fs::write(
                dir.path().join("releases/r1/layers/osm.json"),
                vec![b' '; 256 * 1024 + 1],
            )
            .unwrap(),
            "invalid-reference" => {
                let path = dir.path().join("current.json");
                let mut p: Value = serde_json::from_slice(&fs::read(&path).unwrap()).unwrap();
                p["layers"][0]["sha256"] = "f".repeat(64).into();
                fs::write(path, serde_json::to_vec(&p).unwrap()).unwrap();
            }
            _ => fs::remove_file(dir.path().join("releases/r1/release.json")).unwrap(),
        }
        for path in [
            "/v1/release",
            "/v1/r/r1/layers/osm.json",
            "/v1/r/r1/t/osm/12/0/0",
        ] {
            let r = s.get(path).await;
            assert_eq!(r.status(), 503, "{corrupt} {path}");
            assert_eq!(r.headers()["cache-control"], "no-store");
            assert!(r.bytes().await.unwrap().is_empty());
        }
    }
}
#[tokio::test]
async fn edited_metadata_is_noticed_within_the_recheck_interval() {
    let dir = tempfile::tempdir().unwrap();
    build(dir.path(), "r1", &[]);
    let s = Server::start(dir.path()).await;
    let path = dir.path().join("releases/r1/layers/osm.json");
    let verified = fs::read(&path).unwrap();
    assert_eq!(s.get("/v1/r/r1/layers/osm.json").await.status(), 200);
    fs::write(&path, "{}").unwrap();
    // Inside the interval the verified copy may still be served, never the edited bytes.
    let r = s.get("/v1/r/r1/layers/osm.json").await;
    if r.status() == 200 {
        assert_eq!(r.bytes().await.unwrap(), verified);
    } else {
        assert_eq!(r.status(), 503);
    }
    tokio::time::sleep(bushline_tiles::store::RECHECK + std::time::Duration::from_millis(100))
        .await;
    for path in ["/v1/r/r1/layers/osm.json", "/v1/release", "/healthz"] {
        assert_eq!(s.get(path).await.status(), 503, "{path}");
    }
    // Still failing on later requests, not only on the one that rechecked.
    assert_eq!(s.get("/v1/r/r1/t/osm/12/0/0").await.status(), 503);
    fs::write(&path, &verified).unwrap();
    assert_eq!(s.get("/v1/r/r1/layers/osm.json").await.status(), 200);
}
