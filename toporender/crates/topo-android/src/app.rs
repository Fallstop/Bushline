//! What the layer asks of the app. Any thread may ask.

use crate::layer::Detail;
use jni::objects::{GlobalRef, JByteArray, JValue};
use jni::{JNIEnv, JavaVM};

/// A tile and where its block lies in the pack the app knows as `source`.
#[derive(Clone, Copy, Debug)]
pub struct TileRef {
    pub source: i32,
    pub level: u8,
    pub x: i32,
    pub y: i32,
    pub offset: u64,
    pub len: u32,
}

pub trait App: Send + Sync {
    /// One tile's compressed block, from the app's cache or the network, or why not. Blocks.
    fn block(&self, tile: &TileRef) -> Result<Vec<u8>, String>;
    /// Only for a block that does not decode. It goes back whole, for an exact
    /// compare-and-remove in case a concurrent area download has repaired it.
    fn reject(&self, tile: &TileRef, block: &[u8]);
    /// Ask the app for another frame.
    fn repaint(&self);
    /// Changes only on settled views. Never cross JNI just to repeat a status.
    fn detail(&self, detail: Detail);
}

/// `nz.bushline.app.topo.TopoSink`.
pub(crate) struct JniApp {
    vm: JavaVM,
    object: GlobalRef,
}

impl JniApp {
    pub fn new(env: &JNIEnv, object: GlobalRef) -> jni::errors::Result<JniApp> {
        Ok(JniApp { vm: env.get_java_vm()?, object })
    }

    fn tile(tile: &TileRef) -> [JValue<'static, 'static>; 4] {
        [JValue::Int(tile.source), JValue::Int(tile.level as i32), JValue::Int(tile.x), JValue::Int(tile.y)]
    }

    fn call(&self, name: &str, signature: &str, args: &[JValue]) {
        let Ok(mut env) = self.vm.attach_current_thread_as_daemon() else { return };
        if env.call_method(&self.object, name, signature, args).is_err() {
            let _ = env.exception_clear();
        }
    }
}

impl App for JniApp {
    fn block(&self, tile: &TileRef) -> Result<Vec<u8>, String> {
        let mut env = self.vm.attach_current_thread_as_daemon().map_err(|e| e.to_string())?;
        let [source, level, x, y] = JniApp::tile(tile);
        let args = [source, level, x, y, JValue::Long(tile.offset as i64), JValue::Int(tile.len as i32)];
        let result = env.call_method(&self.object, "block", "(IIIIJI)[B", &args);
        if env.exception_check().unwrap_or(false) {
            let _ = env.exception_clear();
            return Err("the app failed to read it".into());
        }
        let array = JByteArray::from(result.and_then(|v| v.l()).map_err(|e| e.to_string())?);
        if array.is_null() {
            return Err("it is not available".into());
        }
        let bytes = env.convert_byte_array(&array).map_err(|e| e.to_string());
        let _ = env.delete_local_ref(array);
        bytes
    }

    fn reject(&self, tile: &TileRef, block: &[u8]) {
        let Ok(mut env) = self.vm.attach_current_thread_as_daemon() else { return };
        if let Ok(bytes) = env.byte_array_from_slice(block) {
            let [source, level, x, y] = JniApp::tile(tile);
            let _ = env.call_method(&self.object, "reject", "(IIII[B)V", &[source, level, x, y, JValue::Object(bytes.as_ref())]);
            let _ = env.delete_local_ref(bytes);
        }
        if env.exception_check().unwrap_or(false) {
            let _ = env.exception_clear();
        }
    }

    fn repaint(&self) {
        self.call("repaint", "()V", &[]);
    }

    fn detail(&self, detail: Detail) {
        self.call("detail", "(I)V", &[JValue::Int(detail as i32)]);
    }
}

/// The tile's whole block, as a worker needs it. Logs why there is none.
pub(crate) fn fetch(app: &dyn App, tile: &TileRef) -> Option<Vec<u8>> {
    let why = match app.block(tile) {
        Ok(block) if block.len() == tile.len as usize => return Some(block),
        Ok(_) => "it has the wrong length".to_string(),
        Err(why) => why,
    };
    crate::log(crate::Priority::Warn, &format!("no {}: {why}", name(tile)));
    None
}

pub(crate) fn name(tile: &TileRef) -> String {
    format!("tile {}/{}/{} of pack {}", tile.level, tile.x, tile.y, tile.source)
}

/// A worker thread for tiles. It runs below the render and UI threads: a tile
/// arriving late costs less than a dropped frame.
pub(crate) fn worker(source: i32, number: usize, work: impl FnOnce() + Send + 'static) {
    let spawned = std::thread::Builder::new().name(format!("topo-tile-{source}-{number}")).spawn(move || {
        // SAFETY: adjusts only the calling thread's priority.
        unsafe { libc::setpriority(libc::PRIO_PROCESS, 0, 10) };
        work();
    });
    if let Err(e) = spawned {
        crate::log(crate::Priority::Error, &format!("tile worker not started: {e}"));
    }
}
