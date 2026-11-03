use crate::{archive::Archive, hash, valid_hash, valid_id};
use anyhow::{Result, ensure};
use lru::LruCache;
use serde_json::Value;
use std::{
    collections::BTreeMap,
    fs::{self, File},
    io::Read,
    num::NonZeroUsize,
    path::{Path, PathBuf},
    sync::{Arc, Mutex},
};

pub fn bounded(path: &Path, limit: usize) -> Result<Vec<u8>> {
    let mut bytes = Vec::new();
    File::open(path)?
        .take(limit as u64 + 1)
        .read_to_end(&mut bytes)?;
    ensure!(bytes.len() <= limit, "metadata oversized");
    Ok(bytes)
}
pub struct Metadata {
    pub bytes: Vec<u8>,
    pub hash: String,
    pub path: PathBuf,
    stamp: (u64, std::time::SystemTime),
}
pub struct Layer {
    pub meta: Metadata,
    pub index: Metadata,
    pub value: Value,
    pub cells: BTreeMap<(u32, u32), Value>,
}
pub struct Snapshot {
    pub pointer: Vec<u8>,
    pub layers: BTreeMap<(String, String), Layer>,
    pub objects: BTreeMap<String, u64>,
    /// Dataset descriptors by (release, dataset) and the gzip objects they reference.
    pub datasets: BTreeMap<(String, String), Metadata>,
    pub dataset_objects: BTreeMap<String, u64>,
    records: Vec<Metadata>,
}
fn text(v: &Value) -> Result<&str> {
    v.as_str().ok_or_else(|| anyhow::anyhow!("expected string"))
}
fn number(v: &Value) -> Result<u64> {
    v.as_u64().ok_or_else(|| anyhow::anyhow!("expected number"))
}
fn verified(path: PathBuf, record: &Value, limit: usize) -> Result<Metadata> {
    let bytes = bounded(&path, limit)?;
    let hash = hash(&bytes);
    ensure!(
        text(&record["sha256"])? == hash && number(&record["bytes"])? == bytes.len() as u64,
        "metadata hash/size mismatch"
    );
    let stat = fs::metadata(&path)?;
    let stamp = (stat.len(), stat.modified()?);
    Ok(Metadata {
        bytes,
        hash,
        path,
        stamp,
    })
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
            pointer,
            layers: BTreeMap::new(),
            objects: BTreeMap::new(),
            datasets: BTreeMap::new(),
            dataset_objects: BTreeMap::new(),
            records: Vec::new(),
        };
        for release in releases {
            let path = store.join("releases").join(&release);
            let bytes = bounded(&path.join("release.json"), 256 * 1024)?;
            if release == current {
                ensure!(bytes == out.pointer, "current release changed");
            }
            let r: Value = serde_json::from_slice(&bytes)?;
            let record_path = path.join("release.json");
            let stat = fs::metadata(&record_path)?;
            out.records.push(Metadata {
                hash: hash(&bytes),
                bytes,
                path: record_path,
                stamp: (stat.len(), stat.modified()?),
            });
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
pub struct Store {
    pub dir: PathBuf,
    snapshot: Mutex<Option<Arc<Snapshot>>>,
    archives: Mutex<LruCache<String, Arc<Archive>>>,
    files: Mutex<LruCache<String, Arc<File>>>,
}
impl Store {
    pub fn new(dir: PathBuf) -> Self {
        Self {
            dir,
            snapshot: Mutex::new(None),
            files: Mutex::new(LruCache::new(NonZeroUsize::new(64).unwrap())),
            archives: Mutex::new(LruCache::new(NonZeroUsize::new(32).unwrap())),
        }
    }
    pub fn snapshot(&self) -> Result<Arc<Snapshot>> {
        let bytes = bounded(&self.dir.join("current.json"), 256 * 1024)?;
        let mut guard = self.snapshot.lock().unwrap();
        if let Some(s) = guard.as_ref().filter(|s| {
            s.pointer == bytes
                && s.records
                    .iter()
                    .chain(s.layers.values().flat_map(|l| [&l.meta, &l.index]))
                    .chain(s.datasets.values())
                    .all(|m| {
                        fs::metadata(&m.path).is_ok_and(|stat| {
                            stat.len() == m.stamp.0 && stat.modified().ok() == Some(m.stamp.1)
                        })
                    })
        }) {
            return Ok(s.clone());
        }
        let next = Arc::new(Snapshot::load(&self.dir, bytes)?);
        *guard = Some(next.clone());
        Ok(next)
    }
    pub fn object_path(&self, h: &str) -> PathBuf {
        self.dir.join("objects").join(format!("{h}.pmtiles"))
    }
    pub fn dataset_path(&self, h: &str) -> PathBuf {
        self.dir
            .join(crate::datasets::OBJECTS)
            .join(format!("{h}.geojson.gz"))
    }
    pub fn object_file(&self, h: &str, size: u64) -> Result<Arc<File>> {
        self.open_file(self.object_path(h), size)
    }
    pub fn dataset_file(&self, h: &str, size: u64) -> Result<Arc<File>> {
        self.open_file(self.dataset_path(h), size)
    }
    fn open_file(&self, path: PathBuf, size: u64) -> Result<Arc<File>> {
        ensure!(fs::metadata(&path)?.len() == size, "object size mismatch");
        let key = path.to_string_lossy().into_owned();
        let mut files = self.files.lock().unwrap();
        if let Some(f) = files.get(&key) {
            return Ok(f.clone());
        }
        let f = Arc::new(File::open(path)?);
        files.put(key, f.clone());
        Ok(f)
    }
    pub fn archive(&self, h: &str, size: u64) -> Result<Arc<Archive>> {
        let path = self.object_path(h);
        ensure!(fs::metadata(&path)?.len() == size, "object size mismatch");
        let mut cache = self.archives.lock().unwrap();
        if let Some(a) = cache.get(h) {
            return Ok(a.clone());
        }
        let a = Arc::new(Archive::open(&path)?);
        cache.put(h.to_owned(), a.clone());
        Ok(a)
    }
}
