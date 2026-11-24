//! Dataset media: small immutable images that a dataset's features link to, such as hut photos.
//!
//! A dataset config names a directory of `<sha256>.avif` files: `"media": {"dir": "…"}`. Each is served
//! at `/v1/o/<sha256>.avif` under the archive contract. The descriptor records the count, the total
//! bytes and the hash of an index kept beside it (`datasets/<id>.media.json`) that lists every object,
//! so the server knows which objects are live without reading dataset content.
use crate::{hash, store::bounded, valid_hash, writer::atomic};
use anyhow::{Context, Result, ensure};
use serde::Deserialize;
use serde_json::{Value, json};
use std::{collections::BTreeSet, fs, path::Path, path::PathBuf};

pub const OBJECTS: &str = "media-objects";
pub const SUFFIX: &str = ".avif";
pub const OBJECT_LIMIT: u64 = 4 * 1024 * 1024;
pub const MAX_OBJECTS: usize = 65_536;
pub const INDEX_LIMIT: usize = 8 * 1024 * 1024;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct MediaInput {
    pub dir: PathBuf,
}

pub fn object_url(sha256: &str) -> String {
    format!("/v1/o/{sha256}{SUFFIX}")
}

fn is_avif(bytes: &[u8]) -> bool {
    bytes.len() > 12 && &bytes[4..8] == b"ftyp" && matches!(&bytes[8..12], b"avif" | b"avis")
}

/// Hashes of every media object URL that appears in dataset content, whatever the feature schema.
pub fn references(content: &[u8], into: &mut BTreeSet<String>) {
    const PREFIX: &[u8] = b"/v1/o/";
    let mut rest = content;
    while let Some(at) = rest.windows(PREFIX.len()).position(|w| w == PREFIX) {
        rest = &rest[at + PREFIX.len()..];
        let Some(name) = rest.get(..64 + SUFFIX.len()) else {
            return;
        };
        if let Ok(name) = std::str::from_utf8(name)
            && let Some(h) = name.strip_suffix(SUFFIX)
            && valid_hash(h)
        {
            into.insert(h.to_owned());
        }
    }
}

/// Copies the directory's objects into the store; returns the descriptor's `media` value and the index.
pub fn build(
    input: &MediaInput,
    store: &Path,
    referenced: &BTreeSet<String>,
) -> Result<(Value, Vec<u8>)> {
    let mut entries = Vec::new();
    for entry in fs::read_dir(&input.dir)
        .with_context(|| format!("media directory {}", input.dir.display()))?
    {
        let entry = entry?;
        let name = entry.file_name().to_string_lossy().into_owned();
        let h = name.strip_suffix(SUFFIX).filter(|h| valid_hash(h));
        let h = h.ok_or_else(|| anyhow::anyhow!("unexpected media file {name}"))?;
        let bytes = bounded(&entry.path(), OBJECT_LIMIT as usize)
            .with_context(|| format!("media object {name}"))?;
        ensure!(
            hash(&bytes) == h && is_avif(&bytes),
            "media object {name} is not the AVIF its name hashes to"
        );
        let target = store.join(OBJECTS).join(&name);
        if !fs::read(&target).is_ok_and(|b| b == bytes) {
            atomic(&target, &bytes)?;
        }
        entries.push((h.to_owned(), bytes.len() as u64));
    }
    entries.sort();
    ensure!(
        (1..=MAX_OBJECTS).contains(&entries.len()),
        "a media directory needs 1-{MAX_OBJECTS} objects"
    );
    let have: BTreeSet<String> = entries.iter().map(|(h, _)| h.clone()).collect();
    if let Some(h) = referenced.difference(&have).next() {
        anyhow::bail!("dataset links media object {h}, which the media directory lacks");
    }
    if let Some(h) = have.difference(referenced).next() {
        anyhow::bail!("media object {h} is not linked from any dataset file");
    }
    let index = serde_json::to_vec(&entries)?;
    ensure!(index.len() <= INDEX_LIMIT, "media index exceeds 8 MiB");
    let total: u64 = entries.iter().map(|(_, n)| n).sum();
    let media = json!({
        "format": "avif", "objects": entries.len(), "bytes": total,
        "index": {"sha256": hash(&index), "bytes": index.len()},
    });
    Ok((media, index))
}

/// The descriptor's optional `media` value.
pub fn check(media: &Value) -> Result<()> {
    let positive = |v: &Value, max: u64| v.as_u64().is_some_and(|n| (1..=max).contains(&n));
    ensure!(
        media["format"] == "avif"
            && positive(&media["objects"], MAX_OBJECTS as u64)
            && positive(&media["bytes"], MAX_OBJECTS as u64 * OBJECT_LIMIT)
            && media["index"]["sha256"].as_str().is_some_and(valid_hash)
            && positive(&media["index"]["bytes"], INDEX_LIMIT as u64),
        "dataset media needs format avif, object and byte counts and an index hash"
    );
    Ok(())
}

/// Parses an index already verified against the descriptor's hash.
pub fn index(bytes: &[u8], media: &Value) -> Result<Vec<(String, u64)>> {
    let entries: Vec<(String, u64)> = serde_json::from_slice(bytes)?;
    ensure!(
        entries.windows(2).all(|w| w[0].0 < w[1].0)
            && entries
                .iter()
                .all(|(h, n)| valid_hash(h) && (1..=OBJECT_LIMIT).contains(n)),
        "media index must list unique hashes in order with sizes"
    );
    ensure!(
        media["objects"] == entries.len() as u64
            && media["bytes"] == entries.iter().map(|(_, n)| n).sum::<u64>(),
        "media index does not match its descriptor"
    );
    Ok(entries)
}
