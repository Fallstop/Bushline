//! Read a local pack by the same ranges the apps fetch over the network.
//! The file stays open, so replacing the path cannot mix tiles from a new
//! pack with the old index.

use crate::{Entry, Header, PREFIX, header_len, read_header};
use anyhow::{Context, Result, ensure};
use std::fs::File;
use std::io::{Read, Seek, SeekFrom};
use std::path::Path;
use std::sync::Mutex;

pub struct PackFile {
    file: Mutex<File>,
    size: u64,
}

impl PackFile {
    /// Read only the header. Workers can share the file and decode
    /// concurrently. Only the seek and read need the lock.
    pub fn open(path: &Path) -> Result<(Header, Self)> {
        Self::from_file(File::open(path).with_context(|| format!("opening {}", path.display()))?)
    }

    /// Use an existing handle, keeping the index tied to that file.
    pub fn from_file(mut file: File) -> Result<(Header, Self)> {
        file.rewind()?;
        let size = file.metadata()?.len();
        let mut bytes = vec![0; PREFIX];
        file.read_exact(&mut bytes)?;
        let len = header_len(&bytes)?;
        ensure!(len >= PREFIX && len as u64 <= size, "bad pack header length");
        bytes.resize(len, 0);
        file.read_exact(&mut bytes[PREFIX..])?;
        Ok((read_header(&bytes)?, Self { file: Mutex::new(file), size }))
    }

    /// The compressed tile bytes for `Header::tile`.
    pub fn block(&self, e: &Entry) -> Result<Vec<u8>> {
        ensure!(e.offset.checked_add(e.len as u64).is_some_and(|end| end <= self.size), "tile {},{} lies outside the pack", e.tx, e.ty);
        let mut bytes = vec![0; e.len as usize];
        let mut file = self.file.lock().map_err(|_| anyhow::anyhow!("pack file lock poisoned"))?;
        file.seek(SeekFrom::Start(e.offset))?;
        file.read_exact(&mut bytes)?;
        Ok(bytes)
    }
}
