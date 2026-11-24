use bushline_tiles::stream::{CHUNK, RangeReader};
use std::{io::Write, os::unix::ffi::OsStrExt, path::Path, sync::Arc};
use tokio::io::AsyncReadExt;

fn on_tmpfs(path: &Path) -> bool {
    let path = std::ffi::CString::new(path.as_os_str().as_bytes()).unwrap();
    let mut stat = std::mem::MaybeUninit::<libc::statfs>::uninit();
    // SAFETY: a NUL-terminated path and a buffer for the kernel to fill.
    let filled = unsafe { libc::statfs(path.as_ptr(), stat.as_mut_ptr()) } == 0;
    filled && unsafe { stat.assume_init() }.f_type == libc::TMPFS_MAGIC
}
/// Reads through buffers of `step` bytes, so chunk and caller boundaries never line up.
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
    // Under the build directory: /tmp is often tmpfs, which has no RWF_NOWAIT.
    let dir = tempfile::tempdir_in(env!("CARGO_TARGET_TMPDIR")).unwrap();
    let bytes: Vec<u8> = (0..3 * CHUNK + 4321)
        .map(|i| (i * 7 + (i >> 9)) as u8)
        .collect();
    let path = dir.path().join("object");
    std::fs::File::create(&path)
        .unwrap()
        .write_all(&bytes)
        .unwrap();
    let file = Arc::new(std::fs::File::open(&path).unwrap());
    let last = bytes.len() as u64;
    for (offset, length) in [
        (0, last),
        (CHUNK as u64 - 3, 2 * CHUNK as u64 + 9),
        (last - 1, 1),
        (17, 0),
    ] {
        let expected = &bytes[offset as usize..(offset + length) as usize];
        for step in [1000, CHUNK, 2 * CHUNK + 1] {
            let pool = RangeReader::new(file.clone(), offset, length).page_cache(false);
            let (read, blocking) = drain(pool, step).await;
            assert_eq!(read.unwrap(), expected, "pool {offset}+{length} by {step}");
            assert_eq!(blocking > 0, length > 0);
            let (read, blocking) =
                drain(RangeReader::new(file.clone(), offset, length), step).await;
            assert_eq!(read.unwrap(), expected, "cache {offset}+{length} by {step}");
            // The file was just written, so its pages are cached: nothing may go to the pool.
            assert!(
                blocking == 0 || on_tmpfs(dir.path()),
                "{blocking} pool reads"
            );
        }
    }
    // A range past the end of the file is an error on either path, never a short body.
    for cached in [true, false] {
        let reader = RangeReader::new(file.clone(), last - 10, 20).page_cache(cached);
        let (read, _) = drain(reader, 4096).await;
        assert_eq!(read.unwrap_err().kind(), std::io::ErrorKind::UnexpectedEof);
    }
}
