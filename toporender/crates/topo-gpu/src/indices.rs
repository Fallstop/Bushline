//! A tile can have a million vertices but each run of triangles tends to
//! use a small neighbourhood of them. Rebase runs onto a slice of the
//! vertex buffer, so the index buffer can be half the size even on WebGL2
//! (which has no base-vertex draw). Triangle order never changes.

use std::ops::Range;

const BLOCK: usize = 3 * 256;

/// From this index onward, vertex numbers are relative to `base`.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct IndexWindow {
    pub first: u32,
    pub base: u32,
}

/// Empty windows mean ordinary u32 indices. Keep 0xffff unused: WebGL2
/// treats the largest index as a primitive restart.
#[derive(Default)]
pub struct ShortIndices {
    pub windows: Vec<IndexWindow>,
    data: Vec<u16>,
}

impl IndexWindow {
    pub const LIMIT: usize = 128;
}

impl ShortIndices {
    /// Use short indices only if every triangle fits and rebasing does
    /// not turn an unusual mesh into thousands of extra draw calls.
    pub fn new(indices: &[u32]) -> Self {
        if indices.is_empty() || !indices.len().is_multiple_of(3) {
            return Self::default();
        }
        let mut windows = Vec::new();
        let (mut lo, mut hi) = (u32::MAX, 0);
        let mut first = 0;
        // Reducing a block at a time lets the compiler vectorise the scan.
        // Only a block crossing two distant groups needs a finer test.
        for (block, chunk) in indices.chunks(BLOCK).enumerate() {
            let min = *chunk.iter().min().unwrap();
            let max = *chunk.iter().max().unwrap();
            let limit = u16::MAX as u32;
            if hi.max(max) - lo.min(min) < limit {
                (lo, hi) = (lo.min(min), hi.max(max));
                continue;
            }
            for (i, tri) in chunk.as_chunks::<3>().0.iter().enumerate() {
                let a = tri[0].min(tri[1]).min(tri[2]);
                let b = tri[0].max(tri[1]).max(tri[2]);
                if b - a >= limit {
                    return Self::default();
                }
                if hi.max(b) - lo.min(a) >= limit {
                    if windows.len() >= IndexWindow::LIMIT - 1 {
                        return Self::default();
                    }
                    windows.push(IndexWindow { first, base: lo });
                    first = (block * BLOCK + i * 3) as u32;
                    (lo, hi) = (a, b);
                } else {
                    (lo, hi) = (lo.min(a), hi.max(b));
                }
            }
        }
        windows.push(IndexWindow { first, base: lo });
        // All buffer writes, including the last slice, are multiples of 4.
        let mut data = Vec::with_capacity(indices.len().next_multiple_of(2));
        for (i, w) in windows.iter().enumerate() {
            let end = windows.get(i + 1).map_or(indices.len(), |next| next.first as usize);
            data.extend(indices[w.first as usize..end].iter().map(|&v| (v - w.base) as u16));
        }
        if !data.len().is_multiple_of(2) {
            data.push(0);
        }
        Self { windows, data }
    }

    /// The aligned bytes to transfer, falling back to the original indices.
    pub fn bytes<'a>(&'a self, original: &'a [u32]) -> &'a [u8] {
        if self.windows.is_empty() { bytemuck::cast_slice(original) } else { bytemuck::cast_slice(&self.data) }
    }
}

/// Split only where the vertex binding changes. Work budgeting is in
/// logical commands, independent of index layout and draw call count.
pub(crate) fn ranges(windows: &[IndexWindow], range: Range<u32>, mut draw: impl FnMut(u32, Range<u32>)) {
    if windows.is_empty() {
        return draw(0, range);
    }
    let mut start = range.start;
    let mut i = windows.partition_point(|w| w.first <= start) - 1;
    while start < range.end {
        let next = windows.get(i + 1).map_or(range.end, |w| w.first.min(range.end));
        draw(windows[i].base, start..next);
        start = next;
        i += 1;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn triangle_runs_round_trip_across_block_and_draw_boundaries() {
        // Move back to low vertex numbers part way through a block, then
        // up again. The first triangle uses the largest safe index.
        let mut indices = [70000, 135534, 70001].repeat(BLOCK / 3 + 1);
        indices.extend([5, 3, 4, 0, 2, 1, 130001, 130000, 130002, 130010, 130011, 130012]);
        let short = ShortIndices::new(&indices);
        let cut = BLOCK as u32 + 3;
        assert_eq!(short.windows, [IndexWindow { first: 0, base: 70000 }, IndexWindow { first: cut, base: 0 }, IndexWindow { first: cut + 6, base: 130000 },]);
        assert!(!short.data.contains(&u16::MAX));
        assert_eq!(short.data.len(), indices.len() + 1);
        assert_eq!(short.bytes(&indices).len() % 4, 0);
        let mut recovered = Vec::new();
        for cmd in [0..3, 3..cut + 6, cut + 6..indices.len() as u32] {
            ranges(&short.windows, cmd, |base, range| {
                assert!(range.len().is_multiple_of(3));
                recovered.extend(range.map(|i| u32::from(short.data[i as usize]) + base));
            });
        }
        assert_eq!(indices, recovered);
    }

    #[test]
    fn wide_triangle_or_excessive_switching_keeps_u32() {
        let alternating = [0, 1, 2, 100000, 100001, 100002].repeat(IndexWindow::LIMIT / 2 + 1);
        for indices in [&[0, 1, 65535][..], &alternating[..]] {
            let short = ShortIndices::new(indices);
            assert!(short.windows.is_empty());
            assert_eq!(short.bytes(indices), bytemuck::cast_slice::<_, u8>(indices));
            let mut calls = vec![];
            ranges(&short.windows, 0..indices.len() as u32, |base, range| calls.push((base, range)));
            assert_eq!(calls, [(0, 0..indices.len() as u32)]);
        }
    }
}
