//! Tiles for the Pebble watch (`toporender/blood/app/watch_exports.blood`), drawn on the thread that asks. A kit is a
//! handle of the renderer's. After a trap, as after `close`, every call on it fails and none does harm.

use super::ffi::{self, Place};
use crate::{Priority, log};

/// Room for a tile's pixels, coded: several times the longest seen, of some 2 KB.
const MOST: usize = 16 << 10;

/// A kit for the pack that starts with `head`, or 0 if the watch cannot be drawn from it.
pub(crate) fn open(head: &[u8]) -> u64 {
    // SAFETY: the bytes outlive the call.
    unsafe { ffi::topo_watch_open(head.as_ptr(), head.len()) }
}

pub(crate) fn close(kit: u64) {
    // SAFETY: a plain call; the renderer knows which handles are its own.
    unsafe { ffi::topo_watch_close(kit) }
}

pub(crate) fn begin(kit: u64, level: u32) -> bool {
    // SAFETY: as for `close`.
    let status = unsafe { ffi::topo_watch_begin(kit, level) };
    said(status, || format!("level {level}"));
    status == ffi::DONE
}

/// The level 0 tiles whose blocks are still to be added before a tile can be drawn: column and row of each. None for a
/// kit that is gone too, whose `tile` then fails.
pub(crate) fn needs(kit: u64, x: u32, y: u32) -> Vec<[i32; 2]> {
    let mut places = [Place::default(); 16];
    // SAFETY: the array outlives the call, which fills at most its length.
    let count = unsafe { ffi::topo_watch_needs(kit, x, y, places.as_mut_ptr(), places.len()) } as usize;
    places.iter().take(count).map(|p| [p.x, p.y]).collect()
}

/// `ffi::DONE`, `ffi::BAD_BLOCK` for one that does not decode, or anything else, after which the kit may be gone.
pub(crate) fn add(kit: u64, x: i32, y: i32, block: &[u8]) -> i32 {
    // SAFETY: the bytes outlive the call.
    let status = unsafe { ffi::topo_watch_add(kit, x, y, block.as_ptr(), block.len()) };
    said(status, || format!("block 0/{x}/{y}"));
    status
}

/// A tile's pixels, coded. None if it still needs a block or the kit is gone.
pub(crate) fn tile(kit: u64, x: u32, y: u32) -> Option<Vec<u8>> {
    let mut code = vec![0; MOST];
    let mut length = 0;
    // SAFETY: the buffer and `length` outlive the call, which fills at most the buffer's length.
    let status = unsafe { ffi::topo_watch_tile(kit, x, y, code.as_mut_ptr(), code.len(), &mut length) };
    said(status, || format!("tile {x}/{y}"));
    code.truncate(length as usize);
    (status == ffi::DONE).then_some(code)
}

/// Log why a call did not say `DONE`.
fn said(status: i32, what: impl FnOnce() -> String) {
    if status != ffi::DONE {
        log(Priority::Warn, &format!("the watch's {}: {}", what(), ffi::why(status)));
    }
}
