//! Switches and timings for measuring the layer on a device, set with
//! `adb shell setprop debug.bushline.topo.<name> <value>` before the app starts.

use crate::layer::Drawn;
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
    /// Moving frames in which a cell on screen had nothing to show.
    pub blank_frames: u32,
    /// Of those, frames where the cell was waiting for tiles.
    pub blank_waiting: u32,
    pub redrawn: u32,
    /// The last frame's start, if the camera was moving then.
    pub last_moving: Option<Instant>,
}

/// A debug switch: an Android system property that reads 1.
pub(crate) fn property(name: &std::ffi::CStr) -> bool {
    number(name) == 1
}

/// A debug setting: an Android system property holding a small number (0 when unset).
#[cfg(target_os = "android")]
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

#[cfg(not(target_os = "android"))]
pub(crate) fn number(_name: &std::ffi::CStr) -> u32 {
    0
}

impl Timing {
    /// Count a frame that began at `t0` and spent `ms` drawing cells, and log a line once a second.
    pub fn frame(&mut self, t0: Instant, ms: f64, moving: bool, out: &Drawn) {
        self.frames += 1;
        self.cells += out.rendered;
        self.prepare_ms += ms;
        self.worst_prepare_ms = self.worst_prepare_ms.max(ms);
        if let Some(last) = self.last_moving.filter(|_| moving) {
            let gap = (t0 - last).as_secs_f64() * 1e3;
            self.moving_gaps += 1;
            self.long_gaps += (gap > 25.0) as u32;
            self.worst_gap_ms = self.worst_gap_ms.max(gap);
        }
        self.blank_frames += (moving && out.blank > 0) as u32;
        self.blank_waiting += (moving && out.blank > 0 && out.waiting) as u32;
        self.redrawn += out.redrawn;
        self.last_moving = moving.then_some(t0);
        let seconds = self.since.get_or_insert(t0).elapsed().as_secs_f64();
        if seconds < 1.0 {
            return;
        }
        crate::log(
            crate::Priority::Info,
            &format!(
                "frames {} in {:.2} s, cells {}, prepare mean {:.2} worst {:.2} ms, place worst {:.2} ms, tiles {} MB, cells {} MB, moving gaps {} long {} worst {:.1} ms, blank {} waiting {} missing {} redrawn {} gen {}",
                self.frames,
                seconds,
                self.cells,
                self.prepare_ms / self.frames as f64,
                self.worst_prepare_ms,
                self.worst_render_ms,
                out.tile_bytes >> 20,
                out.cell_bytes >> 20,
                self.moving_gaps,
                self.long_gaps,
                self.worst_gap_ms,
                self.blank_frames,
                self.blank_waiting,
                out.missing,
                self.redrawn,
                out.generations
            ),
        );
        *self = Timing { last_moving: self.last_moving, ..Timing::default() };
    }
}
