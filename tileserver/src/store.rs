pub use crate::snapshot::{Layer, Metadata, Snapshot, bounded};
use crate::{
    archive::{Archive, intact},
    snapshot::{Stamp, stamped},
    would_block,
};
use anyhow::{Result, ensure};
use lru::LruCache;
use std::{
    fs::{self, File},
    num::NonZeroUsize,
    path::PathBuf,
    sync::{Arc, Mutex, PoisonError, RwLock, TryLockError},
    time::{Duration, Instant},
};

/// How long a snapshot is served before its metadata files are checked again.
pub const RECHECK: Duration = Duration::from_secs(1);
/// Open archives kept with their decoded directories, across `SHARDS` independent locks.
const ARCHIVES: usize = 512;
const SHARDS: usize = 16;
/// Open handles kept for whole-object responses of every kind (archives, dataset files, media).
const FILES: usize = 64;

/// Locked on its own while an archive is opened, so one cold archive does not stall the rest.
type Slot = Arc<Mutex<Option<Arc<Archive>>>>;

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
    archives: Vec<Mutex<LruCache<String, Slot>>>,
    files: Mutex<LruCache<String, Arc<File>>>,
    pub(crate) tile_info: crate::tile_info::Pages,
    /// Files under `live/`, which change without a release.
    pub live: crate::live::Live,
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
            live: Default::default(),
            tile_info: Default::default(),
            files: Mutex::new(LruCache::new(NonZeroUsize::new(FILES).unwrap())),
            archives: (0..SHARDS)
                .map(|_| Mutex::new(LruCache::new(NonZeroUsize::new(ARCHIVES / SHARDS).unwrap())))
                .collect(),
        }
    }
    fn fresh(&self, seen: Stamp) -> Option<Arc<Snapshot>> {
        let guard = self.current.read().unwrap();
        let c = guard.as_ref()?;
        (c.stamp == seen && c.checked.elapsed() < self.recheck).then(|| c.snapshot.clone())
    }
    pub fn snapshot(&self) -> Result<Arc<Snapshot>> {
        self.current(true)
    }
    /// With `block` false, fails with [`crate::WouldBlock`] when the snapshot is due a recheck.
    pub fn current(&self, block: bool) -> Result<Arc<Snapshot>> {
        // One stat per request; the per-file checks below used to run on every request under
        // one lock and were most of a warm request's time.
        if let Some(s) = self.fresh(Stamp::of(&fs::metadata(&self.pointer)?)) {
            return Ok(s);
        }
        if !block {
            return would_block();
        }
        let _reload = self.reload.lock().unwrap();
        // Requests that queued here behind one recheck find its result with the same stat.
        if let Some(s) = self.fresh(Stamp::of(&fs::metadata(&self.pointer)?)) {
            return Ok(s);
        }
        let (bytes, seen) = stamped(&self.pointer, 256 * 1024)?;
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
        let next = Some(Current {
            stamp: seen,
            checked: Instant::now(),
            snapshot: snapshot.clone(),
        });
        // Freeing a replaced snapshot takes a while; not under the lock every request reads.
        let replaced = std::mem::replace(&mut *self.current.write().unwrap(), next);
        drop(replaced);
        Ok(snapshot)
    }
    pub fn object_path(&self, h: &str) -> PathBuf {
        self.dir.join("objects").join(format!("{h}.pmtiles"))
    }
    /// An open handle on `<store>/<dir>/<name>`, whatever kind of object that is, or `None`
    /// when no such file exists. Handles are shared and never read through their cursor. With
    /// `block` false, fails with [`crate::WouldBlock`] unless a still-valid handle is cached.
    pub fn file(&self, dir: &str, name: &str, size: u64, block: bool) -> Result<Option<Arc<File>>> {
        let key = format!("{dir}/{name}");
        let cached = self.files.lock().unwrap().get(&key).cloned();
        if let Some(f) = cached.filter(|f| intact(f, size)) {
            return Ok(Some(f));
        }
        if !block {
            return would_block();
        }
        let f = match File::open(self.dir.join(dir).join(name)) {
            Ok(f) => Arc::new(f),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(None),
            Err(e) => return Err(e.into()),
        };
        ensure!(f.metadata()?.len() == size, "object size mismatch");
        self.files.lock().unwrap().put(key, f.clone());
        Ok(Some(f))
    }
    /// With `block` false, fails with [`crate::WouldBlock`] unless the archive is already open.
    pub fn archive(&self, h: &str, size: u64, block: bool) -> Result<Arc<Archive>> {
        // Object names are hex hashes, so the first digit spreads them evenly.
        let digit = h.chars().next().and_then(|c| c.to_digit(16)).unwrap_or(0);
        let shard = digit as usize % SHARDS;
        let slot = {
            let mut shard = self.archives[shard].lock().unwrap();
            match shard.get(h) {
                Some(slot) => slot.clone(),
                None => {
                    let slot = Slot::default();
                    shard.put(h.to_owned(), slot.clone());
                    slot
                }
            }
        };
        // A slot is only ever a whole `Option`, so one poisoned by a panicking open is usable.
        let mut held = if block {
            slot.lock().unwrap_or_else(PoisonError::into_inner)
        } else {
            match slot.try_lock() {
                Ok(held) => held,
                Err(TryLockError::Poisoned(e)) => e.into_inner(),
                Err(TryLockError::WouldBlock) => return would_block(),
            }
        };
        if let Some(a) = held.as_ref().filter(|a| intact(&a.file, size)) {
            return Ok(a.clone());
        }
        if !block {
            return would_block();
        }
        *held = None;
        let path = self.object_path(h);
        ensure!(fs::metadata(&path)?.len() == size, "object size mismatch");
        let a = Arc::new(Archive::open_for_tiles(&path)?);
        *held = Some(a.clone());
        Ok(a)
    }
}
