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

/// Bytes per body chunk: large enough that a download is not one pool round trip per 4 KiB.
/// A stalled client holds one chunk here plus what the HTTP layer has queued for its socket.
pub const CHUNK: usize = 256 * 1024;

/// Reads `[offset, offset + remaining)` with positional reads, so readers of one open file
/// never share a cursor. Pages already cached are copied on the calling thread; the rest are
/// read on the blocking pool.
pub struct RangeReader {
    file: Arc<File>,
    offset: u64,
    remaining: u64,
    page_cache: bool,
    /// Set by a read from the page cache: the next poll gives the worker back first.
    rest: bool,
    pending: Option<JoinHandle<io::Result<Vec<u8>>>>,
    /// Bytes from the blocking pool not yet handed out, and how many of them were.
    read: (Vec<u8>, usize),
    blocking_reads: u64,
}
impl RangeReader {
    pub fn new(file: Arc<File>, offset: u64, length: u64) -> Self {
        Self {
            file,
            offset,
            remaining: length,
            page_cache: true,
            rest: false,
            pending: None,
            read: (Vec::new(), 0),
            blocking_reads: 0,
        }
    }
    /// `false` sends every read to the blocking pool, as when nothing is cached.
    pub fn page_cache(mut self, allowed: bool) -> Self {
        self.page_cache = allowed;
        self
    }
    /// Reads that went to the blocking pool; zero means the page cache held everything.
    pub fn blocking_reads(&self) -> u64 {
        self.blocking_reads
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
        let this = &mut *self;
        loop {
            if this.read.1 < this.read.0.len() {
                let n = buf.remaining().min(this.read.0.len() - this.read.1);
                buf.put_slice(&this.read.0[this.read.1..this.read.1 + n]);
                this.read.1 += n;
                this.advance(n);
                return Poll::Ready(Ok(()));
            }
            if let Some(task) = this.pending.as_mut() {
                let joined = ready!(Pin::new(task).poll(cx));
                this.pending = None;
                let bytes = joined.map_err(io::Error::other)??;
                // The object was checked against its published size, so running out is corruption.
                if bytes.is_empty() {
                    return Poll::Ready(Err(io::ErrorKind::UnexpectedEof.into()));
                }
                this.read = (bytes, 0);
                continue;
            }
            let want = (buf.remaining() as u64).min(this.remaining) as usize;
            if want == 0 {
                return Poll::Ready(Ok(()));
            }
            // A fast client draining a cached archive would otherwise keep this worker, and
            // every request queued on it, for the whole download: tiles slowed measurably.
            if std::mem::take(&mut this.rest) {
                cx.waker().wake_by_ref();
                return Poll::Pending;
            }
            let cached = if this.page_cache {
                // SAFETY: `read_nowait` only writes into the unfilled part.
                let unfilled = unsafe { &mut buf.unfilled_mut()[..want] };
                read_nowait(&this.file, this.offset, unfilled)
            } else {
                None
            };
            if let Some(n) = cached.filter(|n| *n > 0) {
                // SAFETY: the kernel reported writing the first `n` unfilled bytes.
                unsafe { buf.assume_init(n) };
                buf.advance(n);
                this.advance(n);
                this.rest = true;
                return Poll::Ready(Ok(()));
            }
            this.blocking_reads += 1;
            let (file, offset) = (this.file.clone(), this.offset);
            // Polled on the next turn of the loop, which registers this task's waker.
            this.pending = Some(tokio::task::spawn_blocking(move || {
                let mut bytes = vec![0; want];
                let n = file.read_at(&mut bytes, offset)?;
                bytes.truncate(n);
                Ok(bytes)
            }));
        }
    }
}
