use bushline_tiles::{
    archive::Archive,
    directory::{Entry, encode},
    writer::write_object,
};
use std::{fs, io::Write};
#[test]
fn leaf_directories_and_concurrent_positional_reads() {
    // Under the build directory rather than /tmp, which is often tmpfs: see the end of the test.
    let dir = tempfile::tempdir_in(env!("CARGO_TARGET_TMPDIR")).unwrap();
    let count = 20000u64;
    let entries: Vec<_> = (0..count)
        .map(|id| Entry {
            id,
            offset: id,
            length: 1,
            run: 1,
        })
        .collect();
    let mut leaves = Vec::new();
    let mut root = Vec::new();
    for chunk in entries.chunks(256) {
        let bytes = encode(chunk);
        root.push(Entry {
            id: chunk[0].id,
            offset: leaves.len() as u64,
            length: bytes.len() as u64,
            run: 0,
        });
        leaves.extend(bytes);
    }
    let root = encode(&root);
    let meta = b"{}";
    let data: Vec<_> = (0..count).map(|id| (id % 251) as u8).collect();
    let mut header = [0u8; 127];
    header[..8].copy_from_slice(b"PMTiles\x03");
    let fields = [
        127,
        root.len() as u64,
        127 + root.len() as u64,
        2,
        129 + root.len() as u64,
        leaves.len() as u64,
        129 + root.len() as u64 + leaves.len() as u64,
        count,
        count,
        count,
        count,
    ];
    for (i, n) in fields.iter().enumerate() {
        header[8 + 8 * i..16 + 8 * i].copy_from_slice(&n.to_le_bytes());
    }
    header[96] = 1;
    header[97] = 1;
    header[98] = 1;
    header[99] = 2;
    header[100] = 0;
    header[101] = 8;
    let path = dir.path().join("input.pmtiles");
    let mut f = fs::File::create(&path).unwrap();
    for bytes in [&header[..], &root, meta, &leaves, &data] {
        f.write_all(bytes).unwrap();
    }
    drop(f);
    let input = Archive::open(&path).unwrap();
    assert_eq!(input.entries().unwrap().len(), count as usize);
    let object = write_object(&input, &entries, &dir.path().join("objects")).unwrap();
    let h = object["sha256"].as_str().unwrap();
    let output = std::sync::Arc::new(
        Archive::open(&dir.path().join("objects").join(format!("{h}.pmtiles"))).unwrap(),
    );
    let mut workers = Vec::new();
    for worker in 0..8 {
        let output = output.clone();
        workers.push(std::thread::spawn(move || {
            for id in (worker..count).step_by(8) {
                assert_eq!(output.tile(id).unwrap().unwrap(), [(id % 251) as u8]);
            }
        }));
    }
    for w in workers {
        w.join().unwrap();
    }
    assert_eq!(output.entries().unwrap().len(), entries.len());
    // Told not to block, a lookup never reads a leaf from disk: it declines, or answers
    // from memory with the same bytes.
    let cold = Archive::open(&dir.path().join("objects").join(format!("{h}.pmtiles"))).unwrap();
    let last = count - 1;
    let declined = cold.tile_if(last, false).unwrap_err();
    assert!(declined.is::<bushline_tiles::WouldBlock>());
    assert_eq!(cold.tile(last).unwrap().unwrap(), [(last % 251) as u8]);
    // With the leaf decoded and the page cached, the answer must come from memory, or warm
    // requests silently lose their fast path. tmpfs has no RWF_NOWAIT and always declines.
    match cold.tile_if(last, false) {
        Ok(bytes) => assert_eq!(bytes.unwrap(), [(last % 251) as u8]),
        Err(e) => assert!(e.is::<bushline_tiles::WouldBlock>() && on_tmpfs(dir.path())),
    }
}
fn on_tmpfs(path: &std::path::Path) -> bool {
    use std::os::unix::ffi::OsStrExt;
    let path = std::ffi::CString::new(path.as_os_str().as_bytes()).unwrap();
    let mut stat = std::mem::MaybeUninit::<libc::statfs>::uninit();
    // SAFETY: a NUL-terminated path and a buffer for the kernel to fill.
    let filled = unsafe { libc::statfs(path.as_ptr(), stat.as_mut_ptr()) } == 0;
    filled && unsafe { stat.assume_init() }.f_type == libc::TMPFS_MAGIC
}

#[test]
fn oversized_tile_entry_is_rejected_before_allocation() {
    let dir = tempfile::tempdir().unwrap();
    let length = bushline_tiles::archive::MAX_TILE_BYTES + 1;
    let root = encode(&[Entry {
        id: 0,
        offset: 0,
        length,
        run: 1,
    }]);
    let mut header = [0u8; 127];
    header[..8].copy_from_slice(b"PMTiles\x03");
    let data_offset = 127 + root.len() as u64;
    let fields = [127, root.len() as u64, data_offset, 0, data_offset, 0];
    let fields = fields.into_iter().chain([data_offset, length, 1, 1, 1]);
    for (i, n) in fields.enumerate() {
        header[8 + 8 * i..16 + 8 * i].copy_from_slice(&n.to_le_bytes());
    }
    (header[96], header[97], header[98], header[99]) = (1, 1, 1, 2);
    let path = dir.path().join("sparse.pmtiles");
    let mut f = fs::File::create(&path).unwrap();
    f.write_all(&header).unwrap();
    f.write_all(&root).unwrap();
    // Sparse: the declared tile section exists on disk without being written.
    f.set_len(data_offset + length).unwrap();
    drop(f);
    let archive = Archive::open(&path).unwrap();
    let error = archive.tile(0).unwrap_err().to_string();
    assert!(error.contains("tile entry exceeds limit"), "{error}");
}
