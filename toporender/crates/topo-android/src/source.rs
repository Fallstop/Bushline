//! Tiles fetched through the app (its disk cache, offline areas and HTTP
//! client) and prepared on worker threads.

use jni::objects::{GlobalRef, JByteArray, JValue};
use jni::{JNIEnv, JavaVM};
use std::sync::{Arc, Mutex, mpsc};
use topo_pack::{Entry, Header};
use topo_view::{Key, PendingTiles, Prepared, TileSource};

type Completed = (Key, anyhow::Result<Prepared>);

/// The app's side of the layer: `nz.bushline.app.topo.TopoSink`.
#[derive(Clone)]
pub(crate) struct Sink {
    vm: Arc<JavaVM>,
    object: GlobalRef,
}

impl Sink {
    pub fn new(env: &JNIEnv, object: GlobalRef) -> jni::errors::Result<Sink> {
        Ok(Sink { vm: Arc::new(env.get_java_vm()?), object })
    }

    /// Ask the app for another frame; safe from any thread.
    pub fn repaint(&self) {
        let Ok(mut env) = self.vm.attach_current_thread_as_daemon() else { return };
        if env.call_method(&self.object, "repaint", "()V", &[]).is_err() {
            let _ = env.exception_clear();
        }
    }

    /// Changes only on settled views. Never cross JNI just to repeat a status.
    pub fn detail(&self, detail: topo_view::Detail) {
        let Ok(mut env) = self.vm.attach_current_thread_as_daemon() else { return };
        if env.call_method(&self.object, "detail", "(I)V", &[JValue::Int(detail as i32)]).is_err() {
            let _ = env.exception_clear();
        }
    }

    /// Only on a decode failure. Return the failed value for an exact
    /// compare-and-remove in case a concurrent area download has repaired it.
    fn reject(&self, env: &mut JNIEnv, source: i32, key: Key, block: &[u8]) {
        if let Ok(bytes) = env.byte_array_from_slice(block) {
            let args = [JValue::Int(source), JValue::Int(key.0 as i32), JValue::Int(key.1), JValue::Int(key.2), JValue::Object(bytes.as_ref())];
            let _ = env.call_method(&self.object, "reject", "(IIII[B)V", &args);
            let _ = env.delete_local_ref(bytes);
        }
        if env.exception_check().unwrap_or(false) {
            let _ = env.exception_clear();
        }
    }

    /// One tile's compressed block, from the app's cache or the network. Blocks.
    fn block(&self, env: &mut JNIEnv, source: i32, key: Key, entry: &Entry) -> anyhow::Result<Vec<u8>> {
        let args = [
            JValue::Int(source),
            JValue::Int(key.0 as i32),
            JValue::Int(key.1),
            JValue::Int(key.2),
            JValue::Long(entry.offset as i64),
            JValue::Int(entry.len as i32),
        ];
        let result = env.call_method(&self.object, "block", "(IIIIJI)[B", &args);
        if env.exception_check().unwrap_or(false) {
            let _ = env.exception_clear();
            anyhow::bail!("the app failed to read tile {key:?}");
        }
        let array = JByteArray::from(result?.l()?);
        anyhow::ensure!(!array.is_null(), "tile {key:?} is not available");
        let bytes = env.convert_byte_array(&array)?;
        let _ = env.delete_local_ref(array);
        anyhow::ensure!(bytes.len() == entry.len as usize, "tile {key:?} has the wrong length");
        Ok(bytes)
    }
}

pub(crate) struct JniSource {
    requests: mpsc::Sender<(Key, Entry)>,
    results: mpsc::Receiver<Completed>,
    pending: PendingTiles,
    workers: usize,
    /// Cleared when the source goes, so its workers fetch nothing more for it.
    alive: Arc<std::sync::atomic::AtomicBool>,
}

impl Drop for JniSource {
    fn drop(&mut self) {
        self.alive.store(false, std::sync::atomic::Ordering::Relaxed);
    }
}

impl JniSource {
    /// `source` names the pack to the app; `workers` threads fetch and prepare its tiles.
    pub fn new(sink: &Sink, source: i32, header: Arc<Header>, workers: usize) -> JniSource {
        let (requests, rx) = mpsc::channel::<(Key, Entry)>();
        let rx = Arc::new(Mutex::new(rx));
        let (tx, results) = mpsc::channel();
        let alive = Arc::new(std::sync::atomic::AtomicBool::new(true));
        for i in 0..workers {
            let (sink, header, rx, tx, alive) = (sink.clone(), header.clone(), rx.clone(), tx.clone(), alive.clone());
            let spawned = std::thread::Builder::new().name(format!("topo-tile-{source}-{i}")).spawn(move || {
                // Below the render and UI threads: a tile arriving late costs less than a dropped frame.
                // SAFETY: adjusts only the calling thread's priority.
                unsafe { libc::setpriority(libc::PRIO_PROCESS, 0, 10) };
                let Ok(mut env) = sink.vm.attach_current_thread_as_daemon() else { return };
                loop {
                    let request = rx.lock().unwrap().recv();
                    let Ok((key, entry)) = request else { break };
                    if !alive.load(std::sync::atomic::Ordering::Relaxed) {
                        break;
                    }
                    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                        let block = sink.block(&mut env, source, key, &entry)?;
                        let prepared = topo_view::prepare(&header, &block, entry);
                        // A mesh builder error does not imply bad stored bytes.
                        if prepared.is_err() && header.tile(&block).is_err() {
                            sink.reject(&mut env, source, key, &block);
                        }
                        prepared.map(Prepared::into_upload)
                    }))
                    .unwrap_or_else(|_| Err(anyhow::anyhow!("tile worker panicked")));
                    if tx.send((key, result)).is_err() {
                        break;
                    }
                    sink.repaint();
                }
            });
            if let Err(e) = spawned {
                crate::log(crate::Priority::Error, &format!("tile worker not started: {e}"));
            }
        }
        JniSource { requests, results, pending: PendingTiles::default(), workers, alive }
    }
}

impl TileSource for JniSource {
    fn load(&mut self, requests: Vec<(Key, Entry)>) -> Vec<Completed> {
        let completed: Vec<Completed> = self.results.try_iter().filter(|(key, result)| self.pending.finish(key, result.is_ok())).collect();
        for (_, result) in &completed {
            if let Err(e) = result {
                crate::log(crate::Priority::Warn, &format!("{e:#}"));
            }
        }
        for (key, entry) in requests {
            // One waiting behind each worker, so a worker never idles between frames.
            if self.pending.len() >= self.workers * 2 {
                break;
            }
            if self.pending.contains(&key) || completed.iter().any(|(k, _)| *k == key) {
                continue;
            }
            if self.requests.send((key, entry)).is_ok() {
                self.pending.start(key);
            }
        }
        completed
    }

    fn pending(&self) -> bool {
        !self.pending.is_empty()
    }

    fn retry_pending(&mut self) {
        self.pending.retry_pending();
    }
}
