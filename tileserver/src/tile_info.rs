//! A page of immutable tile addresses for an offline selection. A Hilbert
//! interval gives neighbours the same URL without publishing the user's
//! polygon. Hash compressed bytes exactly as the single-tile endpoint does.
use crate::{archive::Archive, hash, http, would_block};
use anyhow::Result;
use axum::{
    body::Body,
    http::{HeaderMap, Method, Response},
};
use bytes::Bytes;
use lru::LruCache;
use sha2::{Digest, Sha256};
use std::{
    num::NonZeroUsize,
    os::unix::fs::FileExt,
    sync::{Arc, Mutex},
};
use tokio::sync::Semaphore;

const ROWS: u64 = 64;
const MAX_READ: u64 = 12 << 20;
const MAX_TILE: u64 = 4 << 20;
const PAGES: usize = 512;
const MIME: &str = "application/vnd.bushline.tile-info";
const WORKERS: usize = 8;

pub(crate) fn number(value: &str) -> Option<u64> {
    let n: u64 = value.parse().ok()?;
    (n < 1 << 48 && n.to_string() == value).then_some(n)
}

#[derive(Clone)]
struct Page {
    bytes: Bytes,
    tag: String,
}

type Slot = Arc<Mutex<Option<Page>>>;

/// A cold page uses a bounded amount of blocking work, independently of
/// normal tiles. Concurrent readers of the same page share the first result.
pub(crate) struct Pages {
    pages: Mutex<LruCache<(String, u64), Slot>>,
    loading: Semaphore,
}
impl Default for Pages {
    fn default() -> Self {
        Self {
            pages: Mutex::new(LruCache::new(NonZeroUsize::new(PAGES).unwrap())),
            loading: Semaphore::new(WORKERS),
        }
    }
}

impl Pages {
    pub(crate) fn response(
        &self,
        archive: &Archive,
        digest: &str,
        page: u64,
        method: &Method,
        headers: &HeaderMap,
        block: bool,
    ) -> Result<Response<Body>> {
        let slot = {
            let mut lru = self.pages.lock().unwrap();
            lru.get_or_insert((digest.to_owned(), page), Slot::default)
                .clone()
        };
        let mut held = if block {
            slot.lock().unwrap()
        } else if let Ok(p) = slot.try_lock() {
            p
        } else {
            return would_block();
        };
        if held.is_none() {
            if !block {
                return would_block();
            }
            let Ok(_permit) = self.loading.try_acquire() else {
                return Ok(http::error(503));
            };
            let Some(data) = build(archive, digest, page)? else {
                return Ok(http::error(413));
            };
            *held = Some(Page {
                tag: http::etag(&hash(&data)),
                bytes: data,
            });
        }
        let page = held.as_ref().unwrap().clone();
        drop(held);
        Ok(http::data(
            method,
            headers,
            page.bytes,
            &page.tag,
            MIME,
            http::IMMUTABLE,
            false,
        ))
    }
}

fn build(archive: &Archive, digest: &str, page: u64) -> Result<Option<Bytes>> {
    let mut mask = 0u64;
    let mut ranges = Vec::new();
    let mut total = 0;
    for i in 0..ROWS {
        if let Some((offset, n)) = archive.location(page * ROWS + i, true)? {
            if n > MAX_TILE || total + n > MAX_READ {
                return Ok(None);
            }
            mask |= 1 << i;
            total += n;
            ranges.push((offset, n));
        }
    }
    let mut data = Vec::with_capacity(84 + ranges.len() * 44);
    data.extend_from_slice(b"BTI1");
    data.extend_from_slice(digest.as_bytes());
    data.extend_from_slice(&page.to_le_bytes());
    data.extend_from_slice(&mask.to_le_bytes());
    let mut scratch = Vec::new();
    let mut previous = None;
    for (start, n) in ranges {
        if previous == Some((start, n)) {
            // A PMTiles run references identical bytes for multiple IDs.
            data.extend_from_within(data.len() - 44..);
            continue;
        }
        scratch.resize(n as usize, 0);
        archive.file.read_exact_at(&mut scratch, start)?;
        data.extend_from_slice(&start.to_le_bytes());
        data.extend_from_slice(&(n as u32).to_le_bytes());
        data.extend_from_slice(&Sha256::digest(&scratch));
        previous = Some((start, n));
    }
    Ok(Some(Bytes::from(data)))
}
