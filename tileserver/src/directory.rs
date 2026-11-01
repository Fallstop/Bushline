use anyhow::{Result, bail, ensure};
use std::io::Read;
#[derive(Clone, Debug, Default)]
pub struct Entry {
    pub id: u64,
    pub offset: u64,
    pub length: u64,
    pub run: u64,
}
pub const LIMIT: u64 = 16 * 1024 * 1024;
pub fn decompress(data: &[u8], compression: u8) -> Result<Vec<u8>> {
    let mut out = Vec::new();
    match compression {
        1 => out.extend_from_slice(data),
        2 => {
            flate2::read::GzDecoder::new(data)
                .take(LIMIT + 1)
                .read_to_end(&mut out)?;
        }
        _ => bail!("unsupported internal compression {compression}; use none or gzip"),
    }
    ensure!(
        out.len() as u64 <= LIMIT,
        "directory/metadata exceeds limit"
    );
    Ok(out)
}
fn varint(data: &mut &[u8]) -> Result<u64> {
    let mut n = 0;
    for shift in (0..70).step_by(7) {
        ensure!(!data.is_empty(), "truncated varint");
        let b = data[0];
        *data = &data[1..];
        ensure!(shift != 63 || b <= 1, "varint overflow");
        n |= u64::from(b & 127) << shift;
        if b < 128 {
            return Ok(n);
        }
    }
    bail!("varint overflow")
}
pub fn decode(bytes: &[u8], compression: u8) -> Result<Vec<Entry>> {
    let raw = decompress(bytes, compression)?;
    let mut data = raw.as_slice();
    let count = usize::try_from(varint(&mut data)?)?;
    ensure!(
        count > 0
            && count <= raw.len() / 4
            && count <= LIMIT as usize / std::mem::size_of::<Entry>(),
        "invalid directory count"
    );
    let mut entries = vec![Entry::default(); count];
    let mut id = 0u64;
    for (i, e) in entries.iter_mut().enumerate() {
        let delta = varint(&mut data)?;
        ensure!(i == 0 || delta > 0, "unsorted directory");
        id = id
            .checked_add(delta)
            .ok_or_else(|| anyhow::anyhow!("id overflow"))?;
        e.id = id;
    }
    for e in &mut entries {
        e.run = varint(&mut data)?;
    }
    for e in &mut entries {
        e.length = varint(&mut data)?;
        ensure!(e.length > 0, "zero length");
    }
    let mut next = 0u64;
    for (i, e) in entries.iter_mut().enumerate() {
        let v = varint(&mut data)?;
        ensure!(v > 0 || i > 0, "invalid first offset");
        e.offset = if v == 0 { next } else { v - 1 };
        next = e
            .offset
            .checked_add(e.length)
            .ok_or_else(|| anyhow::anyhow!("offset overflow"))?;
        ensure!(e.id.checked_add(e.run).is_some(), "run overflow");
    }
    ensure!(data.is_empty(), "trailing directory bytes");
    Ok(entries)
}
fn put(out: &mut Vec<u8>, mut n: u64) {
    while n >= 128 {
        out.push((n as u8 & 127) | 128);
        n >>= 7;
    }
    out.push(n as u8);
}
pub fn encode(entries: &[Entry]) -> Vec<u8> {
    let mut out = Vec::new();
    put(&mut out, entries.len() as u64);
    let mut id = 0;
    for e in entries {
        put(&mut out, e.id - id);
        id = e.id;
    }
    for e in entries {
        put(&mut out, e.run);
    }
    for e in entries {
        put(&mut out, e.length);
    }
    let mut next = 0;
    for (i, e) in entries.iter().enumerate() {
        put(
            &mut out,
            if i > 0 && e.offset == next {
                0
            } else {
                e.offset + 1
            },
        );
        next = e.offset + e.length;
    }
    out
}
