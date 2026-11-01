use bushline_tiles::{
    archive::Archive,
    directory::{Entry, encode},
    writer::write_object,
};
use std::{fs, io::Write};
#[test]
fn leaf_directories_and_concurrent_positional_reads() {
    let dir = tempfile::tempdir().unwrap();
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
}
