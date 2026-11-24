//! LEB128 varints and zigzag, written and read as separate columns.

use anyhow::{Result, bail};

#[derive(Default)]
pub struct Writer {
    pub buf: Vec<u8>,
}

impl Writer {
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
}

pub struct Reader<'a> {
    b: &'a [u8],
    i: usize,
}

impl<'a> Reader<'a> {
    pub fn new(b: &'a [u8]) -> Self {
        Reader { b, i: 0 }
    }
    pub fn uint(&mut self) -> Result<u64> {
        let (mut v, mut shift) = (0u64, 0);
        loop {
            let Some(&byte) = self.b.get(self.i) else { bail!("truncated network data") };
            self.i += 1;
            if shift >= 64 {
                bail!("varint is too long");
            }
            v |= u64::from(byte & 0x7f) << shift;
            if byte < 0x80 {
                return Ok(v);
            }
            shift += 7;
        }
    }
    pub fn int(&mut self) -> Result<i64> {
        let v = self.uint()?;
        Ok((v >> 1) as i64 ^ -((v & 1) as i64))
    }
    /// A count of elements that each take at least one byte of what is left,
    /// so a corrupt count cannot ask for more memory than the block holds.
    pub fn count(&mut self) -> Result<usize> {
        let n = self.uint()? as usize;
        if n > self.b.len() - self.i {
            bail!("count {n} exceeds the data that follows");
        }
        Ok(n)
    }
    pub fn u32(&mut self) -> Result<u32> {
        Ok(u32::try_from(self.uint()?)?)
    }
    pub fn f64(&mut self) -> Result<f64> {
        let Some(b) = self.b.get(self.i..self.i + 8) else { bail!("truncated network data") };
        self.i += 8;
        Ok(f64::from_le_bytes(b.try_into()?))
    }
    pub fn bytes(&mut self) -> Result<&'a [u8]> {
        let n = self.count()?;
        let out = &self.b[self.i..self.i + n];
        self.i += n;
        Ok(out)
    }
    pub fn str(&mut self) -> Result<String> {
        Ok(std::str::from_utf8(self.bytes()?)?.to_string())
    }
    pub fn done(&self) -> bool {
        self.i == self.b.len()
    }
}
