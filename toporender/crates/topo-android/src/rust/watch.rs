//! The watch's tiles, which only the Blood renderer draws. Here every pack is one that they cannot be drawn from, and the
//! app then says that it does not have them.

pub(crate) fn open(_head: &[u8]) -> u64 {
    0
}

pub(crate) fn close(_kit: u64) {}

pub(crate) fn begin(_kit: u64, _level: u32) -> bool {
    false
}

pub(crate) fn needs(_kit: u64, _x: u32, _y: u32) -> Vec<[i32; 2]> {
    Vec::new()
}

pub(crate) fn add(_kit: u64, _x: i32, _y: i32, _block: &[u8]) -> i32 {
    0
}

pub(crate) fn tile(_kit: u64, _x: u32, _y: u32) -> Option<Vec<u8>> {
    None
}
