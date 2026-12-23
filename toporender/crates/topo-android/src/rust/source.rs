//! Tiles fetched through the app (its disk cache, offline areas and HTTP
//! client) and prepared on worker threads.

use crate::app::{self, App, TileRef};
use crate::layer::lock;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, mpsc};
use topo_pack::{Entry, Header};
use topo_view::{Key, PendingTiles, Prepared, TileSource};

type Completed = (Key, anyhow::Result<Prepared>);

pub(super) struct AppSource {
    requests: mpsc::Sender<(Key, Entry)>,
    results: mpsc::Receiver<Completed>,
    pending: PendingTiles,
    workers: usize,
    /// Cleared when the source goes, so its workers fetch nothing more for it.
    alive: Arc<AtomicBool>,
}

impl Drop for AppSource {
    fn drop(&mut self) {
        self.alive.store(false, Ordering::Relaxed);
    }
}

impl AppSource {
    /// `source` names the pack to the app; `workers` threads fetch and prepare its tiles.
    pub fn new(app: &Arc<dyn App>, source: i32, header: Arc<Header>, workers: usize) -> AppSource {
        let (requests, rx) = mpsc::channel::<(Key, Entry)>();
        let rx = Arc::new(Mutex::new(rx));
        let (tx, results) = mpsc::channel();
        let alive = Arc::new(AtomicBool::new(true));
        for number in 0..workers {
            let (app, header, rx, tx, alive) = (app.clone(), header.clone(), rx.clone(), tx.clone(), alive.clone());
            app::worker(source, number, move || {
                loop {
                    let request = lock(&rx).recv();
                    let Ok((key, entry)) = request else { break };
                    if !alive.load(Ordering::Relaxed) {
                        break;
                    }
                    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| prepare(&*app, source, &header, entry)))
                        .unwrap_or_else(|_| Err(anyhow::anyhow!("tile worker panicked")));
                    if tx.send((key, result)).is_err() {
                        break;
                    }
                    app.repaint();
                }
            });
        }
        AppSource { requests, results, pending: PendingTiles::default(), workers, alive }
    }
}

fn prepare(app: &dyn App, source: i32, header: &Header, entry: Entry) -> anyhow::Result<Prepared> {
    let tile = TileRef { source, level: entry.level, x: entry.tx, y: entry.ty, offset: entry.offset, len: entry.len };
    let Some(block) = app::fetch(app, &tile) else { anyhow::bail!("{} is not available", app::name(&tile)) };
    let prepared = topo_view::prepare(header, &block, entry);
    if let Err(e) = &prepared {
        crate::log(crate::Priority::Warn, &format!("{} was not prepared: {e:#}", app::name(&tile)));
        // A mesh builder error does not imply bad stored bytes.
        if header.tile(&block).is_err() {
            app.reject(&tile, &block);
        }
    }
    prepared.map(Prepared::into_upload)
}

impl TileSource for AppSource {
    fn load(&mut self, requests: Vec<(Key, Entry)>) -> Vec<Completed> {
        let completed: Vec<Completed> = self.results.try_iter().filter(|(key, result)| self.pending.finish(key, result.is_ok())).collect();
        for (key, entry) in requests {
            // One waiting behind each worker, so a worker never idles between frames.
            if self.pending.len() >= self.workers * 2 {
                break;
            }
            if self.pending.contains(&key) || completed.iter().any(|(k, _)| *k == key) {
                continue;
            }
            if self.requests.send((key, entry)).is_ok() {
                self.pending.start(key);
            }
        }
        completed
    }

    fn pending(&self) -> bool {
        !self.pending.is_empty()
    }

    fn retry_pending(&mut self) {
        self.pending.retry_pending();
    }
}
