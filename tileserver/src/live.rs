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
        self.get_with(store, name, block, |p| stamped(p, LIMIT))
    }
    fn get_with(
        &self,
        store: &Path,
        name: &str,
        block: bool,
        read: impl Fn(&Path) -> Result<(Vec<u8>, Stamp)>,
    ) -> Result<Found> {
        let Some(&(name, dataset)) = FILES.iter().find(|(n, _)| *n == name) else {
            return Ok(None);
        };
        let path = store.join(DIR).join(name);
        // Not followed: the job renames a regular file here, and nothing else belongs.
        let seen = match std::fs::symlink_metadata(&path) {
            Ok(m) if m.is_file() => Stamp::of(&m),
            Ok(_) => anyhow::bail!("{name} is not a regular file"),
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
        let (stamp, body) = match read(&path) {
            Ok((bytes, stamp)) => (stamp, check(&bytes, dataset).map(|()| bytes)),
            Err(e) => match e.downcast_ref::<std::io::Error>() {
                Some(io) if io.kind() == ErrorKind::NotFound => return Ok(None),
                // A failure to read (too many open files, EIO) is not the file's fault: it is
                // not kept, so the next request reads again.
                Some(_) => return Err(e),
                None => (seen, Err(e)),
            },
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

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::Cell;

    fn store() -> tempfile::TempDir {
        let dir = tempfile::tempdir().unwrap();
        std::fs::create_dir(dir.path().join(DIR)).unwrap();
        let body = br#"{"schemaVersion":1,"dataset":"doc-guide","features":[]}"#;
        std::fs::write(dir.path().join(DIR).join("doc-alerts.json"), body).unwrap();
        dir
    }
    /// Fails the first read with `first`, then reads the file.
    fn flaky(first: fn() -> anyhow::Error) -> impl Fn(&Path) -> Result<(Vec<u8>, Stamp)> {
        let calls = Cell::new(0);
        move |p| {
            calls.set(calls.get() + 1);
            if calls.get() == 1 {
                Err(first())
            } else {
                stamped(p, LIMIT)
            }
        }
    }

    #[test]
    fn a_failed_read_is_retried_by_the_next_request() {
        let dir = store();
        let live = Live::default();
        let read = flaky(|| std::io::Error::from_raw_os_error(24).into());
        assert!(
            live.get_with(dir.path(), "doc-alerts.json", true, &read)
                .is_err()
        );
        let again = live.get_with(dir.path(), "doc-alerts.json", true, &read);
        assert!(again.unwrap().is_some(), "same file version, read again");
    }

    #[test]
    fn a_bad_file_is_kept_until_it_is_replaced() {
        let dir = store();
        let live = Live::default();
        let read = flaky(|| anyhow::anyhow!("metadata oversized"));
        assert!(
            live.get_with(dir.path(), "doc-alerts.json", true, &read)
                .is_err()
        );
        let again = live.get_with(dir.path(), "doc-alerts.json", true, &read);
        assert!(again.is_err(), "the same version is not read again");
    }
}
