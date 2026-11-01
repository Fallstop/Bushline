//! Reclaim objects that no current or retained release references.
use crate::store::Store;
use anyhow::{Result, ensure};
use std::{fs, path::Path, time::Duration};

/// Readers that loaded the previous pointer may still stream its objects for a short time.
pub const SETTLE: Duration = Duration::from_secs(600);

/// Returns (files, bytes) that are (or with `delete`, were) removable.
pub fn gc(store: &Path, delete: bool) -> Result<(u64, u64)> {
    let _lock = crate::writer_lock(store)?;
    let age = fs::metadata(store.join("current.json"))?
        .modified()?
        .elapsed()?;
    ensure!(
        age >= SETTLE,
        "current.json changed {}s ago; wait {}s so in-flight reads drain",
        age.as_secs(),
        SETTLE.as_secs()
    );
    let snapshot = Store::new(store.to_owned()).snapshot()?;
    let (mut files, mut bytes) = (0, 0);
    for entry in fs::read_dir(store.join("objects"))? {
        let entry = entry?;
        let name = entry.file_name().to_string_lossy().into_owned();
        let live = name
            .strip_suffix(".pmtiles")
            .is_some_and(|h| snapshot.objects.contains_key(h));
        if live || !entry.file_type()?.is_file() {
            continue;
        }
        files += 1;
        bytes += entry.metadata()?.len();
        println!(
            "{}{name}",
            if delete { "removed " } else { "would remove " }
        );
        if delete {
            fs::remove_file(entry.path())?;
        }
    }
    Ok((files, bytes))
}
