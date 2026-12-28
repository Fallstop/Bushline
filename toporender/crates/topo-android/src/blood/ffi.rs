//! The C interface of `toporender/blood/app`: `wire.blood` and the exports
//! beside it. Keep the structs in step.
//!
//! A call that traps comes back with 0 or nothing done, and its engine or
//! shop is gone: later calls on the handle do nothing, and what it held is
//! never freed.

use crate::host::{Device, FrameInfo};
use std::ffi::{CStr, c_char};

#[repr(C)]
pub(super) struct Options {
    pub tile_bytes: u64,
    pub cell_bytes: u64,
    pub main_max_upp: f64,
    pub overview_max_upp: f64,
    pub single_sample_upp: f64,
    pub slice: u64,
    pub urgent: u64,
    pub width: u32,
    pub ahead: u32,
    pub direct: u32,
    pub reserved: u32,
}

#[repr(C)]
#[derive(Default)]
pub(super) struct FrameDone {
    pub tile_bytes: u64,
    pub cell_bytes: u64,
    pub work: u64,
    pub generations: u64,
    pub quads: u32,
    pub rendered: u32,
    pub redrawn: u32,
    pub missing: u32,
    pub blank: u32,
    pub detail: u32,
    pub waiting: u32,
    pub more: u32,
    pub overview: u32,
    pub too_wide: u32,
    pub short: u32,
    pub reserved: u32,
}

#[repr(C)]
#[derive(Clone, Copy, Debug, Default)]
pub(super) struct Order {
    pub offset: u64,
    pub pack: u32,
    pub level: u32,
    pub x: i32,
    pub y: i32,
    pub len: u32,
    pub reserved: u32,
}

/// A level 0 tile of a Topo50 pack: `watch.Place`.
#[repr(C)]
#[derive(Clone, Copy, Default)]
pub(super) struct Place {
    pub x: i32,
    pub y: i32,
}

// As `wire_tests.blood` has them.
const _: () = assert!(size_of::<Device>() == 32 && size_of::<FrameInfo>() == 184 && size_of::<Options>() == 72);
const _: () = assert!(size_of::<FrameDone>() == 80 && size_of::<Order>() == 32);

pub(super) const DONE: i32 = 1;
pub(super) const OUT_OF_MEMORY: i32 = 3;
pub(super) const BAD_BLOCK: i32 = 6;
pub(super) const BAD_CALL: i32 = 8;
pub(super) const MISSING: i32 = 9;

pub(super) const ASK_MOVING: u32 = 1;
pub(super) const ASK_OFFLINE: u32 = 2;
pub(super) const ASK_RETRY: u32 = 4;

unsafe extern "C" {
    pub(super) fn topo_engine_open(device: *const Device, dir: *const u8, dir_len: usize, status: *mut i32) -> u64;
    pub(super) fn topo_engine_close(engine: u64);
    pub(super) fn topo_engine_set_packs(engine: u64, main: u64, overview: u64, options: *const Options) -> i32;
    pub(super) fn topo_engine_frame(engine: u64, frame: *const FrameInfo, asks: u32, done: *mut FrameDone) -> i32;
    pub(super) fn topo_engine_place(engine: u64, frame: *const FrameInfo) -> i32;
    pub(super) fn topo_engine_orders(engine: u64, out: *mut Order, len: usize) -> u64;
    pub(super) fn topo_engine_deliver(engine: u64, order: *const Order, sheet: u64);
    pub(super) fn topo_engine_spent(engine: u64) -> u64;
    pub(super) fn topo_engine_about(engine: u64, out: *mut u8, len: usize) -> usize;
    pub(super) fn topo_engine_compiled(engine: u64, again: u32) -> u64;
    pub(super) fn topo_device_rest(device: u64);
    pub(super) fn topo_crew_size() -> u32;
    pub(super) fn topo_pack_open(head: *const u8, len: usize) -> u64;
    pub(super) fn topo_pack_close(pack: u64);
    pub(super) fn topo_shop_open(pack: u64) -> u64;
    pub(super) fn topo_shop_close(shop: u64);
    pub(super) fn topo_shop_prepare(shop: u64, order: *const Order, block: *const u8, len: usize, sheet: *mut u64) -> i32;
    pub(super) fn topo_sheet_free(sheet: u64);
    pub(super) fn topo_spent_free(spent: u64);
    pub(super) fn topo_compiled_write(parcel: u64) -> i32;
    pub(super) fn topo_watch_open(head: *const u8, len: usize) -> u64;
    pub(super) fn topo_watch_close(kit: u64);
    pub(super) fn topo_watch_begin(kit: u64, level: u32) -> i32;
    pub(super) fn topo_watch_needs(kit: u64, x: u32, y: u32, out: *mut Place, len: usize) -> u64;
    pub(super) fn topo_watch_add(kit: u64, x: i32, y: i32, block: *const u8, len: usize) -> i32;
    pub(super) fn topo_watch_tile(kit: u64, x: u32, y: u32, coded: *mut u8, len: usize, length: *mut u32) -> i32;
    fn blood_cdylib_last_trap() -> i32;
    fn blood_last_trap_msg() -> *const c_char;
}

/// Why the call this thread has just made did not say `DONE`.
pub(super) fn why(status: i32) -> String {
    match status {
        0 => trap(),
        2 => "the GPU is not usable by the renderer".into(),
        OUT_OF_MEMORY => "out of memory".into(),
        4 => "the GPU device was lost".into(),
        5 => "something drawn is gone".into(),
        BAD_BLOCK => "its block does not decode".into(),
        7 => "the file could not be written".into(),
        BAD_CALL => "there is no such thing".into(),
        MISSING => "it lacks blocks".into(),
        code => format!("Vulkan refused with {code}"),
    }
}

fn trap() -> String {
    // SAFETY: both read this thread's record of its last call; the message is NUL-terminated or null, and copied at once.
    unsafe {
        let text = blood_last_trap_msg();
        if blood_cdylib_last_trap() == 0 || text.is_null() {
            return "the renderer is gone".into();
        }
        CStr::from_ptr(text).to_string_lossy().into_owned()
    }
}
