pub use crate::snapshot::{Layer, Metadata, Snapshot, bounded};
use crate::{
    archive::Archive,
    snapshot::{Stamp, stamped},
};
use anyhow::{Result, ensure};
use lru::LruCache;
use std::{
    fs::{self, File},
    num::NonZeroUsize,
    path::PathBuf,
    sync::{Arc, Mutex, RwLock},
    time::{Duration, Instant},
};

/// How long a snapshot is served before its metadata files are checked again.
pub const RECHECK: Duration = Duration::from_secs(1);

struct Current {
    stamp: Stamp,
    checked: Instant,
    snapshot: Arc<Snapshot>,
}
pub struct Store {
    pub dir: PathBuf,
    pointer: PathBuf,
    recheck: Duration,
    current: RwLock<Option<Current>>,
    reload: Mutex<()>,
    archives: Mutex<LruCache<String, Arc<Archive>>>,
    files: Mutex<LruCache<String, Arc<File>>>,
}
impl Store {
    pub fn new(dir: PathBuf) -> Self {
        Self::with_recheck(dir, RECHECK)
    }
    /// `recheck` bounds how long an edit in place to published metadata, which a store never
    /// needs, can go unnoticed; zero verifies on every request. A renamed pointer is always
    /// seen by the next request.
    pub fn with_recheck(dir: PathBuf, recheck: Duration) -> Self {
        Self {
            pointer: dir.join("current.json"),
            dir,
            recheck,
            current: RwLock::new(None),
            reload: Mutex::new(()),
            files: Mutex::new(LruCache::new(NonZeroUsize::new(64).unwrap())),
            archives: Mutex::new(LruCache::new(NonZeroUsize::new(32).unwrap())),
        }
    }
    fn fresh(&self, seen: Stamp) -> Option<Arc<Snapshot>> {
        let guard = self.current.read().unwrap();
        let c = guard.as_ref()?;
        (c.stamp == seen && c.checked.elapsed() < self.recheck).then(|| c.snapshot.clone())
    }
    pub fn snapshot(&self) -> Result<Arc<Snapshot>> {
        // One stat per request; the per-file checks below used to run on every request under
        // one lock and were most of a warm request's time.
        if let Some(s) = self.fresh(Stamp::of(&fs::metadata(&self.pointer)?)) {
            return Ok(s);
        }
        let _reload = self.reload.lock().unwrap();
        let (bytes, seen) = stamped(&self.pointer, 256 * 1024)?;
        if let Some(s) = self.fresh(seen) {
            return Ok(s);
        }
        let held = self
            .current
            .read()
            .unwrap()
            .as_ref()
            .map(|c| c.snapshot.clone());
        let snapshot = match held.filter(|s| s.pointer == bytes && s.unchanged()) {
            Some(s) => s,
            None => Arc::new(Snapshot::load(&self.dir, bytes)?),
        };
        *self.current.write().unwrap() = Some(Current {
            stamp: seen,
            checked: Instant::now(),
            snapshot: snapshot.clone(),
        });
        Ok(snapshot)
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
