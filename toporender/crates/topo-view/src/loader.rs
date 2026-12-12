//! CPU tile preparation, bounded independently of the uploaded tile cache.

use crate::Key;
use anyhow::Result;
use std::sync::Arc;
use topo_core::{geom::Pt, scene::Scene};
use topo_gpu::TileBytes;
use topo_gpu::mesh::TileMesh;
use topo_pack::{Entry, Header};

/// A tile ready to upload: its mesh, and the scene's rasters and paper scale.
pub struct Prepared {
    pub mesh: TileMesh,
    pub scene: Scene,
    /// Where the arrays and samples are, when they are not in `mesh` and `scene`.
    pub bulk: Option<Box<dyn TileBytes>>,
}

impl Prepared {
    /// Move the arrays into their upload layout on the worker. Keep
    /// `prepare` available for callers that need the logical mesh.
    pub fn into_upload(mut self) -> Self {
        if self.bulk.is_none() {
            self.bulk = Some(self.mesh.take_buffers(&mut self.scene.rasters));
        }
        self
    }

    /// Bytes of the bulk arrays, including rasters. In upload layout this
    /// is the amount to charge to the GPU cache.
    pub fn bytes(&self) -> usize {
        match &self.bulk {
            Some(b) => (0..3 + self.scene.rasters.len()).map(|p| b.len(p)).sum(),
            None => self.mesh.bytes() + self.scene.rasters.iter().map(|r| r.data.len()).sum::<usize>(),
        }
    }
}

pub(crate) type Completed = (Key, Result<Prepared>);

/// Decode and mesh one tile from its compressed block (`entry.len` bytes at `entry.offset`).
pub fn prepare(header: &Header, block: &[u8], entry: Entry) -> Result<Prepared> {
    let scene = header.tile(block)?;
    let bbox = header.grid.at(entry.level).bbox(entry.tx, entry.ty);
    let mesh = topo_gpu::mesh::build(&scene, Pt::new(bbox.min_x, bbox.min_y), Some(bbox))?;
    // Drop decoded geometry on the worker; upload needs only the rasters and paper scale.
    let scene = Scene { metres_per_mm: scene.metres_per_mm, rasters: scene.rasters, ..Scene::default() };
    Ok(Prepared { mesh, scene, bulk: None })
}

#[cfg(not(target_arch = "wasm32"))]
mod native {
    use super::*;
    use std::{
        collections::HashSet,
        sync::{Mutex, mpsc},
        thread,
    };

    const WORKERS: usize = 2;

    pub(crate) struct Loader {
        requests: mpsc::Sender<(Key, Entry)>,
        results: mpsc::Receiver<Completed>,
        pending: HashSet<Key>,
    }

    impl Loader {
        pub fn new(header: Arc<Header>, pack: Vec<u8>) -> Result<Self> {
            Self::spawn(move |entry| prepare(&header, header.slice(&pack, &entry)?, entry))
        }

        pub fn from_file(header: Arc<Header>, file: topo_pack::PackFile) -> Result<Self> {
            Self::spawn(move |entry| prepare(&header, &file.block(&entry)?, entry))
        }

        fn spawn(load: impl Fn(Entry) -> Result<Prepared> + Send + Sync + 'static) -> Result<Self> {
            let load = Arc::new(load);
            let (requests, rx) = mpsc::channel::<(Key, Entry)>();
            let rx = Arc::new(Mutex::new(rx));
            let (tx, results) = mpsc::channel();
            for i in 0..WORKERS {
                let (load, rx, tx) = (load.clone(), rx.clone(), tx.clone());
                thread::Builder::new().name(format!("topo-tile-{i}")).spawn(move || {
                    loop {
                        let request = rx.lock().unwrap().recv();
                        let Ok((key, entry)) = request else { break };
                        // A pan can make this result obsolete; the view discards it.
                        let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| load(entry).map(Prepared::into_upload)))
                            .unwrap_or_else(|_| Err(anyhow::anyhow!("tile worker panicked")));
                        if tx.send((key, result)).is_err() {
                            break;
                        }
                    }
                })?;
            }
            Ok(Self { requests, results, pending: HashSet::new() })
        }
    }

    impl crate::TileSource for Loader {
        fn load(&mut self, requests: Vec<(Key, Entry)>) -> Vec<Completed> {
            let completed: Vec<_> = self.results.try_iter().collect();
            for (key, _) in &completed {
                self.pending.remove(key);
            }
            for (key, entry) in requests {
                if self.pending.len() == WORKERS {
                    break;
                }
                // Completed tiles have not reached the GPU cache yet this frame.
                if self.pending.contains(&key) || completed.iter().any(|(k, _)| *k == key) {
                    continue;
                }
                if self.requests.send((key, entry)).is_ok() {
                    self.pending.insert(key);
                }
            }
            completed
        }

        fn pending(&self) -> bool {
            !self.pending.is_empty()
        }
    }
}

#[cfg(not(target_arch = "wasm32"))]
pub(crate) use native::Loader;

#[cfg(target_arch = "wasm32")]
pub(crate) struct Loader {
    header: Arc<Header>,
    pack: Vec<u8>,
}

#[cfg(target_arch = "wasm32")]
impl Loader {
    pub fn new(header: Arc<Header>, pack: Vec<u8>) -> Result<Self> {
        Ok(Self { header, pack })
    }
}

/// Without threads, one tile per frame on the render thread. Browsers that
/// stream a pack over HTTP use workers instead (see topo-app).
#[cfg(target_arch = "wasm32")]
impl crate::TileSource for Loader {
    fn load(&mut self, requests: Vec<(Key, Entry)>) -> Vec<Completed> {
        let header = &self.header;
        requests
            .into_iter()
            .take(1)
            .map(|(key, entry)| (key, header.slice(&self.pack, &entry).and_then(|b| prepare(header, b, entry)).map(Prepared::into_upload)))
            .collect()
    }

    fn pending(&self) -> bool {
        false
    }
}
