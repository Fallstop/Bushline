//! The threads that fetch tiles through the app and have the renderer
//! prepare them.

use super::{Pack, ffi};
use crate::app::{self, App, TileRef};
use crate::layer::{Packs, lock};
use crate::{Priority, log};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, OnceLock, mpsc};

/// A prepared tile.
pub(super) struct Sheet(u64);

impl Sheet {
    /// The handle, for a call that frees it.
    pub fn take(self) -> u64 {
        let handle = self.0;
        std::mem::forget(self);
        handle
    }
}

impl Drop for Sheet {
    fn drop(&mut self) {
        // SAFETY: a handle of `topo_shop_prepare`, given back once.
        unsafe { ffi::topo_sheet_free(self.0) };
    }
}

/// Sheets the renderer is done with.
pub(super) struct Spent(u64);

impl Spent {
    pub fn new(handle: u64) -> Option<Spent> {
        (handle != 0).then_some(Spent(handle))
    }
}

impl Drop for Spent {
    fn drop(&mut self) {
        // SAFETY: a handle of `topo_engine_spent`, given back once.
        unsafe { ffi::topo_spent_free(self.0) };
    }
}

/// Workers for the main pack, as many as this phone's fast cores can take beside the frame, and for the overview's
/// fewer and larger tiles.
pub(super) fn hands() -> [usize; 2] {
    static HANDS: OnceLock<[usize; 2]> = OnceLock::new();
    *HANDS.get_or_init(|| {
        // SAFETY: a plain call.
        let main = unsafe { ffi::topo_crew_size() }.clamp(1, 4) as usize;
        [main, main.min(2)]
    })
}

enum Job {
    Prepare(ffi::Order),
    /// Giving megabytes back to the system takes a phone longer than the rest of a frame's bookkeeping.
    Free(Spent),
}

/// An order, with nothing where the tile could not be had.
type Finished = (ffi::Order, Option<Sheet>);

/// The workers for one set of packs. They finish the tiles in hand and go when it is dropped.
pub(super) struct Crew {
    jobs: Vec<mpsc::Sender<Job>>,
    finished: mpsc::Receiver<Finished>,
    /// Cleared when the crew goes, so its workers fetch nothing more for it.
    alive: Arc<AtomicBool>,
}

impl Drop for Crew {
    fn drop(&mut self) {
        self.alive.store(false, Ordering::Relaxed);
    }
}

impl Crew {
    pub fn new(app: &Arc<dyn App>, packs: &Packs) -> Crew {
        let (done, finished) = mpsc::channel();
        let alive = Arc::new(AtomicBool::new(true));
        let mut jobs = Vec::new();
        for (info, workers) in packs.iter().zip(hands()).filter_map(|(p, w)| Some((p.as_ref()?, w))) {
            let (send, take) = mpsc::channel();
            jobs.push(send);
            let take = Arc::new(Mutex::new(take));
            let given_up = Arc::new(Mutex::new(Vec::new()));
            for number in 0..workers {
                let (app, done, alive) = (app.clone(), done.clone(), alive.clone());
                let (source, take) = (info.source, take.clone());
                let bench = Bench { pack: info.pack.clone(), shop: 0, given_up: given_up.clone() };
                app::worker(source, number, move || work(&*app, source, bench, &take, &done, &alive));
            }
        }
        Crew { jobs, finished, alive }
    }

    pub fn finished(&self) -> impl Iterator<Item = Finished> + '_ {
        self.finished.try_iter()
    }

    pub fn order(&self, order: ffi::Order) {
        // Workers leave only when the crew goes.
        let _ = self.jobs[order.pack as usize].send(Job::Prepare(order));
    }

    pub fn free(&self, spent: Spent) {
        let _ = self.jobs[0].send(Job::Free(spent));
    }
}

fn work(app: &dyn App, source: i32, mut bench: Bench, jobs: &Mutex<mpsc::Receiver<Job>>, done: &mpsc::Sender<Finished>, alive: &AtomicBool) {
    loop {
        let job = lock(jobs).recv();
        let Ok(job) = job else { return };
        if !alive.load(Ordering::Relaxed) {
            return;
        }
        let order = match job {
            Job::Prepare(order) => order,
            Job::Free(spent) => {
                drop(spent);
                continue;
            }
        };
        let tile = TileRef { source, level: order.level as u8, x: order.x, y: order.y, offset: order.offset, len: order.len };
        let sheet = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| bench.make(app, &tile, &order))).unwrap_or_else(|_| {
            log(Priority::Warn, &format!("a worker panicked over {}", app::name(&tile)));
            None
        });
        if done.send((order, sheet)).is_err() {
            return;
        }
        app.repaint();
    }
}

/// One worker's tools in the renderer, made when first needed and again after a trap.
struct Bench {
    pack: Pack,
    shop: u64,
    /// Where the blocks lie that the renderer trapped on though they decode. Each trap costs a shop's memory, and the
    /// next would come to the same.
    given_up: Arc<Mutex<Vec<u64>>>,
}

impl Bench {
    fn make(&mut self, app: &dyn App, tile: &TileRef, order: &ffi::Order) -> Option<Sheet> {
        if lock(&self.given_up).contains(&tile.offset) {
            return None;
        }
        let block = app::fetch(app, tile)?;
        if self.shop == 0 {
            // SAFETY: a plain call on a live pack.
            self.shop = self.pack.with(|pack| unsafe { ffi::topo_shop_open(pack) });
        }
        let mut sheet = 0;
        // SAFETY: the order, the block and `sheet` outlive the call, and the shop is this thread's.
        let status = unsafe { ffi::topo_shop_prepare(self.shop, order, block.as_ptr(), block.len(), &mut sheet) };
        if status == ffi::DONE {
            return Some(Sheet(sheet));
        }
        log(Priority::Warn, &format!("{} was not prepared: {}", app::name(tile), ffi::why(status)));
        if status != ffi::BAD_BLOCK {
            self.shop = 0;
        }
        if status == ffi::BAD_BLOCK || self.pack.damaged(&block) {
            app.reject(tile, &block);
        } else {
            lock(&self.given_up).push(tile.offset);
        }
        None
    }
}

impl Drop for Bench {
    fn drop(&mut self) {
        // SAFETY: this thread's shop, or none.
        unsafe { ffi::topo_shop_close(self.shop) };
    }
}
