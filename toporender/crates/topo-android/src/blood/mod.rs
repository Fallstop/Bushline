//! The Blood renderer (`toporender/blood/app`) on MapLibre's device. It
//! draws; the threads, and what passes between it and the app, are here.

mod crew;
mod ffi;
pub(crate) mod watch;

use crate::app::App;
use crate::host::{Device, FrameInfo};
use crate::layer::{Ask, Detail, Drawn, Look, PackInfo, Packs, Settings, lock};
use crate::{Priority, log};
use crew::{Crew, Spent};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

/// A map at rest looks for newly compiled pipelines at most this often.
const LOOK_EVERY: Duration = Duration::from_secs(30);

/// A pack's header, read. The renderer lends it to one thread at a time.
#[derive(Clone)]
pub(crate) struct Pack {
    handle: Arc<Mutex<PackHandle>>,
    /// The bytes it was read from, for `damaged`.
    head: Arc<[u8]>,
}

struct PackHandle(u64);

impl Drop for PackHandle {
    fn drop(&mut self) {
        // SAFETY: a handle of `topo_pack_open`, closed once.
        unsafe { ffi::topo_pack_close(self.0) };
    }
}

impl Pack {
    /// From the start of a pack's file.
    pub fn open(head: &[u8]) -> Result<Pack, String> {
        // SAFETY: the bytes outlive the call.
        let handle = unsafe { ffi::topo_pack_open(head.as_ptr(), head.len()) };
        if handle == 0 {
            return Err("the renderer cannot read it".into());
        }
        let length = topo_pack::header_len(head).unwrap_or(head.len()).min(head.len());
        Ok(Pack { handle: Arc::new(Mutex::new(PackHandle(handle))), head: head[..length].into() })
    }

    /// Whether a block that the renderer trapped on is to blame for that, as the plain decoder sees it.
    fn damaged(&self, block: &[u8]) -> bool {
        topo_pack::read_header(&self.head).is_ok_and(|header| header.tile(block).is_err())
    }

    fn with<R>(&self, f: impl FnOnce(u64) -> R) -> R {
        f(lock(&self.handle).0)
    }
}

pub(crate) struct Engine {
    handle: u64,
    /// MapLibre's.
    device: u64,
    /// Set by a trap, after which the handle is good for nothing.
    broken: bool,
    crew: Option<Crew>,
    looked: Option<Instant>,
    /// Set by a writer that could not write.
    unwritten: Arc<AtomicBool>,
}

impl Engine {
    /// # Safety
    /// The handles are of a live device, which outlives the engine.
    pub unsafe fn open(device: &Device, settings: &Settings) -> Result<Engine, String> {
        let dir = settings.cache_dir.as_ref().map(|d| d.to_string_lossy().into_owned()).unwrap_or_default();
        let mut status = 0;
        // SAFETY: the arguments outlive the call.
        let handle = unsafe { ffi::topo_engine_open(device, dir.as_ptr(), dir.len(), &mut status) };
        if handle == 0 {
            return Err(ffi::why(if status == ffi::DONE { 0 } else { status }));
        }
        let engine = Engine { handle, device: device.device, broken: false, crew: None, looked: None, unwritten: Arc::default() };
        log(Priority::Info, &format!("drawing on MapLibre's Vulkan device: {}", engine.about()));
        Ok(engine)
    }

    fn about(&self) -> String {
        let mut text = [0; 512];
        // SAFETY: the array outlives the call, which fills at most its length.
        let length = unsafe { ffi::topo_engine_about(self.handle, text.as_mut_ptr(), text.len()) };
        String::from_utf8_lossy(&text[..length.min(text.len())]).into_owned()
    }

    fn checked(&mut self, status: i32) -> Result<(), String> {
        if status == ffi::DONE {
            return Ok(());
        }
        self.broken |= status == 0;
        Err(ffi::why(status))
    }

    /// Start afresh with `packs`. This waits for the whole device, whose last frame may show the old cells:
    /// rare, as when a pack arrives.
    pub fn set_packs(&mut self, app: &Arc<dyn App>, packs: &Packs, look: &Look) -> Result<(), String> {
        self.crew = None;
        // An overview alone draws nothing.
        let [main, overview] = packs;
        let overview = overview.as_ref().filter(|_| main.is_some());
        let limit = |pack: Option<&PackInfo>| pack.map_or(f64::INFINITY, |p| p.max_upp);
        let options = ffi::Options {
            tile_bytes: look.tile_bytes,
            cell_bytes: look.cell_bytes,
            main_max_upp: limit(main.as_ref()),
            overview_max_upp: limit(overview),
            single_sample_upp: look.single_sample_upp,
            slice: look.slice,
            urgent: look.urgent,
            // One waiting behind each worker, so a worker never idles between frames.
            width: crew::hands()[0] as u32 * 2,
            ahead: look.ahead as u32,
            direct: look.direct as u32,
            reserved: 0,
        };
        let (first, second) = (main.as_ref().map(|p| lock(&p.pack.handle)), overview.map(|p| lock(&p.pack.handle)));
        let raw = |held: &Option<MutexGuard<'_, PackHandle>>| held.as_ref().map_or(0, |h| h.0);
        // SAFETY: the options outlive the call.
        let status = unsafe { ffi::topo_engine_set_packs(self.handle, raw(&first), raw(&second), &options) };
        drop((first, second));
        self.checked(status)?;
        if main.is_some() {
            self.crew = Some(Crew::new(app, packs));
        }
        Ok(())
    }

    /// Draw what a frame owes: nothing without a pack.
    pub fn frame(&mut self, frame: &FrameInfo, ask: Ask) -> Result<Option<Drawn>, String> {
        let Some(crew) = &self.crew else { return Ok(None) };
        for (order, sheet) in crew.finished() {
            // SAFETY: the order outlives the call, which takes the sheet.
            unsafe { ffi::topo_engine_deliver(self.handle, &order, sheet.map_or(0, |s| s.take())) };
        }
        let bit = |on: bool, bit: u32| if on { bit } else { 0 };
        let asks = bit(ask.moving, ffi::ASK_MOVING) | bit(ask.offline, ffi::ASK_OFFLINE) | bit(ask.retry, ffi::ASK_RETRY);
        let mut done = ffi::FrameDone::default();
        // SAFETY: the frame and `done` outlive the call.
        let status = unsafe { ffi::topo_engine_frame(self.handle, frame, asks, &mut done) };
        self.checked(status)?;
        self.send_orders();
        Ok(Some(Drawn {
            tile_bytes: done.tile_bytes,
            cell_bytes: done.cell_bytes,
            work: done.work,
            generations: done.generations,
            quads: done.quads,
            rendered: done.rendered,
            redrawn: done.redrawn,
            missing: done.missing,
            blank: done.blank,
            detail: match done.detail {
                0 => Detail::Normal,
                1 => Detail::Partial,
                2 => Detail::Missing,
                _ => Detail::Reduced,
            },
            waiting: done.waiting != 0,
            more: done.more != 0,
            overview: done.overview != 0,
            too_wide: done.too_wide != 0,
            short: done.short != 0,
        }))
    }

    fn send_orders(&self) {
        let Some(crew) = &self.crew else { return };
        let mut orders = [ffi::Order::default(); 8];
        loop {
            // SAFETY: the array outlives the call, which fills at most its length.
            let count = unsafe { ffi::topo_engine_orders(self.handle, orders.as_mut_ptr(), orders.len()) } as usize;
            orders[..count].iter().for_each(|order| crew.order(*order));
            if count < orders.len() {
                break;
            }
        }
        // SAFETY: a plain call; the handle it answers is owned by `Spent`.
        if let Some(spent) = Spent::new(unsafe { ffi::topo_engine_spent(self.handle) }) {
            crew.free(spent);
        }
    }

    /// False if there was no memory for it, and another frame may do better.
    ///
    /// # Safety
    /// The frame's command buffer is recording inside its render pass, on the engine's device.
    pub unsafe fn place(&mut self, frame: &FrameInfo) -> Result<bool, String> {
        // SAFETY: as above.
        let status = unsafe { ffi::topo_engine_place(self.handle, frame) };
        if status == ffi::OUT_OF_MEMORY { Ok(false) } else { self.checked(status).map(|()| true) }
    }

    /// Wait for the GPU.
    pub fn wait(&self) {
        // SAFETY: MapLibre's live device, on the thread that submits to it.
        unsafe { ffi::topo_device_rest(self.device) };
    }

    /// The map has come to rest: keep what has been compiled, if it is some time since that was looked at.
    pub fn rest(&mut self) {
        if self.looked.is_none_or(|t| t.elapsed() >= LOOK_EVERY) {
            self.keep();
        }
    }

    /// Have newly compiled pipelines written. They are read here, as the device must not be used on another thread
    /// once this one has let it go; only the file is written elsewhere.
    fn keep(&mut self) {
        static WRITING: Mutex<()> = Mutex::new(());
        self.looked = Some(Instant::now());
        // SAFETY: a plain call.
        let parcel = unsafe { ffi::topo_engine_compiled(self.handle, self.unwritten.swap(false, Ordering::Relaxed) as u32) };
        if parcel == 0 {
            return;
        }
        let unwritten = self.unwritten.clone();
        let spawned = std::thread::Builder::new().name("topo-pipelines".into()).spawn(move || {
            let _one = lock(&WRITING);
            // SAFETY: a handle of `topo_engine_compiled`, given back once.
            match unsafe { ffi::topo_compiled_write(parcel) } {
                ffi::DONE => log(Priority::Info, "compiled pipelines kept"),
                status => {
                    unwritten.store(true, Ordering::Relaxed);
                    log(Priority::Warn, &format!("compiled pipelines not kept: {}", ffi::why(status)));
                }
            }
        });
        if let Err(e) = spawned {
            log(Priority::Warn, &format!("compiled pipelines not kept: {e}"));
        }
    }

    /// # Safety
    /// The device is alive, and this is the thread that submits to it.
    pub unsafe fn close(mut self) {
        self.crew = None;
        if self.broken {
            // Its objects are lost to it and stay until the device goes, but none may still be in use then.
            self.wait();
            return;
        }
        // A short visit to Topo still keeps what it compiled.
        self.keep();
        // SAFETY: the engine is not used again.
        unsafe { ffi::topo_engine_close(self.handle) };
    }

    /// Its device has gone, and nothing can be freed on one: only the workers stop.
    pub fn abandon(self) {
        drop(self.crew);
    }

    /// Deliver a tile of a pack there is not, which the renderer takes for a bug of its own.
    #[cfg(feature = "harness")]
    pub fn sabotage(&self) {
        // SAFETY: the order outlives the call.
        unsafe { ffi::topo_engine_deliver(self.handle, &ffi::Order { pack: 9, ..Default::default() }, 0) };
    }
}
