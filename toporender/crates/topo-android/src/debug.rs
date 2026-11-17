//! Switches and timings for measuring the layer on a device, set with
//! `adb shell setprop debug.bushline.topo.<name> <value>` before the app starts.

use std::time::Instant;

/// Frame timings gathered for `Settings::log`.
#[derive(Default)]
pub(crate) struct Timing {
    pub frames: u32,
    pub cells: u32,
    pub prepare_ms: f64,
    pub worst_prepare_ms: f64,
    pub worst_render_ms: f64,
    pub since: Option<Instant>,
    /// Gaps between consecutive frames of a moving camera: how many, how many over 25 ms, the longest.
    pub moving_gaps: u32,
    pub long_gaps: u32,
    pub worst_gap_ms: f64,
    /// The last frame's start, if the camera was moving then.
    pub last_moving: Option<Instant>,
}

/// A debug switch: an Android system property that reads 1.
pub(crate) fn property(name: &std::ffi::CStr) -> bool {
    number(name) == 1
}

/// A debug setting: an Android system property holding a small number (0 when unset).
pub(crate) fn number(name: &std::ffi::CStr) -> u32 {
    unsafe extern "C" {
        fn __system_property_get(name: *const libc::c_char, value: *mut libc::c_char) -> libc::c_int;
    }
    let mut value = [0 as libc::c_char; 92];
    // SAFETY: the buffer is PROP_VALUE_MAX bytes, as the call requires.
    let n = unsafe { __system_property_get(name.as_ptr(), value.as_mut_ptr()) };
    // `c_char` is signed on x86_64 and unsigned on arm64.
    #[allow(clippy::unnecessary_cast)]
    let text: String = value[..n.clamp(0, 91) as usize].iter().map(|c| *c as u8 as char).collect();
    text.trim().parse().unwrap_or(0)
}
