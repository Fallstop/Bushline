//! One verified, immutable view of the releases a store serves.
use crate::{hash, valid_hash, valid_id};
use anyhow::{Result, ensure};
use bytes::Bytes;
use serde_json::Value;
use std::{
    collections::BTreeMap,
    fs::{self, File},
    io::{Read, Write},
    os::unix::fs::MetadataExt,
    path::{Path, PathBuf},
    sync::OnceLock,
};

/// Identifies one version of a file without reading it. A rename, the only way a store is
/// published, changes the inode; an edit in place changes the times.
#[derive(Clone, Copy, PartialEq, Eq)]
pub struct Stamp {
    file: (u64, u64),
    size: u64,
    modified: (i64, i64),
    changed: (i64, i64),
}
impl Stamp {
    pub fn of(m: &fs::Metadata) -> Self {
        Self {
            file: (m.dev(), m.ino()),
            size: m.size(),
            modified: (m.mtime(), m.mtime_nsec()),
            changed: (m.ctime(), m.ctime_nsec()),
        }
    }
}
/// Reads a file with the stamp taken first from the same descriptor, so a file replaced
/// meanwhile can leave a stale stamp (re-read next time) but never a newer stamp on older bytes.
pub fn stamped(path: &Path, limit: usize) -> Result<(Vec<u8>, Stamp)> {
    let file = File::open(path)?;
    let stamp = Stamp::of(&file.metadata()?);
    let mut bytes = Vec::new();
    file.take(limit as u64 + 1).read_to_end(&mut bytes)?;
    ensure!(bytes.len() <= limit, "metadata oversized");
    Ok((bytes, stamp))
}
pub fn bounded(path: &Path, limit: usize) -> Result<Vec<u8>> {
    Ok(stamped(path, limit)?.0)
}
pub fn etag(hash: &str) -> String {
    format!("\"sha256-{hash}\"")
}
/// The gzip representation of a JSON body, with the validator of those encoded bytes.
pub struct Gzip {
    pub bytes: Bytes,
    pub etag: String,
}
/// A body's gzip representation, made by the first request that asks for it and kept for
/// the snapshot's life: compressing everything at load would hold up every request during a
/// publication for representations of retained releases that nobody fetches.
#[derive(Default)]
pub struct Packed(OnceLock<Option<Gzip>>);
impl Packed {
    /// `None` when gzip would not make the body smaller. With `block` false, fails with
    /// [`crate::WouldBlock`] rather than compress on an async worker.
    pub fn of(&self, bytes: &[u8], block: bool) -> Result<Option<&Gzip>> {
        if let Some(made) = self.0.get() {
            return Ok(made.as_ref());
        }
        if !block {
            return crate::would_block();
        }
        Ok(self.0.get_or_init(|| gzip(bytes)).as_ref())
    }
}
fn gzip(bytes: &[u8]) -> Option<Gzip> {
    let mut encoder = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::new(6));
    encoder.write_all(bytes).ok()?;
    let packed = encoder.finish().ok()?;
    (packed.len() < bytes.len()).then(|| Gzip {
        etag: etag(&hash(&packed)),
        bytes: packed.into(),
    })
}
/// A metadata file held in memory after verification; routes serve these bytes, not the disk's.
pub struct Metadata {
    pub bytes: Bytes,
    pub hash: String,
    pub etag: String,
    pub gzip: Packed,
    pub path: PathBuf,
    stamp: Stamp,
}
impl Metadata {
    fn new(path: PathBuf, bytes: Vec<u8>, stamp: Stamp) -> Self {
        let hash = hash(&bytes);
        Self {
            etag: etag(&hash),
            gzip: Packed::default(),
            bytes: bytes.into(),
            hash,
            path,
            stamp,
        }
    }
    fn unchanged(&self) -> bool {
        fs::metadata(&self.path).is_ok_and(|m| Stamp::of(&m) == self.stamp)
    }
}
pub struct Layer {
    pub meta: Metadata,
    pub index: Metadata,
    pub value: Value,
    pub cells: BTreeMap<(u32, u32), Value>,
}
pub struct Snapshot {
    pub pointer: Bytes,
    pub etag: String,
    pub gzip: Packed,
    pub layers: BTreeMap<(String, String), Layer>,
    pub objects: BTreeMap<String, u64>,
    /// Dataset descriptors by (release, dataset) and the gzip objects they reference.
    pub datasets: BTreeMap<(String, String), Metadata>,
    pub dataset_objects: BTreeMap<String, u64>,
    /// Images that dataset features link to, from each descriptor's media index.
    pub media_objects: BTreeMap<String, u64>,
    records: Vec<Metadata>,
}
fn text(v: &Value) -> Result<&str> {
    v.as_str().ok_or_else(|| anyhow::anyhow!("expected string"))
}
fn number(v: &Value) -> Result<u64> {
    v.as_u64().ok_or_else(|| anyhow::anyhow!("expected number"))
}
fn verified(path: PathBuf, record: &Value, limit: usize) -> Result<Metadata> {
    let (bytes, stamp) = stamped(&path, limit)?;
    let m = Metadata::new(path, bytes, stamp);
    ensure!(
        text(&record["sha256"])? == m.hash && number(&record["bytes"])? == m.bytes.len() as u64,
        "metadata hash/size mismatch"
    );
    Ok(m)
}
impl Snapshot {
    pub fn load(store: &Path, pointer: Vec<u8>) -> Result<Self> {
        let p: Value = serde_json::from_slice(&pointer)?;
        ensure!(p["schemaVersion"] == 1, "unknown schema");
        let current = text(&p["release"])?;
        ensure!(valid_id(current), "invalid release");
        let mut releases = vec![current.to_string()];
        for r in p["retained"]
            .as_array()
            .ok_or_else(|| anyhow::anyhow!("retained missing"))?
        {
            let r = text(r)?;
            ensure!(
                valid_id(r) && !releases.iter().any(|v| v == r),
                "invalid retained release"
            );
            releases.push(r.to_owned());
        }
        let mut out = Self {
            etag: etag(&hash(&pointer)),
            gzip: Packed::default(),
            pointer: pointer.into(),
            layers: BTreeMap::new(),
            objects: BTreeMap::new(),
            datasets: BTreeMap::new(),
            dataset_objects: BTreeMap::new(),
            media_objects: BTreeMap::new(),
            records: Vec::new(),
        };
        for release in releases {
            let path = store.join("releases").join(&release);
            let record_path = path.join("release.json");
            let (bytes, stamp) = stamped(&record_path, 256 * 1024)?;
            if release == current {
                ensure!(out.pointer == bytes, "current release changed");
            }
            let r: Value = serde_json::from_slice(&bytes)?;
            out.records.push(Metadata::new(record_path, bytes, stamp));
            ensure!(
                r["schemaVersion"] == 1 && r["release"] == release,
                "release record mismatch"
            );
            let records = r["layers"]
                .as_array()
                .ok_or_else(|| anyhow::anyhow!("layers missing"))?;
            ensure!(!records.is_empty(), "empty release");
            for record in records {
                let id = text(&record["id"])?;
                ensure!(valid_id(id), "invalid layer");
                ensure!(
                    record["url"] == format!("/v1/r/{release}/layers/{id}.json"),
                    "invalid layer URL"
                );
                let meta = verified(
                    path.join("layers").join(format!("{id}.json")),
                    record,
                    256 * 1024,
                )?;
                let v: Value = serde_json::from_slice(&meta.bytes)?;
                let b = &v["bushline"];
                let min = number(&v["minzoom"])?;
                let max = number(&v["maxzoom"])?;
                let cz = number(&b["cellZoom"])?;
                ensure!(
                    min <= max && max <= 31 && cz >= min && cz <= 31,
                    "invalid zooms"
                );
                ensure!(
                    v["tilejson"] == "3.0.0"
                        && v["tiles"]
                            == serde_json::json!([format!(
                                "/v1/r/{release}/t/{id}/{{z}}/{{x}}/{{y}}"
                            )]),
                    "invalid tile metadata"
                );
                ensure!(
                    ["avif", "png", "webp", "mvt"].contains(&text(&b["format"])?),
                    "invalid format"
                );
                ensure!(
                    b["tileCompression"] == "none"
                        || (b["format"] == "mvt" && b["tileCompression"] == "gzip"),
                    "invalid compression"
                );
                ensure!(
                    b["cells"]["url"] == format!("/v1/r/{release}/layers/{id}/cells.json"),
                    "invalid index URL"
                );
                let index = verified(
                    path.join("layers").join(id).join("cells.json"),
                    &b["cells"],
                    8 * 1024 * 1024,
                )?;
                let c: Value = serde_json::from_slice(&index.bytes)?;
                ensure!(
                    c["schemaVersion"] == 1
                        && c["layer"] == id
                        && c["release"] == release
                        && c["cellZoom"] == cz,
                    "invalid index"
                );
                let mut cells = BTreeMap::new();
                let mut last = None;
                let records = c["cells"]
                    .as_array()
                    .ok_or_else(|| anyhow::anyhow!("cells missing"))?;
                ensure!(
                    number(&b["cells"]["count"])? == records.len() as u64,
                    "cell count mismatch"
                );
                for cell in records {
                    let x = number(&cell["x"])?;
                    let y = number(&cell["y"])?;
                    ensure!(
                        x < 1 << cz && y < 1 << cz && last.is_none_or(|k| k < (x, y)),
                        "invalid cell order/coordinates"
                    );
                    last = Some((x, y));
                    ensure!(
                        number(&cell["minzoom"])? >= cz
                            && number(&cell["maxzoom"])? <= max
                            && number(&cell["minzoom"])? <= number(&cell["maxzoom"])?,
                        "invalid cell zoom"
                    );
                    out.object(cell)?;
                    cells.insert((x as u32, y as u32), cell.clone());
                }
                if !b["overview"].is_null() {
                    out.object(&b["overview"])?;
                }
                ensure!(
                    out.layers
                        .insert(
                            (release.clone(), id.to_string()),
                            Layer {
                                meta,
                                index,
                                value: v,
                                cells
                            }
                        )
                        .is_none(),
                    "duplicate layer"
                );
            }
            out.load_datasets(&path, &release, &r)?;
        }
        Ok(out)
    }
    /// Whether every metadata file is still the version this snapshot verified.
    pub fn unchanged(&self) -> bool {
        self.records
            .iter()
            .chain(self.layers.values().flat_map(|l| [&l.meta, &l.index]))
            .chain(self.datasets.values())
            .all(Metadata::unchanged)
    }
    fn load_datasets(&mut self, path: &Path, release: &str, r: &Value) -> Result<()> {
        let Some(records) = r.get("datasets") else {
            return Ok(());
        };
        let records = records
            .as_array()
            .ok_or_else(|| anyhow::anyhow!("datasets must be an array"))?;
        for record in records {
            let id = text(&record["id"])?;
            ensure!(valid_id(id), "invalid dataset");
            ensure!(
                record["url"] == format!("/v1/r/{release}/datasets/{id}.json"),
                "invalid dataset URL"
            );
            let meta = verified(
                path.join("datasets").join(format!("{id}.json")),
                record,
                crate::datasets::DESCRIPTOR_LIMIT,
            )?;
            let v: Value = serde_json::from_slice(&meta.bytes)?;
            ensure!(v["id"] == id, "dataset ID mismatch");
            for (h, n) in crate::datasets::objects(&v)? {
                if let Some(old) = self.dataset_objects.insert(h, n) {
                    ensure!(old == n, "conflicting dataset object size");
                }
            }
            if let Some(media) = v.get("media") {
                let index = verified(
                    path.join("datasets").join(format!("{id}.media.json")),
                    &media["index"],
                    crate::media::INDEX_LIMIT,
                )?;
                for (h, n) in crate::media::index(&index.bytes, media)? {
                    if let Some(old) = self.media_objects.insert(h, n) {
                        ensure!(old == n, "conflicting media object size");
                    }
                }
                self.records.push(index);
            }
            ensure!(
                self.datasets
                    .insert((release.to_owned(), id.to_owned()), meta)
                    .is_none(),
                "duplicate dataset"
            );
        }
        Ok(())
    }
    fn object(&mut self, v: &Value) -> Result<()> {
        let h = text(&v["sha256"])?;
        ensure!(valid_hash(h), "invalid object hash");
        let n = number(&v["bytes"])?;
        if let Some(old) = self.objects.insert(h.to_owned(), n) {
            ensure!(old == n, "conflicting object size");
        }
        Ok(())
    }
}
