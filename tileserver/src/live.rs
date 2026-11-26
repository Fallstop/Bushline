//! Mutable JSON outside releases, such as DOC's alerts (docs/tile-api.md "Live data"). A job
//! replaces `<store>/live/<name>` by rename; each request stats it and reuses the bytes read
//! for that file version, so a new file is served by the next request with no restart.
use crate::{
    hash,
    snapshot::{Packed, Stamp, etag, stamped},
    would_block,
};
use anyhow::{Result, ensure};
use bytes::Bytes;
use std::{
    collections::HashMap,
    io::ErrorKind,
    path::Path,
    sync::{Arc, Mutex, PoisonError},
};

pub const DIR: &str = "live";
/// A larger file is refused (`503`): clients poll this route, and it is no place for bulk data.
pub const LIMIT: usize = 4 * 1024 * 1024;
/// Each served file and the `dataset` its body must name. Nothing else under `live/` is served.
pub const FILES: &[(&str, &str)] = &[("doc-alerts.json", "doc-guide")];

pub struct Body {
    pub bytes: Bytes,
    pub etag: String,
    pub gzip: Packed,
}
/// What a request finds: the body to serve, or `None` when there is no such file now.
pub type Found = Option<Arc<Body>>;
/// The last version of each file read, kept with its stamp. An invalid version is kept as an
/// error, so a bad file is not re-read for every request until it is replaced.
type Read = (Stamp, Result<Arc<Body>, String>);
#[derive(Default)]
pub struct Live(Mutex<HashMap<&'static str, Read>>);
impl Live {
    /// With `block` false, fails with [`crate::WouldBlock`] when the file has to be read.
    pub fn get(&self, store: &Path, name: &str, block: bool) -> Result<Found> {
        let Some(&(name, dataset)) = FILES.iter().find(|(n, _)| *n == name) else {
            return Ok(None);
        };
        let path = store.join(DIR).join(name);
        let seen = match std::fs::metadata(&path) {
            Ok(m) if m.is_file() => Stamp::of(&m),
            Ok(_) => anyhow::bail!("{name} is not a file"),
            Err(e) if e.kind() == ErrorKind::NotFound => {
                self.lock().remove(name);
                return Ok(None);
            }
            Err(e) => return Err(e.into()),
        };
        if let Some((stamp, body)) = self.lock().get(name)
            && *stamp == seen
        {
            return found(body);
        }
        if !block {
            return would_block();
        }
        // The stamp comes from the descriptor read, so a file renamed over this one meanwhile
        // is cached under its own stamp, never under the one stat saw.
        let (stamp, body) = match stamped(&path, LIMIT) {
            Ok((bytes, stamp)) => (stamp, check(&bytes, dataset).map(|()| bytes)),
            Err(e)
                if e.downcast_ref::<std::io::Error>().map(|e| e.kind())
                    == Some(ErrorKind::NotFound) =>
            {
                return Ok(None);
            }
            Err(e) => (seen, Err(e)),
        };
        let body = body
            .map(|bytes| {
                Arc::new(Body {
                    etag: etag(&hash(&bytes)),
                    bytes: bytes.into(),
                    gzip: Packed::default(),
                })
            })
            .map_err(|e| format!("live/{name}: {e}"));
        let result = found(&body);
        self.lock().insert(name, (stamp, body));
        result
    }
    fn lock(&self) -> std::sync::MutexGuard<'_, HashMap<&'static str, Read>> {
        self.0.lock().unwrap_or_else(PoisonError::into_inner)
    }
}
fn found(body: &Result<Arc<Body>, String>) -> Result<Found> {
    match body {
        Ok(b) => Ok(Some(b.clone())),
        Err(e) => Err(anyhow::anyhow!("{e}")),
    }
}
/// The shape a client relies on before it reads anything else; the features are the job's.
fn check(bytes: &[u8], dataset: &str) -> Result<()> {
    let v: serde_json::Value = serde_json::from_slice(bytes)?;
    ensure!(v.is_object(), "not a JSON object");
    ensure!(v["schemaVersion"] == 1, "schemaVersion is not 1");
    ensure!(v["dataset"] == dataset, "dataset is not {dataset}");
    Ok(())
}
