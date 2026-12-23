//! The threads that fetch tiles through the app and have the renderer
//! prepare them.

use super::{Pack, ffi};
use crate::app::{self, App, TileRef};
use crate::layer::{Packs, lock};
use crate::queue::{Next, Queue};
use crate::{Priority, log};
use std::sync::{Arc, Mutex, OnceLock, mpsc};
use std::time::Duration;

/// After this long without a tile a worker gives back the tens of megabytes it works in. The next tile then takes it a
/// little longer.
const REST: Duration = Duration::from_secs(10);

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
    jobs: Vec<Arc<Queue<Job>>>,
    finished: mpsc::Receiver<Finished>,
}

impl Drop for Crew {
    fn drop(&mut self) {
        self.jobs.iter().for_each(|jobs| jobs.close());
    }
}

impl Crew {
    pub fn new(app: &Arc<dyn App>, packs: &Packs) -> Crew {
        let (done, finished) = mpsc::channel();
        let mut jobs = Vec::new();
        for (info, workers) in packs.iter().zip(hands()).filter_map(|(p, w)| Some((p.as_ref()?, w))) {
            let queue = Arc::new(Queue::new());
            jobs.push(queue.clone());
            let given_up = Arc::new(Mutex::new(Vec::new()));
            for number in 0..workers {
                let (app, done, queue, source) = (app.clone(), done.clone(), queue.clone(), info.source);
                let bench = Bench { pack: info.pack.clone(), shop: 0, given_up: given_up.clone() };
                app::worker(source, number, move || work(&*app, source, bench, &queue, &done));
            }
        }
        Crew { jobs, finished }
    }

    pub fn finished(&self) -> impl Iterator<Item = Finished> + '_ {
        self.finished.try_iter()
    }

    pub fn order(&self, order: ffi::Order) {
        self.jobs[order.pack as usize].push(Job::Prepare(order));
    }

    pub fn free(&self, spent: Spent) {
        self.jobs[0].push(Job::Free(spent));
    }
}

fn work(app: &dyn App, source: i32, mut bench: Bench, jobs: &Queue<Job>, done: &mpsc::Sender<Finished>) {
    loop {
        let order = match jobs.next((bench.shop != 0).then_some(REST)) {
            Next::Closed => return,
            Next::Idle => {
                bench.close();
                continue;
            }
            Next::Job(Job::Prepare(order)) => order,
            Next::Job(Job::Free(spent)) => {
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

    fn close(&mut self) {
        // SAFETY: this thread's shop, or none, and not used again.
        unsafe { ffi::topo_shop_close(std::mem::take(&mut self.shop)) };
    }
}

impl Drop for Bench {
    fn drop(&mut self) {
        self.close();
    }
}
