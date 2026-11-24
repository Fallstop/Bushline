//! `nz.bushline.app.topo.NetNative`: the walking network (`topo-net`). The
//! app owns the bytes; this side only decodes tiles and searches.

use jni::JNIEnv;
use jni::objects::{JByteArray, JClass};
use jni::sys::{jboolean, jbyteArray, jdouble, jint, jlong};
use std::sync::Mutex;
use topo_net::Session;

/// The session behind a handle from `open`, locked for one call.
fn with<T>(handle: jlong, f: impl FnOnce(&mut Session) -> T) -> Option<T> {
    if handle == 0 {
        return None;
    }
    // SAFETY: a handle is the `Mutex<Session>` leaked by `open`; the app passes none after `close`.
    let session = unsafe { &*(handle as *const Mutex<Session>) };
    Some(f(&mut session.lock().unwrap_or_else(std::sync::PoisonError::into_inner)))
}

/// A network from the start of its file (at least the header). Returns a handle, or 0.
#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_NetNative_open<'l>(env: JNIEnv<'l>, _class: JClass<'l>, head: JByteArray<'l>) -> jlong {
    let Ok(bytes) = env.convert_byte_array(&head) else { return 0 };
    match Session::open(&bytes) {
        Ok(s) => Box::into_raw(Box::new(Mutex::new(s))) as jlong,
        Err(e) => {
            crate::log(crate::Priority::Error, &format!("not a network header: {e:#}"));
            0
        }
    }
}

/// Starts a search between two points in degrees, replacing any in progress.
#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_NetNative_begin<'l>(
    _env: JNIEnv<'l>,
    _class: JClass<'l>,
    handle: jlong,
    from_lat: jdouble,
    from_lon: jdouble,
    to_lat: jdouble,
    to_lon: jdouble,
) {
    with(handle, |s| s.begin((from_lon, from_lat), (to_lon, to_lat)));
}

/// Gives the search a tile's block. False if it does not decode.
#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_NetNative_insert<'l>(
    env: JNIEnv<'l>,
    _class: JClass<'l>,
    handle: jlong,
    tile: jint,
    block: JByteArray<'l>,
) -> jboolean {
    let Ok(bytes) = env.convert_byte_array(&block) else { return 0 };
    let done = with(handle, |s| s.insert(tile.max(0) as u32, &bytes));
    match done {
        Some(Ok(())) => 1,
        Some(Err(e)) => {
            crate::log(crate::Priority::Warn, &format!("network tile {tile}: {e:#}"));
            0
        }
        None => 0,
    }
}

/// Runs the search as far as it can go: the tiles it needs next, or the
/// finished route (`topo_net::Session::step`). Null without a search.
#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_NetNative_step<'l>(env: JNIEnv<'l>, _class: JClass<'l>, handle: jlong) -> jbyteArray {
    let Some(Some(bytes)) = with(handle, Session::step) else { return std::ptr::null_mut() };
    env.byte_array_from_slice(&bytes).map_or(std::ptr::null_mut(), JByteArray::into_raw)
}

/// The nearest place on the network within `within` metres of a point: the
/// tiles needed first, or the answer (`topo_net::Session::snap`).
#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_NetNative_snap<'l>(
    env: JNIEnv<'l>,
    _class: JClass<'l>,
    handle: jlong,
    lat: jdouble,
    lon: jdouble,
    within: jdouble,
) -> jbyteArray {
    let Some(bytes) = with(handle, |s| s.snap((lon, lat), within)) else { return std::ptr::null_mut() };
    env.byte_array_from_slice(&bytes).map_or(std::ptr::null_mut(), JByteArray::into_raw)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_NetNative_close<'l>(_env: JNIEnv<'l>, _class: JClass<'l>, handle: jlong) {
    if handle != 0 {
        // SAFETY: the box `open` leaked, released exactly once.
        drop(unsafe { Box::from_raw(handle as *mut Mutex<Session>) });
    }
}
