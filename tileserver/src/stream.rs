//! Streams a byte range of an archive as a response body.
use crate::archive::read_nowait;
use std::{
    fs::File,
    future::Future,
    io,
    os::unix::fs::FileExt,
    pin::Pin,
    sync::Arc,
    task::{Context, Poll, ready},
};
use tokio::{
    io::{AsyncRead, ReadBuf},
    task::JoinHandle,
};

/// Bytes per body chunk: large enough that a download is not one pool round trip per 4 KiB,
/// small enough that many concurrent downloads stay cheap to hold.
pub const CHUNK: usize = 256 * 1024;

/// Reads `[offset, offset + remaining)` with positional reads, so readers of one open file
/// never share a cursor. Pages already cached are copied on the calling thread; the rest are
/// read on the blocking pool.
pub struct RangeReader {
    file: Arc<File>,
    offset: u64,
    remaining: u64,
    pending: Option<JoinHandle<io::Result<Vec<u8>>>>,
}
impl RangeReader {
    pub fn new(file: Arc<File>, offset: u64, length: u64) -> Self {
        Self {
            file,
            offset,
            remaining: length,
            pending: None,
        }
    }
    fn advance(&mut self, n: usize) {
        self.offset += n as u64;
        self.remaining -= n as u64;
    }
}
impl AsyncRead for RangeReader {
    fn poll_read(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &mut ReadBuf<'_>,
    ) -> Poll<io::Result<()>> {
        loop {
            if let Some(task) = self.pending.as_mut() {
                let bytes = ready!(Pin::new(task).poll(cx)).map_err(io::Error::other)??;
                self.pending = None;
                // The object was checked against its published size, so running out is corruption.
                if bytes.is_empty() {
                    return Poll::Ready(Err(io::ErrorKind::UnexpectedEof.into()));
                }
                buf.put_slice(&bytes);
                self.advance(bytes.len());
                return Poll::Ready(Ok(()));
            }
            let want = (buf.remaining() as u64).min(self.remaining) as usize;
            if want == 0 {
                return Poll::Ready(Ok(()));
            }
            // SAFETY: `read_nowait` only writes, and exactly the bytes it reports are then
            // marked initialised.
            let cached = read_nowait(&self.file, self.offset, unsafe {
                &mut buf.unfilled_mut()[..want]
            });
            if let Some(n) = cached.filter(|n| *n > 0) {
                unsafe { buf.assume_init(n) };
                buf.advance(n);
                self.advance(n);
                return Poll::Ready(Ok(()));
            }
            let (file, offset) = (self.file.clone(), self.offset);
            // Polled on the next turn of the loop, which registers this task's waker.
            self.pending = Some(tokio::task::spawn_blocking(move || {
                let mut bytes = vec![0; want];
                let n = file.read_at(&mut bytes, offset)?;
                bytes.truncate(n);
                Ok(bytes)
            }));
        }
    }
}
