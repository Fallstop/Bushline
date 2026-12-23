//! The layer without an app or MapLibre, for `examples/maplibre`.

pub use crate::app::{App, TileRef};
pub use crate::host::{Device, FrameInfo, Host};
pub use crate::layer::{Detail, Stats};
use crate::layer::{PackInfo, Settings, Shared};
use std::path::PathBuf;
use std::sync::Arc;
use std::sync::atomic::Ordering;

/// What `TopoNative` offers the app, over an `App` of the caller's.
pub struct TestLayer(Arc<Shared>);

impl TestLayer {
    pub fn new(app: Arc<dyn App>, tile_bytes: u64, cell_bytes: u64, density: f32, cache_dir: Option<PathBuf>) -> TestLayer {
        let settings = Settings { tile_bytes, cell_bytes, density, cache_dir, sdk: 33, direct: false, log: false, gpu_time: false };
        TestLayer(Arc::new(Shared::new(app, settings)))
    }

    /// Whether `head` starts a pack; `None` clears the slot.
    pub fn set_pack(&self, slot: usize, source: i32, head: Option<&[u8]>, max_upp: f64) -> bool {
        let pack = match head.map(crate::engine::Pack::open).transpose() {
            Ok(pack) => pack,
            Err(_) => return false,
        };
        self.0.set_pack(slot, pack.map(|pack| PackInfo { pack, max_upp, source }));
        true
    }

    pub fn set_moving(&self, moving: bool) {
        self.0.moving.store(moving, Ordering::Relaxed);
    }

    pub fn set_offline(&self, offline: bool) {
        self.0.offline.store(offline, Ordering::Relaxed);
    }

    pub fn retry(&self) {
        self.0.retry();
    }

    pub fn stats(&self) -> Stats {
        self.0.stats()
    }

    /// Callbacks for one MapLibre layer.
    pub fn host(&self) -> Host {
        crate::host::callbacks(self.0.clone())
    }

    /// Make the next frame trap.
    #[cfg(not(feature = "rust-renderer"))]
    pub fn sabotage(&self) {
        self.0.sabotage();
    }
}
