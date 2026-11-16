//! Blocks written separately assemble into the pack `write` would make.

use topo_core::geom::{BBox, Pt};
use topo_core::path::Path;
use topo_core::scene::*;
use topo_core::style::{Blend, Rgba};
use topo_pack::{Grid, build, codec};

fn scene(x: f64) -> Scene {
    let poly = vec![vec![vec![Pt::new(x, 100.0), Pt::new(x + 500.0, 100.0), Pt::new(x + 500.0, 600.0)]]];
    let item = Item {
        z: 1,
        class: 0,
        blend: Blend::Normal,
        bbox: BBox::new(x, 100.0, x + 500.0, 600.0),
        prim: Prim::Fill { polys: poly, paint: Paint::Solid(Rgba([0, 0, 0, 255])) },
    };
    Scene { metres_per_mm: 50.0, fonts: vec!["Regular".into()], items: vec![item], ..Scene::default() }
}

fn glyphs(ids: &[u16]) -> Vec<GlyphSet> {
    vec![GlyphSet { units_per_em: 1000.0, glyphs: ids.iter().map(|id| (*id, Path::rect(0.0, 0.0, f64::from(*id), 10.0))).collect() }]
}

fn dir(name: &str) -> std::path::PathBuf {
    let d = std::env::temp_dir().join(format!("topo-pack-{name}-{}", std::process::id()));
    std::fs::create_dir_all(&d).unwrap();
    d
}

#[test]
fn blocks_assemble_into_the_same_pack_as_write() {
    let d = dir("assemble");
    let grid = Grid { origin: Pt::new(0.0, 0.0), tile_size: 1000.0 };
    let raw = |tx: i32| codec::encode_tile(&scene(tx as f64 * 1000.0), Pt::new(tx as f64 * 1000.0, 0.0));
    let style = |ids: &[u16]| codec::StyleBlock::of(&scene(0.0), glyphs(ids));
    // Blocks arrive in any order; the pack lists tiles by level, row, column.
    let a = d.join("a.blk");
    let b = d.join("b.blk");
    build::write_block(&a, &style(&[1, 2]), &[((0, 1, 0), build::compress(&raw(1)).unwrap()), ((2, 0, 0), build::compress(&raw(0)).unwrap())]).unwrap();
    build::write_block(&b, &style(&[2, 3]), &[((0, 0, 0), build::compress(&raw(0)).unwrap())]).unwrap();
    let out = d.join("pack.tpk");
    let made = build::assemble(&out, grid, &[a.clone(), b.clone()]).unwrap();
    let bytes = std::fs::read(&out).unwrap();
    assert_eq!(made.bytes, bytes.len() as u64);
    assert_eq!(made.levels.get(&0).map(|l| l.0), Some(2));
    let expected = topo_pack::write(grid, &style(&[1, 2, 3]), &[((0, 0, 0), raw(0)), ((0, 1, 0), raw(1)), ((2, 0, 0), raw(0))]).unwrap();
    assert_eq!(bytes, expected);

    // A truncated block or one with another style is refused.
    build::write_block(&b, &codec::StyleBlock { metres_per_mm: 25.0, ..style(&[2]) }, &[((0, 0, 0), build::compress(&raw(0)).unwrap())]).unwrap();
    assert!(build::assemble(&out, grid, &[a.clone(), b.clone()]).is_err());
    let len = std::fs::metadata(&a).unwrap().len();
    std::fs::OpenOptions::new().write(true).open(&a).unwrap().set_len(len - 1).unwrap();
    assert!(build::assemble(&out, grid, &[a]).is_err());
    std::fs::remove_dir_all(&d).unwrap();
}

#[test]
fn a_tile_in_two_blocks_is_refused() {
    let d = dir("dup");
    let style = codec::StyleBlock::of(&scene(0.0), glyphs(&[1]));
    let blob = build::compress(&codec::encode_tile(&scene(0.0), Pt::new(0.0, 0.0))).unwrap();
    let paths = [d.join("a.blk"), d.join("b.blk")];
    for p in &paths {
        build::write_block(p, &style, &[((0, 0, 0), blob.clone())]).unwrap();
    }
    assert!(build::assemble(&d.join("p.tpk"), Grid { origin: Pt::new(0.0, 0.0), tile_size: 1000.0 }, &paths).is_err());
    std::fs::remove_dir_all(&d).unwrap();
}
