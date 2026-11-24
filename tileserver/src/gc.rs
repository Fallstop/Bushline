//! Reclaim objects that no current or retained release references, and retired releases' metadata.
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
    let dirs = [
        ("objects", ".pmtiles", &snapshot.objects),
        (
            crate::datasets::OBJECTS,
            ".geojson.gz",
            &snapshot.dataset_objects,
        ),
        (
            crate::media::OBJECTS,
            crate::media::SUFFIX,
            &snapshot.media_objects,
        ),
    ];
    for (dir, suffix, live) in dirs {
        let Ok(entries) = fs::read_dir(store.join(dir)) else {
            continue;
        };
        for entry in entries {
            let entry = entry?;
            let name = entry.file_name().to_string_lossy().into_owned();
            let referenced = name
                .strip_suffix(suffix)
                .is_some_and(|h| live.contains_key(h));
            if referenced || !entry.file_type()?.is_file() {
                continue;
            }
            files += 1;
            bytes += entry.metadata()?.len();
            println!(
                "{}{dir}/{name}",
                if delete { "removed " } else { "would remove " }
            );
            if delete {
                fs::remove_file(entry.path())?;
            }
        }
    }
    // The server reads only current and retained releases; a retired release's objects are gone already.
    let live: std::collections::BTreeSet<&str> = snapshot
        .layers
        .keys()
        .chain(snapshot.datasets.keys())
        .map(|(release, _)| release.as_str())
        .collect();
    let Ok(entries) = fs::read_dir(store.join("releases")) else {
        return Ok((files, bytes));
    };
    for entry in entries {
        let entry = entry?;
        let name = entry.file_name().to_string_lossy().into_owned();
        if live.contains(name.as_str()) || !entry.file_type()?.is_dir() {
            continue;
        }
        let (f, b) = tree_size(&entry.path())?;
        files += f;
        bytes += b;
        println!(
            "{}releases/{name}/",
            if delete { "removed " } else { "would remove " }
        );
        if delete {
            fs::remove_dir_all(entry.path())?;
        }
    }
    Ok((files, bytes))
}

fn tree_size(dir: &Path) -> Result<(u64, u64)> {
    let (mut files, mut bytes) = (0, 0);
    for entry in fs::read_dir(dir)? {
        let entry = entry?;
        if entry.file_type()?.is_dir() {
            let (f, b) = tree_size(&entry.path())?;
            files += f;
            bytes += b;
        } else {
            files += 1;
            bytes += entry.metadata()?.len();
        }
    }
    Ok((files, bytes))
}
