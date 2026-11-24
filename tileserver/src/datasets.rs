//! Datasets: whole-file data published with a release (DOC tracks, huts and campsites), not tiled.
//!
//! Config JSON for `assemble --dataset` (paths resolve against the process working directory):
//! `{"id": "doc", "name": "…", "snapshotDate": "2026-11-03", "attribution": "…", "sources": [{…}],
//!   "files": [{"id": "tracks", "path": "…/doc-tracks.geojson"}]}`, plus an optional `"media"` (see `media.rs`).
use crate::{
    compat, hash,
    media::{self, MediaInput},
    store::bounded,
    valid_hash, valid_id,
    writer::{atomic, sync_dir},
};
use anyhow::{Context, Result, ensure};
use serde::Deserialize;
use serde_json::{Value, json};
use std::{
    collections::{BTreeSet, HashSet},
    fs,
    io::Write,
    path::Path,
    path::PathBuf,
};

pub const DESCRIPTOR_LIMIT: usize = 256 * 1024;
/// Decompressed size cap per file; the Android client holds a file in memory to parse it.
pub const CONTENT_LIMIT: u64 = 64 * 1024 * 1024;
pub const MAX_FILES: usize = 16;
pub const OBJECTS: &str = "dataset-objects";

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct DatasetConfig {
    pub id: String,
    pub name: String,
    pub snapshot_date: String,
    pub attribution: String,
    pub sources: Vec<Value>,
    pub files: Vec<FileInput>,
    #[serde(default)]
    pub media: Option<MediaInput>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct FileInput {
    pub id: String,
    pub path: PathBuf,
}

pub fn object_url(sha256: &str) -> String {
    format!("/v1/o/{sha256}.geojson.gz")
}

/// Feature count of a GeoJSON FeatureCollection whose features all carry unique string IDs.
fn features(bytes: &[u8]) -> Result<u64> {
    let v: Value = serde_json::from_slice(bytes)?;
    ensure!(v["type"] == "FeatureCollection", "not a FeatureCollection");
    let features = v["features"]
        .as_array()
        .ok_or_else(|| anyhow::anyhow!("features missing"))?;
    let mut ids = HashSet::new();
    for f in features {
        ensure!(f["type"] == "Feature", "feature without type Feature");
        let id = f["id"]
            .as_str()
            .ok_or_else(|| anyhow::anyhow!("feature without a string id"))?;
        ensure!(ids.insert(id), "duplicate feature id {id}");
        ensure!(
            f["properties"].is_object(),
            "feature {id} has no properties"
        );
    }
    Ok(features.len() as u64)
}

fn gzip(bytes: &[u8]) -> Result<Vec<u8>> {
    let mut gz = flate2::GzBuilder::new()
        .mtime(0)
        .write(Vec::new(), flate2::Compression::best());
    gz.write_all(bytes)?;
    Ok(gz.finish()?)
}

fn store_object(objects: &Path, sha256: &str, bytes: &[u8]) -> Result<()> {
    let path = objects.join(format!("{sha256}.geojson.gz"));
    if path.is_file() && fs::read(&path).is_ok_and(|b| hash(&b) == sha256) {
        return Ok(());
    }
    atomic(&path, bytes)
}

/// Descriptors hold no release ID, so unchanged data keeps its descriptor hash across releases.
/// Returns the descriptor and, for a dataset with media, the media index that goes beside it.
pub fn build(config: &DatasetConfig, store: &Path) -> Result<(Vec<u8>, Option<Vec<u8>>)> {
    ensure!(valid_id(&config.id), "invalid dataset ID {}", config.id);
    // `x`'s media index is `datasets/x.media.json`, which is also where dataset `x.media` would go.
    ensure!(
        !config.id.ends_with(".media"),
        "dataset IDs may not end in .media"
    );
    ensure!(
        !config.files.is_empty() && config.files.len() <= MAX_FILES,
        "a dataset needs 1-{MAX_FILES} files"
    );
    let mut files = Vec::new();
    let mut linked = BTreeSet::new();
    for f in &config.files {
        let content = bounded(&f.path, CONTENT_LIMIT as usize)
            .with_context(|| format!("dataset file {}", f.path.display()))?;
        ensure!(
            !content.is_empty(),
            "empty dataset file {}",
            f.path.display()
        );
        let count = features(&content)
            .with_context(|| format!("dataset file {} is not valid", f.path.display()))?;
        media::references(&content, &mut linked);
        let packed = gzip(&content)?;
        let sha = hash(&packed);
        store_object(&store.join(OBJECTS), &sha, &packed)?;
        files.push(json!({
            "id": f.id, "format": "geojson", "compression": "gzip", "url": object_url(&sha),
            "sha256": sha, "bytes": packed.len(),
            "content": {"sha256": hash(&content), "bytes": content.len()}, "features": count,
        }));
    }
    let mut descriptor = json!({
        "schemaVersion": 1, "id": config.id, "name": config.name, "snapshotDate": config.snapshot_date,
        "attribution": config.attribution, "files": files, "sources": config.sources,
    });
    let index = match &config.media {
        Some(input) => {
            let (value, index) = media::build(input, store, &linked)?;
            descriptor["media"] = value;
            Some(index)
        }
        None => {
            ensure!(
                linked.is_empty(),
                "dataset {} links media objects but names no media directory",
                config.id
            );
            None
        }
    };
    compat::check_dataset(&descriptor)?;
    let bytes = serde_json::to_vec(&descriptor)?;
    ensure!(
        bytes.len() <= DESCRIPTOR_LIMIT,
        "dataset descriptor exceeds 256 KiB"
    );
    Ok((bytes, index))
}

pub fn stage(
    configs: &[DatasetConfig],
    store: &Path,
    stage: &Path,
    release: &str,
) -> Result<Vec<Value>> {
    let mut ids = HashSet::new();
    let mut records = Vec::new();
    for config in configs {
        ensure!(ids.insert(&config.id), "duplicate dataset ID {}", config.id);
        let (bytes, index) = build(config, store)?;
        let dir = stage.join("datasets");
        atomic(&dir.join(format!("{}.json", config.id)), &bytes)?;
        if let Some(index) = index {
            atomic(&dir.join(format!("{}.media.json", config.id)), &index)?;
        }
        records.push(json!({
            "id": config.id, "url": format!("/v1/r/{release}/datasets/{}.json", config.id),
            "sha256": hash(&bytes), "bytes": bytes.len(),
        }));
    }
    records.sort_by(|a, b| a["id"].as_str().cmp(&b["id"].as_str()));
    if !records.is_empty() {
        sync_dir(&stage.join("datasets"))?;
    }
    Ok(records)
}

pub fn objects(descriptor: &Value) -> Result<Vec<(String, u64)>> {
    compat::check_dataset(descriptor)?;
    descriptor["files"]
        .as_array()
        .into_iter()
        .flatten()
        .map(|f| {
            let h = f["sha256"].as_str().unwrap_or_default();
            ensure!(valid_hash(h), "invalid dataset object hash");
            Ok((h.to_owned(), f["bytes"].as_u64().unwrap_or_default()))
        })
        .collect()
}
