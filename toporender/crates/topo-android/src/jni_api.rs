//! `nz.bushline.app.topo.TopoNative`.

use crate::host;
use crate::render::{Settings, Shared};
use crate::source::Sink;
use jni::JNIEnv;
use jni::objects::{JByteArray, JClass, JObject, JString};
use jni::sys::{jboolean, jdouble, jdoubleArray, jfloat, jint, jlong, jlongArray};
use std::sync::Arc;
use std::sync::atomic::Ordering;

/// The layer behind a handle from `create`, borrowed for one call.
fn shared(handle: jlong) -> Option<Arc<Shared>> {
    if handle == 0 {
        return None;
    }
    // SAFETY: a handle is the `Arc<Shared>` leaked by `create`; the app passes none after `destroy`.
    unsafe {
        Arc::increment_strong_count(handle as *const Shared);
        Some(Arc::from_raw(handle as *const Shared))
    }
}

/// A layer: `sink` is the app's `TopoSink`, the budgets GPU bytes for tiles
/// (per pack) and for drawn cells, `cache_dir` a directory for compiled
/// pipelines (null for none). Returns a handle, or 0.
#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_TopoNative_create<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    sink: JObject<'l>,
    tile_bytes: jlong,
    cell_bytes: jlong,
    density: jfloat,
    sdk: jint,
    cache_dir: JString<'l>,
) -> jlong {
    // `debug.bushline.topo.nopipelines`: compile every pipeline at each launch, as before they were kept.
    let keep = !cache_dir.is_null() && !crate::debug::property(c"debug.bushline.topo.nopipelines");
    let cache_dir = if keep { env.get_string(&cache_dir).ok().map(|s| std::path::PathBuf::from(String::from(s))) } else { None };
    let made = env.new_global_ref(sink).and_then(|object| Sink::new(&env, object));
    let Ok(sink) = made else { return 0 };
    let settings = Settings {
        tile_bytes: tile_bytes.max(0) as usize,
        cell_bytes: cell_bytes.max(0) as usize,
        density,
        sdk: sdk.max(0) as u32,
        direct: crate::debug::property(c"debug.bushline.topo.direct"),
        log: crate::debug::property(c"debug.bushline.topo.log"),
        gpu_time: crate::debug::property(c"debug.bushline.topo.gpu"),
    };
    Arc::into_raw(Arc::new(Shared::new(sink, settings, cache_dir))) as jlong
}

/// A host for one MapLibre `CustomLayer`, which owns it; 0 if MapLibre cannot take one.
#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_TopoNative_newHost<'l>(_env: JNIEnv<'l>, _class: JClass<'l>, handle: jlong) -> jlong {
    shared(handle).map_or(0, |s| host::new_host(s) as jlong)
}

/// Set pack `slot` (0 the main pack, 1 the overview) from the start of its
/// file (at least its header), or clear it with null. `max_upp` is the
/// widest view it draws, ground metres per pixel (0: no limit). False if the
/// bytes are not a pack header.
#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_TopoNative_setPack<'l>(
    env: JNIEnv<'l>,
    _class: JClass<'l>,
    handle: jlong,
    slot: jint,
    head: JByteArray<'l>,
    max_upp: jdouble,
) -> jboolean {
    let Some(shared) = shared(handle) else { return 0 };
    if !(0..2).contains(&slot) {
        return 0;
    }
    if head.is_null() {
        shared.set_pack(slot as usize, None);
        return 1;
    }
    let Ok(bytes) = env.convert_byte_array(&head) else { return 0 };
    match topo_pack::read_header(&bytes) {
        Ok(header) => {
            shared.set_pack(slot as usize, Some((Arc::new(header), if max_upp > 0.0 { max_upp } else { f64::INFINITY })));
            1
        }
        Err(e) => {
            crate::log(crate::Priority::Error, &format!("not a pack header: {e:#}"));
            0
        }
    }
}

/// Whether the camera is still changing (a gesture or animation is running).
#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_TopoNative_setMoving<'l>(_env: JNIEnv<'l>, _class: JClass<'l>, handle: jlong, moving: jboolean) {
    if let Some(shared) = shared(handle) {
        shared.moving.store(moving != 0, Ordering::Relaxed);
    }
}

/// Ask again for tiles that could not be read.
#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_TopoNative_retry<'l>(_env: JNIEnv<'l>, _class: JClass<'l>, handle: jlong) {
    if let Some(shared) = shared(handle) {
        shared.retry();
    }
}

/// Frames drawn, cells drawn, the last frame's milliseconds drawing cells and
/// the worst since the last call, cells on screen, tiles the view lacks, GPU
/// bytes in tiles and in cells, then flags: the overview pack is on show, the
/// view is too wide to draw, the layer has failed.
#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_TopoNative_stats<'l>(env: JNIEnv<'l>, _class: JClass<'l>, handle: jlong) -> jdoubleArray {
    let null = std::ptr::null_mut();
    let Some(shared) = shared(handle) else { return null };
    let s = {
        let mut stats = shared.stats.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
        let copy = *stats;
        stats.worst_prepare_ms = 0.0;
        copy
    };
    let flag = |b: bool| if b { 1.0 } else { 0.0 };
    let values = [
        s.frames as f64,
        s.cells as f64,
        s.prepare_ms,
        s.worst_prepare_ms,
        s.quads as f64,
        s.missing as f64,
        s.tile_bytes as f64,
        s.cell_bytes as f64,
        flag(s.overview),
        flag(s.too_wide),
        flag(s.failed),
    ];
    let Ok(array) = env.new_double_array(values.len() as i32) else { return null };
    if env.set_double_array_region(&array, 0, &values).is_err() {
        return null;
    }
    array.into_raw()
}

/// Release the app's hold on the layer; hosts MapLibre still owns keep it alive until they go.
#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_TopoNative_destroy<'l>(_env: JNIEnv<'l>, _class: JClass<'l>, handle: jlong) {
    if handle != 0 {
        // SAFETY: the reference `create` leaked, released exactly once.
        drop(unsafe { Arc::from_raw(handle as *const Shared) });
    }
}

/// Whether `debug.bushline.topo.log` asks for timings in logcat.
#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_TopoNative_logging<'l>(_env: JNIEnv<'l>, _class: JClass<'l>) -> jboolean {
    crate::debug::property(c"debug.bushline.topo.log") as jboolean
}

/// The tiles of a pack (from the start of its file, as for `setPack`) that
/// touch the box `west`..`east`, `south`..`north` (degrees), on every level:
/// five numbers each, level, column, row, byte offset and byte length. For
/// keeping an area for offline use. Null if the bytes are not a pack header.
#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_TopoNative_tilesIn<'l>(
    env: JNIEnv<'l>,
    _class: JClass<'l>,
    head: JByteArray<'l>,
    west: jdouble,
    south: jdouble,
    east: jdouble,
    north: jdouble,
) -> jlongArray {
    let null = std::ptr::null_mut();
    let Ok(bytes) = env.convert_byte_array(&head) else { return null };
    let Ok(header) = topo_pack::read_header(&bytes) else { return null };
    // The box's outline in the pack's projection: its edges curve there, so sample along them.
    let mut b = topo_core::geom::BBox::EMPTY;
    for i in 0..=8 {
        let t = i as f64 / 8.0;
        let (lon, lat) = (west + t * (east - west), south + t * (north - south));
        for (x, y) in [(lon, south), (lon, north), (west, lat), (east, lat)] {
            let p = topo_core::proj::to_nztm(x, y);
            b = b.union(topo_core::geom::BBox::new(p.x, p.y, p.x, p.y));
        }
    }
    let mut out: Vec<i64> = Vec::new();
    for e in &header.tiles {
        let t = header.grid.at(e.level).bbox(e.tx, e.ty);
        if t.min_x < b.max_x && t.max_x > b.min_x && t.min_y < b.max_y && t.max_y > b.min_y {
            out.extend([e.level as i64, e.tx as i64, e.ty as i64, e.offset as i64, e.len as i64]);
        }
    }
    let Ok(array) = env.new_long_array(out.len() as i32) else { return null };
    if env.set_long_array_region(&array, 0, &out).is_err() {
        return null;
    }
    array.into_raw()
}
