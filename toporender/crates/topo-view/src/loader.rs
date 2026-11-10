//! CPU tile preparation, bounded independently of the uploaded tile cache.

use crate::Key;
use anyhow::Result;
use std::sync::Arc;
use topo_core::{geom::Pt, scene::Scene};
use topo_gpu::mesh::TileMesh;
use topo_pack::{Entry, Header};

pub(crate) struct Prepared {
    pub mesh: TileMesh,
    pub scene: Scene,
}

type Completed = (Key, Result<Prepared>);

fn prepare(header: &Header, pack: &[u8], entry: Entry) -> Result<Prepared> {
    let scene = header.tile(header.slice(pack, &entry)?)?;
    let bbox = header.grid.at(entry.level).bbox(entry.tx, entry.ty);
    let mesh = topo_gpu::mesh::build(&scene, Pt::new(bbox.min_x, bbox.min_y), Some(bbox))?;
    // Drop decoded geometry on the worker; upload needs only the rasters and paper scale.
    let scene = Scene { metres_per_mm: scene.metres_per_mm, rasters: scene.rasters, ..Scene::default() };
    Ok(Prepared { mesh, scene })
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
            let pack = Arc::new(pack);
            let (requests, rx) = mpsc::channel::<(Key, Entry)>();
            let rx = Arc::new(Mutex::new(rx));
            let (tx, results) = mpsc::channel();
            for i in 0..WORKERS {
                let (header, pack, rx, tx) = (header.clone(), pack.clone(), rx.clone(), tx.clone());
                thread::Builder::new().name(format!("topo-tile-{i}")).spawn(move || {
                    loop {
                        let request = rx.lock().unwrap().recv();
                        let Ok((key, entry)) = request else { break };
                        // A pan can make this result obsolete; the view discards it.
                        let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| prepare(&header, &pack, entry)))
                            .unwrap_or_else(|_| Err(anyhow::anyhow!("tile worker panicked")));
                        if tx.send((key, result)).is_err() {
                            break;
                        }
                    }
                })?;
            }
            Ok(Self { requests, results, pending: HashSet::new() })
        }

        pub fn load(&mut self, requests: impl Iterator<Item = (Key, Entry)>) -> Vec<Completed> {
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

        pub fn pending(&self) -> bool {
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

    pub fn load(&mut self, requests: impl Iterator<Item = (Key, Entry)>) -> Vec<Completed> {
        requests.take(1).map(|(key, entry)| (key, prepare(&self.header, &self.pack, entry))).collect()
    }

    pub fn pending(&self) -> bool {
        false
    }
}
