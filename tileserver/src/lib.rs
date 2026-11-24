pub mod archive;
pub mod assemble;
pub mod cells;
pub mod compat;
pub mod coords;
pub mod datasets;
pub mod directory;
pub mod gc;
pub mod http;
pub mod routes;
pub mod snapshot;
pub mod store;
pub mod writer;

pub fn hash(bytes: &[u8]) -> String {
    use sha2::{Digest, Sha256};
    format!("{:x}", Sha256::digest(bytes))
}
/// Exclusive writer lock on a store, held by publication and garbage collection so they never interleave.
pub fn writer_lock(store: &std::path::Path) -> anyhow::Result<std::fs::File> {
    std::fs::create_dir_all(store)?;
    let f = std::fs::File::create(store.join(".writer.lock"))?;
    f.lock()?;
    Ok(f)
}
pub fn valid_id(s: &str) -> bool {
    !s.is_empty()
        && s.len() <= 64
        && s.bytes().enumerate().all(|(i, b)| {
            b.is_ascii_lowercase() || b.is_ascii_digit() || (i > 0 && b"._-".contains(&b))
        })
}
pub fn valid_hash(s: &str) -> bool {
    s.len() == 64
        && s.bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}
