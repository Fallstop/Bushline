use crate::{
    directory::{self, Entry},
    would_block,
};
use anyhow::{Result, ensure};
use lru::LruCache;
use std::{
    fs::File,
    mem::MaybeUninit,
    num::NonZeroUsize,
    os::{
        fd::AsRawFd,
        unix::fs::{FileExt, MetadataExt},
    },
    path::Path,
    sync::{
        Arc, Mutex,
        atomic::{AtomicUsize, Ordering},
    },
};

pub const MAX_TILE_BYTES: u64 = 32 * 1024 * 1024;
/// Larger tiles are read and hashed on the blocking pool even when cached.
const MAX_INLINE_BYTES: u64 = 1024 * 1024;
/// An aerial cell's whole directory (22 leaves in the national store) stays decoded.
const LEAVES: usize = 24;
/// Decoded leaves kept across all open archives. Past it leaves are decoded per lookup and
/// not kept, so pathological directories cost time, not memory. The national store's largest
/// archives decode to 175 KiB each.
pub const LEAF_BUDGET: usize = 256 * 1024 * 1024;
static LEAF_BYTES: AtomicUsize = AtomicUsize::new(0);
fn weight(leaf: &[Entry]) -> usize {
    std::mem::size_of_val(leaf)
}

type LeafCache = Mutex<LruCache<(u64, u64), Arc<Vec<Entry>>>>;

pub struct Archive {
    pub file: Arc<File>,
    pub header: [u8; 127],
    pub size: u64,
    root: Arc<Vec<Entry>>,
    leaves: LeafCache,
}
pub fn field(h: &[u8; 127], at: usize) -> u64 {
    u64::from_le_bytes(h[at..at + 8].try_into().unwrap())
}
pub fn read(file: &File, offset: u64, length: u64) -> Result<Vec<u8>> {
    let mut bytes = vec![0; usize::try_from(length)?];
    file.read_exact_at(&mut bytes, offset)?;
    Ok(bytes)
}
/// Reads only what the page cache already holds, so it is safe on an async worker.
fn read_cached(file: &File, offset: u64, length: u64) -> Result<Vec<u8>> {
    if length > MAX_INLINE_BYTES {
        return would_block();
    }
    let length = length as usize;
    let mut bytes = Vec::<u8>::with_capacity(length);
    // A short count means part of the tile is not cached: read it properly.
    if read_nowait(file, offset, &mut bytes.spare_capacity_mut()[..length]) != Some(length) {
        return would_block();
    }
    // SAFETY: `read_nowait` reported all `length` bytes of the spare capacity as written.
    unsafe { bytes.set_len(length) };
    Ok(bytes)
}
/// Copies what the page cache holds at `offset` into `into` and returns how many bytes that
/// was, without ever waiting for disk. `None` covers EAGAIN, an offset the kernel cannot take
/// and a filesystem (tmpfs) or sandbox without `RWF_NOWAIT`: the caller then reads normally.
pub fn read_nowait(file: &File, offset: u64, into: &mut [MaybeUninit<u8>]) -> Option<usize> {
    let part = libc::iovec {
        iov_base: into.as_mut_ptr().cast(),
        iov_len: into.len(),
    };
    // SAFETY: one valid iovec; the kernel writes at most `into.len()` bytes through it.
    let n = unsafe {
        libc::preadv2(
            file.as_raw_fd(),
            &part,
            1,
            libc::off_t::try_from(offset).ok()?,
            libc::RWF_NOWAIT,
        )
    };
    usize::try_from(n).ok()
}
/// Whether an open file is still the published object: not unlinked or replaced, same size.
pub fn intact(file: &File, size: u64) -> bool {
    file.metadata()
        .is_ok_and(|m| m.nlink() > 0 && m.len() == size)
}
impl Drop for Archive {
    fn drop(&mut self) {
        let leaves = self.leaves.get_mut().unwrap_or_else(|e| e.into_inner());
        let kept: usize = leaves.iter().map(|(_, leaf)| weight(leaf)).sum();
        LEAF_BYTES.fetch_sub(kept, Ordering::Relaxed);
    }
}
impl Archive {
    /// Opens an archive to serve single tiles from. Tiles are read whole and in no order, and
    /// default readahead pulled in nearly twice the bytes a cold request list needed, pushing
    /// useful pages out of a cache far smaller than the store. The build tools copy archives
    /// front to back and keep readahead: they use [`Archive::open`].
    pub fn open_for_tiles(path: &Path) -> Result<Self> {
        let archive = Self::open(path)?;
        // Advice only: nothing depends on it being honoured.
        // SAFETY: an open descriptor and constant arguments.
        unsafe { libc::posix_fadvise(archive.file.as_raw_fd(), 0, 0, libc::POSIX_FADV_RANDOM) };
        Ok(archive)
    }
    pub fn open(path: &Path) -> Result<Self> {
        let file = Arc::new(File::open(path)?);
        let size = file.metadata()?.len();
        let mut header = [0; 127];
        file.read_exact_at(&mut header, 0)?;
        ensure!(&header[..8] == b"PMTiles\x03", "not PMTiles v3");
        ensure!(
            header[100] <= header[101] && header[101] <= 31,
            "invalid zooms"
        );
        for at in [8, 24, 40, 56] {
            ensure!(
                field(&header, at)
                    .checked_add(field(&header, at + 8))
                    .is_some_and(|n| n <= size),
                "section out of bounds"
            );
        }
        ensure!(
            field(&header, 8) >= 127 && field(&header, 8) + field(&header, 16) <= 16384,
            "invalid root placement"
        );
        ensure!(field(&header, 16) <= directory::LIMIT, "root exceeds limit");
        let root = Arc::new(directory::decode(
            &read(&file, field(&header, 8), field(&header, 16))?,
            header[97],
        )?);
        Ok(Self {
            file,
            header,
            size,
            root,
            leaves: Mutex::new(LruCache::new(NonZeroUsize::new(LEAVES).unwrap())),
        })
    }
    fn leaf(&self, e: &Entry, block: bool) -> Result<Arc<Vec<Entry>>> {
        ensure!(e.length <= directory::LIMIT, "leaf exceeds limit");
        if let Some(v) = self.leaves.lock().unwrap().get(&(e.offset, e.length)) {
            return Ok(v.clone());
        }
        if !block {
            return would_block();
        }
        ensure!(
            e.offset
                .checked_add(e.length)
                .is_some_and(|n| n <= field(&self.header, 48)),
            "leaf outside section"
        );
        let v = Arc::new(directory::decode(
            &read(&self.file, field(&self.header, 40) + e.offset, e.length)?,
            self.header[97],
        )?);
        if weight(&v) <= 256 * 1024
            && LEAF_BYTES.fetch_add(weight(&v), Ordering::Relaxed) + weight(&v) <= LEAF_BUDGET
        {
            let evicted = self
                .leaves
                .lock()
                .unwrap()
                .push((e.offset, e.length), v.clone());
            if let Some((_, old)) = evicted {
                LEAF_BYTES.fetch_sub(weight(&old), Ordering::Relaxed);
            }
        } else if weight(&v) <= 256 * 1024 {
            LEAF_BYTES.fetch_sub(weight(&v), Ordering::Relaxed);
        }
        Ok(v)
    }
    /// With `block` false, fails with [`crate::WouldBlock`] rather than read from disk.
    pub fn location(&self, id: u64, block: bool) -> Result<Option<(u64, u64)>> {
        let mut dir = self.root.clone();
        for _ in 0..4 {
            let i = dir.partition_point(|e| e.id <= id);
            if i == 0 {
                return Ok(None);
            }
            let e = &dir[i - 1];
            if e.run == 0 {
                dir = self.leaf(e, block)?;
                continue;
            }
            if id - e.id >= e.run {
                return Ok(None);
            }
            ensure!(
                e.offset
                    .checked_add(e.length)
                    .is_some_and(|n| n <= field(&self.header, 64)),
                "tile outside section"
            );
            // Tile reads allocate the whole entry, so a corrupt length must not size the buffer.
            ensure!(e.length <= MAX_TILE_BYTES, "tile entry exceeds limit");
            return Ok(Some((field(&self.header, 56) + e.offset, e.length)));
        }
        anyhow::bail!("directory nesting exceeds limit")
    }
    pub fn tile(&self, id: u64) -> Result<Option<Vec<u8>>> {
        self.tile_if(id, true)
    }
    pub fn tile_if(&self, id: u64, block: bool) -> Result<Option<Vec<u8>>> {
        self.location(id, block)?
            .map(|(o, n)| {
                if block {
                    read(&self.file, o, n)
                } else {
                    read_cached(&self.file, o, n)
                }
            })
            .transpose()
    }
    pub fn entries(&self) -> Result<Vec<Entry>> {
        fn walk(a: &Archive, dir: &[Entry], out: &mut Vec<Entry>, depth: usize) -> Result<()> {
            ensure!(depth < 4, "directory nesting exceeds limit");
            for e in dir {
                if e.run == 0 {
                    walk(a, &a.leaf(e, true)?, out, depth + 1)?;
                } else {
                    out.push(e.clone());
                }
            }
            Ok(())
        }
        let mut out = Vec::new();
        walk(self, &self.root, &mut out, 0)?;
        Ok(out)
    }
    pub fn metadata(&self) -> Result<serde_json::Value> {
        ensure!(
            field(&self.header, 32) <= directory::LIMIT,
            "metadata exceeds limit"
        );
        Ok(serde_json::from_slice(&directory::decompress(
            &read(&self.file, field(&self.header, 24), field(&self.header, 32))?,
            self.header[97],
        )?)?)
    }
}
