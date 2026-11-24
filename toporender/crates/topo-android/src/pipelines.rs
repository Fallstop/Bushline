//! The GPU driver's compiled pipelines, kept in a file between launches.
//! Compiling them took the renderer's first frame about 230 ms on a
//! Snapdragon 845, under the launch cover, and as long again a second later
//! for the pack not on show.

use crate::{Priority, log};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

/// A map at rest looks for newly compiled pipelines at most this often.
const LOOK_EVERY: Duration = Duration::from_secs(30);
/// One file is written at a time, whichever layer asks.
static WRITING: Mutex<()> = Mutex::new(());

pub(crate) struct Pipelines {
    pub cache: wgpu::PipelineCache,
    file: PathBuf,
    /// The size of the cache when it was opened or last written whole: it only grows.
    kept: Arc<AtomicUsize>,
    looked: Option<Instant>,
}

impl Pipelines {
    /// The cache for this GPU and driver, from `dir` if a file for them is there.
    pub fn open(device: &wgpu::Device, adapter: &wgpu::AdapterInfo, dir: &Path) -> Option<Pipelines> {
        let file = dir.join(wgpu::util::pipeline_cache_key(adapter)?);
        let data = read(&file);
        // SAFETY: the bytes are what `get_data` gave this app before: `read` has checked them against
        // the sum they were written with, since the driver trusts all but their header. wgpu checks the
        // header is this driver's and this GPU's, and starts an empty cache if it is not.
        let cache = unsafe { device.create_pipeline_cache(&wgpu::PipelineCacheDescriptor { label: Some("topo"), data: data.as_deref(), fallback: true }) };
        // What the cache holds, not what the file did: a file wgpu refused must be written over.
        let kept = cache.get_data().map_or(0, |d| d.len());
        log(Priority::Info, &format!("compiled pipelines: {} bytes read, {kept} in use", data.map_or(0, |d| d.len())));
        Some(Pipelines { cache, file, kept: Arc::new(AtomicUsize::new(kept)), looked: None })
    }

    /// The map has come to rest with nothing left to draw: keep what has been compiled since the
    /// file was written, if it is some time since that was looked at.
    pub fn rest(&mut self) {
        if self.looked.is_none_or(|t| t.elapsed() >= LOOK_EVERY) {
            self.keep();
        }
    }

    /// Write the cache out if it has grown. Called on the render thread, as the cache must not
    /// outlive the device on another one; only the file is written elsewhere.
    pub fn keep(&mut self) {
        self.looked = Some(Instant::now());
        let Some(data) = self.cache.get_data() else { return };
        if data.len() == self.kept.load(Ordering::Relaxed) {
            return;
        }
        let (file, kept) = (self.file.clone(), self.kept.clone());
        let spawned = std::thread::Builder::new().name("topo-pipelines".into()).spawn(move || match save(&file, &data) {
            Ok(()) => {
                kept.store(data.len(), Ordering::Relaxed);
                log(Priority::Info, &format!("compiled pipelines: {} bytes kept", data.len()));
            }
            Err(e) => log(Priority::Warn, &format!("compiled pipelines not kept: {e}")),
        });
        if let Err(e) = spawned {
            log(Priority::Warn, &format!("compiled pipelines not kept: {e}"));
        }
    }
}

/// FNV-1a: enough to tell a file cut short or scrambled by a crash from a whole one.
fn sum(data: &[u8]) -> u64 {
    data.iter().fold(0xcbf2_9ce4_8422_2325, |h, b| (h ^ *b as u64).wrapping_mul(0x0000_0100_0000_01b3))
}

/// The cache data in `file`, if the file is whole; one that is not is removed.
fn read(file: &Path) -> Option<Vec<u8>> {
    let mut bytes = std::fs::read(file).ok()?;
    let whole = bytes.len() >= 8 && bytes[..8] == sum(&bytes[8..]).to_le_bytes();
    if !whole {
        let _ = std::fs::remove_file(file);
        return None;
    }
    bytes.drain(..8);
    Some(bytes)
}

/// Whole or not at all: the sum, then the data, synced before it takes the file's name.
fn save(file: &Path, data: &[u8]) -> std::io::Result<()> {
    let _one = WRITING.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
    if let Some(dir) = file.parent() {
        std::fs::create_dir_all(dir)?;
    }
    let part = file.with_extension("part");
    let mut out = std::fs::File::create(&part)?;
    out.write_all(&sum(data).to_le_bytes())?;
    out.write_all(data)?;
    out.sync_all()?;
    std::fs::rename(&part, file)
}
