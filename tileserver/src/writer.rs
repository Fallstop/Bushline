use crate::{
    archive::{Archive, read},
    coords::zxy,
    directory::{Entry, encode},
};
use anyhow::{Result, ensure};
use sha2::{Digest, Sha256};
use std::{
    fs::{self, File},
    io::{Read, Seek, SeekFrom, Write},
    path::Path,
};

pub fn sync_dir(path: &Path) -> Result<()> {
    File::open(path)?.sync_all()?;
    Ok(())
}
pub fn atomic(path: &Path, bytes: &[u8]) -> Result<()> {
    let parent = path.parent().unwrap();
    fs::create_dir_all(parent)?;
    let tmp = parent.join(format!(".publish-{}", std::process::id()));
    let mut f = File::create(&tmp)?;
    f.write_all(bytes)?;
    f.sync_all()?;
    fs::rename(tmp, path)?;
    sync_dir(parent)
}
pub fn write_object(
    source: &Archive,
    entries: &[Entry],
    objects: &Path,
) -> Result<serde_json::Value> {
    ensure!(!entries.is_empty(), "empty archive");
    fs::create_dir_all(objects)?;
    let tmp = objects.join(format!(".assemble-{}", std::process::id()));
    let mut f = File::create(&tmp)?;
    let metadata = if source.header[99] == 1 {
        serde_json::to_vec(
            &serde_json::json!({"vector_layers": source.metadata()?["vector_layers"]}),
        )?
    } else {
        b"{}".to_vec()
    };
    let mut offset = 0;
    let mut dirs = Vec::new();
    let mut min = 31;
    let mut max = 0;
    let mut bounds = [180f64, 90f64, -180f64, -90f64];
    for e in entries {
        let (z, x, y) = zxy(e.id);
        let n = (1u64 << z) as f64;
        let lon = |x: u32| f64::from(x) / n * 360.0 - 180.0;
        let lat = |y: u32| {
            (std::f64::consts::PI * (1.0 - 2.0 * f64::from(y) / n))
                .sinh()
                .atan()
                .to_degrees()
        };
        bounds[0] = bounds[0].min(lon(x));
        bounds[1] = bounds[1].min(lat(y + 1));
        bounds[2] = bounds[2].max(lon(x + 1));
        bounds[3] = bounds[3].max(lat(y));
        min = min.min(z);
        max = max.max(z);
        dirs.push(Entry {
            id: e.id,
            offset,
            length: e.length,
            run: 1,
        });
        offset += e.length;
    }
    let mut root = encode(&dirs);
    let mut leaves = Vec::new();
    let mut chunk_size = 256;
    while root.len() > 16257 {
        leaves.clear();
        let mut pointers = Vec::new();
        for chunk in dirs.chunks(chunk_size) {
            let bytes = encode(chunk);
            pointers.push(Entry {
                id: chunk[0].id,
                offset: leaves.len() as u64,
                length: bytes.len() as u64,
                run: 0,
            });
            leaves.extend(bytes);
        }
        root = encode(&pointers);
        chunk_size *= 2;
        ensure!(
            chunk_size <= 524288,
            "directory fanout exceeds safety bound"
        );
    }
    ensure!(root.len() <= 16257, "archive needs a larger leaf fanout");
    let mut h = [0u8; 127];
    h[..8].copy_from_slice(b"PMTiles\x03");
    h[98] = source.header[98];
    h[99] = source.header[99];
    for (at, value) in [102, 106, 110, 114].into_iter().zip(bounds) {
        h[at..at + 4].copy_from_slice(&((value * 1e7).round() as i32).to_le_bytes());
    }
    h[119..123].copy_from_slice(&(((bounds[0] + bounds[2]) * 0.5e7).round() as i32).to_le_bytes());
    h[123..127].copy_from_slice(&(((bounds[1] + bounds[3]) * 0.5e7).round() as i32).to_le_bytes());
    let root_start = 127u64;
    let meta_start = root_start + root.len() as u64;
    let leaf_start = meta_start + metadata.len() as u64;
    let tile_start = leaf_start + leaves.len() as u64;
    let fields = [
        root_start,
        root.len() as u64,
        meta_start,
        metadata.len() as u64,
        leaf_start,
        leaves.len() as u64,
        tile_start,
        offset,
        entries.len() as u64,
        entries.len() as u64,
        entries.len() as u64,
    ];
    for (i, n) in fields.iter().enumerate() {
        h[8 + i * 8..16 + i * 8].copy_from_slice(&n.to_le_bytes());
    }
    h[96] = 1;
    h[97] = 1;
    h[100] = min;
    h[101] = max;
    h[118] = min;
    f.write_all(&h)?;
    f.write_all(&root)?;
    f.write_all(&metadata)?;
    f.write_all(&leaves)?;
    for e in entries {
        f.write_all(&read(
            &source.file,
            crate::archive::field(&source.header, 56) + e.offset,
            e.length,
        )?)?;
    }
    f.sync_all()?;
    drop(f);
    let mut file = File::open(&tmp)?;
    let mut digest = Sha256::new();
    let mut buf = [0u8; 65536];
    loop {
        let n = file.read(&mut buf)?;
        if n == 0 {
            break;
        }
        digest.update(&buf[..n]);
    }
    let hash = format!("{:x}", digest.finalize());
    let size = file.seek(SeekFrom::End(0))?;
    let dest = objects.join(format!("{hash}.pmtiles"));
    if dest.exists() {
        ensure!(
            fs::read(&dest)? == fs::read(&tmp)?,
            "existing object corrupt"
        );
        fs::remove_file(&tmp)?;
    } else {
        fs::rename(&tmp, dest)?;
        sync_dir(objects)?;
    }
    Ok(serde_json::json!({"sha256":hash,"bytes":size,"minzoom":min,"maxzoom":max}))
}
