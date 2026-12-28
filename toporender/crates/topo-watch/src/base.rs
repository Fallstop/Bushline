//! The base: what a phone keeps of the map for the whole country. The wide levels are the map's own
//! blocks. The close ones, which the phone draws from Topo50, have only the names.

use crate::grid::BLOCK;
use crate::pack::{self, Layer, Reader};
use anyhow::{Context, Result, ensure};
use std::path::Path;

/// Metres per pixel from which the map is whole.
const WHOLE: u32 = 32;
const TILES: usize = (BLOCK * BLOCK) as usize;

/// Makes the base from a finished map. Nothing is drawn again. Returns its length.
pub fn make(map: &Path, out: &Path) -> Result<u64> {
    let map = Reader::open(map)?;
    ensure!(map.about["what"] == "map", "a base is made from a map, not from {}", map.about["what"]);
    let mut layers = Vec::new();
    for l in map.layers()? {
        let mut layer = Layer { unit: l.unit, blocks: Default::default() };
        map.each(&l, |at, block| {
            let kept = if l.unit >= WHOLE { block.to_vec() } else { names(block) };
            if !kept.is_empty() {
                layer.blocks.insert(at, kept);
            }
        })?;
        layers.push(layer);
    }
    let sources: Vec<&str> = map.about["sources"].as_array().into_iter().flatten().filter_map(|s| s.as_str()).collect();
    pack::save(out, "base", map.about["built"].as_str().context("the map has no date")?, &sources, &layers)
}

/// A block of the map without its pixels. Empty if there is no name in it.
fn names(block: &[u8]) -> Vec<u8> {
    let u16_at = |i: usize| u16::from_le_bytes([block[i], block[i + 1]]) as usize;
    let (mut lengths, mut tiles) = (Vec::new(), Vec::new());
    let mut at = TILES * 2;
    for i in 0..TILES {
        let tile = &block[at..at + u16_at(i * 2)];
        let labels = if tile.is_empty() { tile } else { &tile[2 + u16_at(at)..] };
        let start = tiles.len();
        if !labels.is_empty() {
            tiles.extend([0, 0]);
            tiles.extend(labels);
        }
        lengths.extend(((tiles.len() - start) as u16).to_le_bytes());
        at += tile.len();
    }
    if tiles.is_empty() {
        return tiles;
    }
    lengths.extend(tiles);
    lengths
}

#[cfg(test)]
mod tests {
    use super::*;

    fn block(tiles: &[(usize, &[u8], &[u8])]) -> Vec<u8> {
        let mut parts = vec![Vec::new(); TILES];
        for (i, coded, labels) in tiles {
            parts[*i] = [&(coded.len() as u16).to_le_bytes(), *coded, *labels].concat();
        }
        parts.iter().flat_map(|p| (p.len() as u16).to_le_bytes()).chain(parts.concat()).collect()
    }

    #[test]
    fn close_levels_keep_the_names_and_wide_ones_everything() {
        let full = block(&[(0, b"pixels", b""), (3, b"more", b"a hut"), (15, b"yet more", b"a peak and a saddle")]);
        let bare = block(&[(1, b"pixels", b"")]);
        let layers: Vec<Layer> =
            [4, 16, 32].map(|unit| Layer { unit, blocks: [((70, 40), full.clone()), ((70, 41), bare.clone()), ((3, 3), bare.clone())].into() }).into();
        let dir = std::env::temp_dir().join(format!("topo-watch-base-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let (map, out) = (dir.join("map.tpk"), dir.join("base.tpk"));
        pack::save(&map, "map", "2026-12-28", &["LINZ", "DOC"], &layers).unwrap();
        assert_eq!(make(&map, &out).unwrap(), std::fs::metadata(&out).unwrap().len());
        let base = Reader::open(&out).unwrap();
        let again = make(&out, &map);
        std::fs::remove_dir_all(&dir).unwrap();

        assert!(again.is_err());
        assert_eq!((&base.about["what"], &base.about["built"]), (&"base".into(), &"2026-12-28".into()));
        assert_eq!(base.about["sources"], serde_json::json!(["LINZ", "DOC"]));
        for (l, was) in base.layers().unwrap().iter().zip(&layers) {
            let mut held = std::collections::BTreeMap::new();
            base.each(l, |at, b| assert!(held.insert(at, b.to_vec()).is_none())).unwrap();
            let names = [((70, 40), block(&[(3, b"", b"a hut"), (15, b"", b"a peak and a saddle")]))].into();
            assert_eq!((l.unit, held), (was.unit, if l.unit == 32 { was.blocks.clone() } else { names }));
        }
    }
}
