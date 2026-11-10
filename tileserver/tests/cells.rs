mod common;
use bushline_tiles::{assemble::assemble, gc::gc, store::Store};
use common::*;
use serde_json::{Value, json};
use std::{fs, path::Path, time::Duration};

fn object(store: &Path, h: &str) -> String {
    store
        .join("objects")
        .join(format!("{h}.pmtiles"))
        .to_string_lossy()
        .into_owned()
}

#[test]
fn prebuilt_cells_keep_split_hashes_and_precise_sources() {
    let a = tempfile::tempdir().unwrap();
    let b = tempfile::tempdir().unwrap();
    let raster = a.path().join("raster.pmtiles");
    source(&raster, false);
    let split = config(&raster, false);
    assemble(a.path(), "r1", "2026-11-01T00:00:00Z", &[split], &[]).unwrap();
    let state = Store::new(a.path().to_owned()).snapshot().unwrap();
    let layer = &state.layers[&("r1".into(), "png".into())];
    let cells: Vec<Value> = layer.cells.values().map(|c| {
        json!({"x": c["x"], "y": c["y"], "path": object(a.path(), c["sha256"].as_str().unwrap()), "sourceIds": ["test"]})
    }).collect();
    let overview = layer.value["bushline"]["overview"]["sha256"]
        .as_str()
        .map(|h| object(a.path(), h));
    let manifest = a.path().join("cells.json");
    fs::write(
        &manifest,
        serde_json::to_vec(&json!({"overview": overview, "cells": cells})).unwrap(),
    )
    .unwrap();
    let mut prebuilt = config(&raster, false);
    prebuilt.input = Default::default();
    prebuilt.cells = Some(manifest.clone());
    assemble(b.path(), "r2", "2026-11-01T00:00:00Z", &[prebuilt], &[]).unwrap();
    let again = Store::new(b.path().to_owned()).snapshot().unwrap();
    assert_eq!(state.objects, again.objects);
    let out = &again.layers[&("r2".into(), "png".into())];
    for (k, c) in &layer.cells {
        assert_eq!(c["sha256"], out.cells[k]["sha256"]);
        assert_eq!(out.cells[k]["sourceIds"], json!(["test"]));
    }
    assert_eq!(layer.value["minzoom"], out.value["minzoom"]);
    assert_eq!(layer.value["maxzoom"], out.value["maxzoom"]);

    let mut both = config(&raster, false);
    both.cells = Some(manifest.clone());
    assert!(assemble(b.path(), "r3", "2026-11-01T00:00:00Z", &[both], &[]).is_err());
    let mut wrong: Value = serde_json::from_slice(&fs::read(&manifest).unwrap()).unwrap();
    wrong["cells"][0]["x"] = json!(wrong["cells"][0]["x"].as_u64().unwrap() + 1);
    let moved = a.path().join("moved.json");
    fs::write(&moved, serde_json::to_vec(&wrong).unwrap()).unwrap();
    let mut bad = config(&raster, false);
    bad.input = Default::default();
    bad.cells = Some(moved);
    assert!(assemble(b.path(), "r4", "2026-11-01T00:00:00Z", &[bad], &[]).is_err());
    let mut unknown: Value = serde_json::from_slice(&fs::read(&manifest).unwrap()).unwrap();
    unknown["cells"][0]["sourceIds"] = json!(["not-a-layer-source"]);
    fs::write(&manifest, serde_json::to_vec(&unknown).unwrap()).unwrap();
    let mut bad = config(&raster, false);
    bad.input = Default::default();
    bad.cells = Some(manifest);
    assert!(assemble(b.path(), "r5", "2026-11-01T00:00:00Z", &[bad], &[]).is_err());
}

#[test]
fn gc_removes_only_unreferenced_objects_after_settling() {
    let dir = tempfile::tempdir().unwrap();
    build(dir.path(), "r1", &[]);
    let stray = dir
        .path()
        .join("objects")
        .join(format!("{}.pmtiles", "0".repeat(64)));
    fs::write(&stray, b"stray").unwrap();
    let retired = dir.path().join("releases").join("retired-1").join("layers");
    fs::create_dir_all(&retired).unwrap();
    fs::write(retired.join("aerial.json"), b"{}").unwrap();
    assert!(gc(dir.path(), true).is_err(), "pointer just changed");
    let old = std::time::SystemTime::now() - Duration::from_secs(3600);
    fs::File::options()
        .write(true)
        .open(dir.path().join("current.json"))
        .unwrap()
        .set_modified(old)
        .unwrap();
    let live = Store::new(dir.path().to_owned())
        .snapshot()
        .unwrap()
        .objects
        .len();
    assert_eq!(gc(dir.path(), false).unwrap(), (2, 7));
    assert!(stray.exists() && retired.exists());
    assert_eq!(gc(dir.path(), true).unwrap(), (2, 7));
    assert!(!stray.exists() && !retired.exists());
    assert!(
        Store::new(dir.path().to_owned()).snapshot().is_ok(),
        "live releases kept"
    );
    assert_eq!(
        fs::read_dir(dir.path().join("objects")).unwrap().count(),
        live
    );
}

#[test]
fn writer_lock_excludes_a_second_writer() {
    let dir = tempfile::tempdir().unwrap();
    let held = bushline_tiles::writer_lock(dir.path()).unwrap();
    let other = fs::File::open(dir.path().join(".writer.lock")).unwrap();
    assert!(
        other.try_lock().is_err(),
        "publication and gc must not interleave"
    );
    drop(held);
    assert!(other.try_lock().is_ok());
}
