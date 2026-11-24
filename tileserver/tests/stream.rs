use bushline_tiles::{
    archive::read_nowait,
    stream::{CHUNK, RangeReader},
};
use std::{
    fs::File,
    io::Write,
    mem::MaybeUninit,
    pin::Pin,
    sync::{
        Arc,
        atomic::{AtomicUsize, Ordering},
    },
    task::{Context, Poll, Wake, Waker},
};
use tokio::io::{AsyncRead, AsyncReadExt, ReadBuf};

fn fixture(length: usize) -> (tempfile::TempDir, Arc<File>, Vec<u8>) {
    // Under the build directory: /tmp is often tmpfs, which has no RWF_NOWAIT.
    let dir = tempfile::tempdir_in(env!("CARGO_TARGET_TMPDIR")).unwrap();
    let bytes: Vec<u8> = (0..length).map(|i| (i * 7 + (i >> 9)) as u8).collect();
    let path = dir.path().join("object");
    File::create(&path).unwrap().write_all(&bytes).unwrap();
    (dir, Arc::new(File::open(&path).unwrap()), bytes)
}
/// Whether this filesystem answers RWF_NOWAIT for a page that was just written.
fn page_cache_readable(file: &File) -> bool {
    read_nowait(file, 0, &mut [MaybeUninit::<u8>::uninit()]) == Some(1)
}
async fn drain(mut reader: RangeReader, step: usize) -> (std::io::Result<Vec<u8>>, u64) {
    let mut out = Vec::new();
    let mut buffer = vec![0; step];
    loop {
        match reader.read(&mut buffer).await {
            Ok(0) => return (Ok(out), reader.blocking_reads()),
            Ok(n) => out.extend_from_slice(&buffer[..n]),
            Err(e) => return (Err(e), reader.blocking_reads()),
        }
    }
}
#[tokio::test]
async fn both_read_paths_return_the_same_range() {
    let (_dir, file, bytes) = fixture(3 * CHUNK + 4321);
    let last = bytes.len() as u64;
    let ranges = [
        (0, last),
        (CHUNK as u64 - 3, 2 * CHUNK as u64 + 9),
        (last - 1, 1),
        (17, 0),
    ];
    for (offset, length) in ranges {
        let expected = &bytes[offset as usize..(offset + length) as usize];
        for step in [1000, CHUNK, 2 * CHUNK + 1] {
            let pool = RangeReader::new(file.clone(), offset, length).page_cache(false);
            let (read, blocking) = drain(pool, step).await;
            assert_eq!(read.unwrap(), expected, "pool {offset}+{length} by {step}");
            assert_eq!(blocking > 0, length > 0);
            let cache = RangeReader::new(file.clone(), offset, length);
            let (read, blocking) = drain(cache, step).await;
            assert_eq!(read.unwrap(), expected, "cache {offset}+{length} by {step}");
            // The file was just written, so its pages are cached: nothing may go to the pool.
            assert!(blocking == 0 || !page_cache_readable(&file));
        }
    }
    // A range past the end of the file is an error on either path, never a short body.
    for cached in [true, false] {
        let reader = RangeReader::new(file.clone(), last - 10, 20).page_cache(cached);
        let (read, _) = drain(reader, 4096).await;
        assert_eq!(read.unwrap_err().kind(), std::io::ErrorKind::UnexpectedEof);
    }
}
struct Wakes(AtomicUsize);
impl Wake for Wakes {
    fn wake(self: Arc<Self>) {
        self.0.fetch_add(1, Ordering::SeqCst);
    }
}
fn poll(reader: &mut RangeReader, waker: &Waker, into: &mut [u8]) -> Poll<usize> {
    let mut buf = ReadBuf::new(into);
    match Pin::new(reader).poll_read(&mut Context::from_waker(waker), &mut buf) {
        Poll::Ready(result) => Poll::Ready(result.map(|()| buf.filled().len()).unwrap()),
        Poll::Pending => Poll::Pending,
    }
}
/// A read made for a large buffer is handed out across later, smaller ones.
#[tokio::test]
async fn pool_bytes_survive_a_smaller_buffer() {
    let (_dir, file, bytes) = fixture(5000);
    let wakes = Arc::new(Wakes(AtomicUsize::new(0)));
    let waker = Waker::from(wakes.clone());
    let mut reader = RangeReader::new(file, 0, 5000).page_cache(false);
    let mut out = Vec::new();
    // The first poll sizes the pool read from this 4,096-byte buffer and is not ready yet.
    assert!(poll(&mut reader, &waker, &mut [0; 4096]).is_pending());
    while wakes.0.load(Ordering::SeqCst) == 0 {
        tokio::task::yield_now().await;
    }
    for size in [1, 7, 4096, 4096, 4096] {
        let mut small = vec![0; size];
        loop {
            match poll(&mut reader, &waker, &mut small) {
                Poll::Ready(n) => break out.extend_from_slice(&small[..n]),
                Poll::Pending => tokio::task::yield_now().await,
            }
        }
    }
    assert_eq!(out, bytes);
    assert_eq!(poll(&mut reader, &waker, &mut [0; 16]), Poll::Ready(0));
    assert_eq!(reader.blocking_reads(), 2);
}
/// After copying from the page cache the reader gives its worker back once, with a wake.
#[test]
fn cached_reads_yield_between_chunks() {
    let (_dir, file, bytes) = fixture(3000);
    if !page_cache_readable(&file) {
        return;
    }
    let wakes = Arc::new(Wakes(AtomicUsize::new(0)));
    let waker = Waker::from(wakes.clone());
    let mut reader = RangeReader::new(file, 0, 3000);
    let mut buffer = [0; 1000];
    let mut out = Vec::new();
    for chunk in 0..3 {
        assert_eq!(poll(&mut reader, &waker, &mut buffer), Poll::Ready(1000));
        out.extend_from_slice(&buffer);
        if chunk < 2 {
            assert!(poll(&mut reader, &waker, &mut buffer).is_pending());
            assert_eq!(wakes.0.load(Ordering::SeqCst), chunk + 1);
        }
    }
    assert_eq!(out, bytes);
    assert_eq!(poll(&mut reader, &waker, &mut buffer), Poll::Ready(0));
    assert_eq!(reader.blocking_reads(), 0);
}
