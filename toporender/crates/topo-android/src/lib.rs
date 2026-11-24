//! The vector Topo layer of Bushline's Android app. MapLibre Native draws
//! with Vulkan and lets a custom layer record into its frame; this layer
//! runs the wgpu renderer on MapLibre's own device, draws the map into
//! cached cells (`topo-layer`) and places those cells in MapLibre's render
//! pass. The map and everything MapLibre draws over it are one frame, on one
//! surface.
//!
//! Kotlin side: `nz.bushline.app.topo.TopoNative`; C++ side:
//! `tooling/maplibre/topo_host.cpp` in the MapLibre fork.
#![cfg(target_os = "android")]

mod adopt;
mod compositor;
mod debug;
mod host;
mod jni_api;
mod net_api;
mod pipelines;
mod render;
mod source;

use std::ffi::CString;

/// Write a line to logcat under the tag `BushlineTopo`.
pub(crate) fn log(priority: Priority, text: &str) {
    unsafe extern "C" {
        fn __android_log_write(prio: libc::c_int, tag: *const libc::c_char, text: *const libc::c_char) -> libc::c_int;
    }
    if let Ok(text) = CString::new(text) {
        // SAFETY: both strings are NUL-terminated and outlive the call.
        unsafe { __android_log_write(priority as libc::c_int, c"BushlineTopo".as_ptr(), text.as_ptr()) };
    }
}

#[derive(Clone, Copy)]
pub(crate) enum Priority {
    Info = 4,
    Warn = 5,
    Error = 6,
}
