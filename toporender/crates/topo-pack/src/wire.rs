//! Byte-level primitives: LEB128 varints, zigzag, and delta-coded coordinates.

use anyhow::{Result, bail};
use topo_core::geom::Pt;

#[derive(Default)]
pub struct Writer {
    pub buf: Vec<u8>,
    /// Last coordinate written, in quanta; every point is a delta from it.
    last: (i64, i64),
}

impl Writer {
    pub fn u8(&mut self, v: u8) {
        self.buf.push(v);
    }
    pub fn uint(&mut self, mut v: u64) {
        while v >= 0x80 {
            self.buf.push(v as u8 | 0x80);
            v >>= 7;
        }
        self.buf.push(v as u8);
    }
    pub fn int(&mut self, v: i64) {
        self.uint(((v << 1) ^ (v >> 63)) as u64);
    }
    pub fn f32(&mut self, v: f32) {
        self.buf.extend_from_slice(&v.to_le_bytes());
    }
    pub fn f64(&mut self, v: f64) {
        self.buf.extend_from_slice(&v.to_le_bytes());
    }
    pub fn bytes(&mut self, b: &[u8]) {
        self.uint(b.len() as u64);
        self.buf.extend_from_slice(b);
    }
    pub fn str(&mut self, s: &str) {
        self.bytes(s.as_bytes());
    }
    /// A point in quanta relative to the tile origin, as a delta from the last one.
    pub fn pt(&mut self, q: (i64, i64)) {
        self.int(q.0 - self.last.0);
        self.int(q.1 - self.last.1);
        self.last = q;
    }
}

pub struct Reader<'a> {
    b: &'a [u8],
    i: usize,
    last: (i64, i64),
    /// Bytes the decoded block may still occupy. One byte of input can stand
    /// for an element a hundred bytes large once decoded, so every count is
    /// charged as it is read, before anything is allocated for it.
    budget: usize,
}

impl<'a> Reader<'a> {
    /// A reader whose counted elements may decode to at most `budget` bytes.
    pub fn new(b: &'a [u8], budget: usize) -> Self {
        Reader { b, i: 0, last: (0, 0), budget }
    }
    pub fn u8(&mut self) -> Result<u8> {
        let Some(v) = self.b.get(self.i) else { bail!("truncated pack data") };
        self.i += 1;
        Ok(*v)
    }
    pub fn uint(&mut self) -> Result<u64> {
        let (mut v, mut shift) = (0u64, 0);
        loop {
            let b = self.u8()?;
            v |= ((b & 0x7f) as u64) << shift;
            if b & 0x80 == 0 {
                return Ok(v);
            }
            shift += 7;
            if shift > 63 {
                bail!("varint too long");
            }
        }
    }
    /// The length of a list of `T`s that follows.
    pub fn count<T>(&mut self) -> Result<usize> {
        let n = self.uint()? as usize;
        // A count can never exceed the bytes left; reject corrupt lengths early.
        if n > self.b.len() - self.i.min(self.b.len()) + 1 {
            bail!("implausible length {n}");
        }
        let Some(left) = n.checked_mul(size_of::<T>()).and_then(|bytes| self.budget.checked_sub(bytes)) else {
            bail!("block decodes to more than a renderer should hold")
        };
        self.budget = left;
        Ok(n)
    }
    pub fn int(&mut self) -> Result<i64> {
        let v = self.uint()?;
        Ok((v >> 1) as i64 ^ -((v & 1) as i64))
    }
    fn take(&mut self, n: usize) -> Result<&'a [u8]> {
        let Some(s) = self.b.get(self.i..self.i + n) else { bail!("truncated pack data") };
        self.i += n;
        Ok(s)
    }
    pub fn f32(&mut self) -> Result<f32> {
        Ok(f32::from_le_bytes(self.take(4)?.try_into()?))
    }
    pub fn f64(&mut self) -> Result<f64> {
        Ok(f64::from_le_bytes(self.take(8)?.try_into()?))
    }
    pub fn bytes(&mut self) -> Result<&'a [u8]> {
        let n = self.uint()? as usize;
        self.take(n)
    }
    pub fn str(&mut self) -> Result<String> {
        Ok(String::from_utf8_lossy(self.bytes()?).into_owned())
    }
    pub fn pt(&mut self) -> Result<(i64, i64)> {
        // Wrapping: a hostile delta must not overflow; nonsense coordinates are harmless.
        self.last = (self.last.0.wrapping_add(self.int()?), self.last.1.wrapping_add(self.int()?));
        Ok(self.last)
    }
}

/// Coordinate quantisation: ground metres relative to an origin, in fixed steps.
#[derive(Clone, Copy, Debug)]
pub struct Quant {
    pub origin: Pt,
    pub step: f64,
}

impl Quant {
    pub fn q(&self, p: Pt) -> (i64, i64) {
        (((p.x - self.origin.x) / self.step).round() as i64, ((p.y - self.origin.y) / self.step).round() as i64)
    }
    pub fn p(&self, q: (i64, i64)) -> Pt {
        Pt::new(self.origin.x + q.0 as f64 * self.step, self.origin.y + q.1 as f64 * self.step)
    }
}
