//! The C interface to `tooling/maplibre/topo_host.cpp`, which turns these
//! callbacks into a MapLibre custom layer host. Keep the structs in step with it.

use crate::layer::Shared;
use std::ffi::c_void;
use std::sync::Arc;

#[repr(C)]
pub struct Device {
    pub instance: u64,
    pub physical_device: u64,
    pub device: u64,
    pub queue_family: u32,
    pub api_version: u32,
}

#[repr(C)]
pub struct FrameInfo {
    /// MapLibre's projection matrix, column-major: world pixels to clip space.
    pub projection: [f64; 16],
    /// The map's size in MapLibre's density-independent pixels.
    pub width: f64,
    pub height: f64,
    pub zoom: f64,
    /// The framebuffer as Vulkan sees it: already turned when `prerotation` is not 0.
    pub framebuffer_width: u32,
    pub framebuffer_height: u32,
    pub prerotation: f32,
    pub reserved: u32,
    pub command_buffer: u64,
    pub render_pass: u64,
}

#[repr(C)]
pub struct Host {
    pub user: *mut c_void,
    pub initialize: extern "C" fn(*mut c_void, *const Device),
    pub prepare: extern "C" fn(*mut c_void, *const FrameInfo),
    pub render: extern "C" fn(*mut c_void, *const FrameInfo),
    pub context_lost: extern "C" fn(*mut c_void),
    pub deinitialize: extern "C" fn(*mut c_void),
    pub destroy: extern "C" fn(*mut c_void),
}

/// Run a callback on the layer `user` points at, turning a panic into a
/// logged, permanent stop: unwinding into MapLibre's C++ would abort the app.
fn with(user: *mut c_void, what: &str, f: impl FnOnce(&Shared)) {
    // SAFETY: `user` is the `Arc<Shared>` leaked by `new_host`, alive until `destroy`.
    let shared = unsafe { &*(user as *const Shared) };
    if std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| f(shared))).is_err() {
        shared.fail(&format!("panicked in {what}"));
    }
}

extern "C" fn initialize(user: *mut c_void, device: *const Device) {
    // SAFETY: MapLibre passes a valid struct for the duration of the call.
    with(user, "initialize", |s| s.initialize(unsafe { &*device }));
}

extern "C" fn prepare(user: *mut c_void, frame: *const FrameInfo) {
    // SAFETY: as for `initialize`.
    with(user, "prepare", |s| s.prepare(unsafe { &*frame }));
}

extern "C" fn render(user: *mut c_void, frame: *const FrameInfo) {
    // SAFETY: as for `initialize`.
    with(user, "render", |s| s.render(unsafe { &*frame }));
}

extern "C" fn context_lost(user: *mut c_void) {
    with(user, "context_lost", |s| s.release(true));
}

extern "C" fn deinitialize(user: *mut c_void) {
    with(user, "deinitialize", |s| s.release(false));
}

extern "C" fn destroy(user: *mut c_void) {
    // SAFETY: the reference `new_host` leaked, returned exactly once.
    drop(unsafe { Arc::from_raw(user as *const Shared) });
}

/// The callbacks of a host over `shared`, which stays until its `destroy`.
pub(crate) fn callbacks(shared: Arc<Shared>) -> Host {
    Host { user: Arc::into_raw(shared) as *mut c_void, initialize, prepare, render, context_lost, deinitialize, destroy }
}

/// A `mln::style::CustomLayerHost*` for MapLibre's `CustomLayer`, which
/// takes ownership of it; null when MapLibre is not Bushline's build.
pub(crate) fn new_host(shared: Arc<Shared>) -> *mut c_void {
    type Factory = unsafe extern "C" fn(*const Host) -> *mut c_void;
    // SAFETY: MapLibre's library is already loaded; the symbol, when present, has this signature.
    let factory: Option<Factory> = unsafe {
        let library = libc::dlopen(c"libmaplibre.so".as_ptr(), libc::RTLD_NOW | libc::RTLD_NOLOAD);
        if library.is_null() {
            None
        } else {
            let symbol = libc::dlsym(library, c"bushline_topo_host_new".as_ptr());
            (!symbol.is_null()).then(|| std::mem::transmute::<*mut c_void, Factory>(symbol))
        }
    };
    let Some(factory) = factory else {
        crate::log(crate::Priority::Error, "this MapLibre build has no vector Topo host");
        return std::ptr::null_mut();
    };
    // SAFETY: the factory copies the struct.
    unsafe { factory(&callbacks(shared)) }
}
