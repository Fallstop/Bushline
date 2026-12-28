//! The vector Topo layer of Bushline's Android app. MapLibre Native draws
//! with Vulkan and lets a custom layer record into its frame; this layer
//! has its renderer draw the map into cached cells on MapLibre's own device
//! and place those cells in MapLibre's render pass. The map and everything
//! MapLibre draws over it are one frame, on one surface.
//!
//! The renderer is `blood`, the library in `toporender/blood/app`, or `rust`,
//! wgpu and `topo-layer`, where Blood has no compiler for the processor
//! (feature `rust-renderer`).
//!
//! Kotlin side: `nz.bushline.app.topo.TopoNative`; C++ side:
//! `tooling/maplibre/topo_host.cpp` in the MapLibre fork.

mod app;
#[cfg(not(feature = "rust-renderer"))]
#[path = "blood/mod.rs"]
mod engine;
#[cfg(feature = "rust-renderer")]
#[path = "rust/mod.rs"]
mod engine;

mod debug;
#[cfg(feature = "harness")]
pub mod harness;
mod host;
mod jni_api;
mod layer;
mod net_api;
#[cfg(any(test, not(feature = "rust-renderer")))]
mod queue;
mod watch_api;

/// Write a line to logcat under the tag `BushlineTopo`.
#[cfg(target_os = "android")]
pub(crate) fn log(priority: Priority, text: &str) {
    unsafe extern "C" {
        fn __android_log_write(prio: libc::c_int, tag: *const libc::c_char, text: *const libc::c_char) -> libc::c_int;
    }
    if let Ok(text) = std::ffi::CString::new(text) {
        // SAFETY: both strings are NUL-terminated and outlive the call.
        unsafe { __android_log_write(priority as libc::c_int, c"BushlineTopo".as_ptr(), text.as_ptr()) };
    }
}

#[cfg(not(target_os = "android"))]
pub(crate) fn log(priority: Priority, text: &str) {
    eprintln!("BushlineTopo {priority:?}: {text}");
}

#[derive(Clone, Copy, Debug)]
pub(crate) enum Priority {
    Info = 4,
    Warn = 5,
    Error = 6,
}
