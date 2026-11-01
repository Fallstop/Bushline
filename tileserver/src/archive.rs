use crate::directory::{self, Entry};
use anyhow::{Result, ensure};
use lru::LruCache;
use std::{
    fs::File,
    num::NonZeroUsize,
    os::unix::fs::FileExt,
    path::Path,
    sync::{Arc, Mutex},
};

pub const MAX_TILE_BYTES: u64 = 32 * 1024 * 1024;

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
impl Archive {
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
            leaves: Mutex::new(LruCache::new(NonZeroUsize::new(8).unwrap())),
        })
    }
    fn leaf(&self, e: &Entry) -> Result<Arc<Vec<Entry>>> {
        ensure!(e.length <= directory::LIMIT, "leaf exceeds limit");
        let mut cache = self.leaves.lock().unwrap();
        if let Some(v) = cache.get(&(e.offset, e.length)) {
            return Ok(v.clone());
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
        if v.len() * std::mem::size_of::<Entry>() <= 256 * 1024 {
            cache.put((e.offset, e.length), v.clone());
        }
        Ok(v)
    }
    pub fn location(&self, id: u64) -> Result<Option<(u64, u64)>> {
        let mut dir = self.root.clone();
        for _ in 0..4 {
            let i = dir.partition_point(|e| e.id <= id);
            if i == 0 {
                return Ok(None);
            }
            let e = &dir[i - 1];
            if e.run == 0 {
                dir = self.leaf(e)?;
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
        self.location(id)?
            .map(|(o, n)| read(&self.file, o, n))
            .transpose()
    }
    pub fn entries(&self) -> Result<Vec<Entry>> {
        fn walk(a: &Archive, dir: &[Entry], out: &mut Vec<Entry>, depth: usize) -> Result<()> {
            ensure!(depth < 4, "directory nesting exceeds limit");
            for e in dir {
                if e.run == 0 {
                    walk(a, &a.leaf(e)?, out, depth + 1)?;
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
