//! `nz.bushline.app.topo.WatchNative`: tiles for the Pebble watch, drawn from Topo50 packs. The app owns the bytes and
//! the thread, and opens another kit when one is gone.

use crate::engine::watch;
use jni::JNIEnv;
use jni::objects::{JByteArray, JClass};
use jni::sys::{jboolean, jbyteArray, jint, jintArray, jlong};

/// A kit for the pack that starts with `head` (at least its header). 0 if the watch cannot be drawn from it.
#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_WatchNative_openKit<'l>(env: JNIEnv<'l>, _class: JClass<'l>, head: JByteArray<'l>) -> jlong {
    env.convert_byte_array(&head).map_or(0, |bytes| watch::open(&bytes) as jlong)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_WatchNative_close<'l>(_env: JNIEnv<'l>, _class: JClass<'l>, kit: jlong) {
    watch::close(kit as u64);
}

/// Goes on at level 0, 1 or 2: 4, 8 or 16 m to the pixel.
#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_WatchNative_begin<'l>(_env: JNIEnv<'l>, _class: JClass<'l>, kit: jlong, level: jint) -> jboolean {
    watch::begin(kit as u64, level as u32) as jboolean
}

/// Column and row of each level 0 tile of the pack whose block is to be added before the watch's tile can be drawn. Null
/// if there is no memory for them.
#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_WatchNative_needs<'l>(env: JNIEnv<'l>, _class: JClass<'l>, kit: jlong, x: jint, y: jint) -> jintArray {
    let null = std::ptr::null_mut();
    let places = watch::needs(kit as u64, x as u32, y as u32);
    let Ok(array) = env.new_int_array(2 * places.len() as i32) else { return null };
    if env.set_int_array_region(&array, 0, places.as_flattened()).is_err() {
        return null;
    }
    array.into_raw()
}

/// Gives the kit a block: 1 if it took it, 6 if the block does not decode, and anything else if the kit is of no more use.
#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_WatchNative_add<'l>(
    env: JNIEnv<'l>,
    _class: JClass<'l>,
    kit: jlong,
    tx: jint,
    ty: jint,
    block: JByteArray<'l>,
) -> jint {
    env.convert_byte_array(&block).map_or(0, |bytes| watch::add(kit as u64, tx, ty, &bytes))
}

/// The pixels of the watch's tile, coded: empty for plain paper. Null if it could not be drawn, and then the kit is of no
/// more use.
#[unsafe(no_mangle)]
pub extern "system" fn Java_nz_bushline_app_topo_WatchNative_tile<'l>(env: JNIEnv<'l>, _class: JClass<'l>, kit: jlong, x: jint, y: jint) -> jbyteArray {
    let code = watch::tile(kit as u64, x as u32, y as u32);
    code.and_then(|code| env.byte_array_from_slice(&code).ok()).map_or(std::ptr::null_mut(), JByteArray::into_raw)
}
