//! A scene survives being cut into a tile, written to a pack and read back.

use topo_core::geom::{BBox, Pt};
use topo_core::ink::InkModel;
use topo_core::path::Path;
use topo_core::scene::*;
use topo_core::style::{Blend, Cap, Join, Rgba};
use topo_pack::{Grid, codec, tile};

const BLACK: Rgba = Rgba([0, 0, 0, 255]);
const BLUE: Rgba = Rgba([0, 139, 202, 255]);

fn scene() -> Scene {
    let stroke = |color, dash: Vec<f64>| StrokeStyle { color, width: 0.25, cap: Cap::Butt, join: Join::Round, dash, dash_offset: 0.0 };
    let item = |z, blend, prim| Item { z, class: 0, blend, bbox: BBox::new(-1e6, -1e6, 1e6, 1e6), prim };
    let square = vec![vec![vec![Pt::new(100.0, 100.0), Pt::new(900.0, 100.0), Pt::new(900.0, 900.0), Pt::new(100.0, 900.0)]]];
    let inks = InkModel::build(&[("black".into(), BLACK), ("blue".into(), BLUE)], [BLACK, BLUE], &[]);
    Scene {
        metres_per_mm: 50.0,
        symbols: vec![Symbol { parts: vec![SymbolPart { path: Path::circle(0.0, 0.0, 0.3), fill: Some(BLACK), even_odd: false, stroke: None }] }],
        fonts: vec!["Regular".into()],
        inks,
        items: vec![
            item(10, Blend::Normal, Prim::Fill { polys: square, paint: Paint::Solid(BLUE) }),
            // Two overprinted strokes of one style merge into one item.
            item(
                20,
                Blend::Multiply,
                Prim::Stroke { lines: vec![vec![Pt::new(0.0, 500.0), Pt::new(1000.0, 500.0)]], closed: false, stroke: stroke(BLUE, vec![]) },
            ),
            item(
                20,
                Blend::Multiply,
                Prim::Stroke { lines: vec![vec![Pt::new(500.0, 0.0), Pt::new(500.0, 1000.0)]], closed: false, stroke: stroke(BLUE, vec![]) },
            ),
            // A dashed line running across three tiles keeps its dash phase where it is cut.
            item(
                30,
                Blend::Normal,
                Prim::Stroke {
                    lines: vec![(0..=30).map(|i| Pt::new(-1000.0 + i as f64 * 100.0, 250.0)).collect()],
                    closed: false,
                    stroke: stroke(BLACK, vec![2.0, 1.0]),
                },
            ),
            item(
                40,
                Blend::Normal,
                Prim::Markers {
                    symbol: 0,
                    instances: vec![
                        Instance { at: Pt::new(250.5, 750.25), angle: 1.0, scale: 1.0 },
                        Instance { at: Pt::new(5000.0, 5000.0), angle: 0.0, scale: 1.0 },
                    ],
                },
            ),
            item(
                50,
                Blend::Erase,
                Prim::Glyphs {
                    font: 0,
                    color: BLACK,
                    halo: 0.3,
                    glyphs: vec![Glyph { id: 42, at: Pt::new(400.0, 400.0), angle: -0.5, size: 2.0, stretch: 0.9 }],
                },
            ),
        ],
        ..Scene::default()
    }
}

#[test]
fn pack_round_trip() {
    let grid = Grid { origin: Pt::new(0.0, 0.0), tile_size: 1000.0 };
    let full = scene();
    let bbox = grid.bbox(0, 0);
    let mut cut = tile::clip(&full, &bbox, 50.0);
    tile::compact(&mut cut);
    assert_eq!(cut.items.len(), 5, "the two blue strokes merged; nothing else did");

    let outlines = GlyphSet { units_per_em: 1000.0, glyphs: [(42u16, Path::rect(0.0, 0.0, 500.25, 700.0))].into_iter().collect() };
    let style = codec::StyleBlock::of(&full, vec![outlines.clone()]);
    let bytes = topo_pack::write(grid, &style, &[((0, 0, 0), codec::encode_tile(&cut, Pt::new(bbox.min_x, bbox.min_y)))]).unwrap();
    let header = topo_pack::read_header(&bytes).unwrap();
    assert_eq!(header.grid, grid);
    assert_eq!(*header.style.glyph_sets, vec![outlines]);
    let e = header.entry(0, 0, 0).unwrap();
    let back = header.tile(header.slice(&bytes, e).unwrap()).unwrap();

    assert_eq!(back.items.len(), cut.items.len());
    assert_eq!(back.inks.assign(BLUE), full.inks.assign(BLUE));
    let near = |a: Pt, b: Pt| a.dist(b) <= codec::STEP;
    for (a, b) in cut.items.iter().zip(&back.items) {
        assert_eq!((a.z, a.blend), (b.z, b.blend));
        match (&a.prim, &b.prim) {
            (Prim::Fill { polys: p, paint: x }, Prim::Fill { polys: q, paint: y }) => {
                assert_eq!(x, y);
                assert!(p.iter().flatten().flatten().zip(q.iter().flatten().flatten()).all(|(a, b)| near(*a, *b)));
            }
            (Prim::Stroke { lines: p, stroke: s, .. }, Prim::Stroke { lines: q, stroke: t, .. }) => {
                assert_eq!(p.len(), q.len());
                assert!(p.iter().flatten().zip(q.iter().flatten()).all(|(a, b)| near(*a, *b)));
                assert_eq!((s.color, s.dash.len()), (t.color, t.dash.len()));
                assert!((s.dash_offset - t.dash_offset).abs() < 1e-4);
            }
            (Prim::Markers { instances: p, .. }, Prim::Markers { instances: q, .. }) => {
                assert_eq!(q.len(), 1, "the marker outside the tile was dropped");
                assert!(near(p[0].at, q[0].at) && (p[0].angle - q[0].angle).abs() < 1e-3);
            }
            (Prim::Glyphs { halo: h, glyphs: p, .. }, Prim::Glyphs { halo: i, glyphs: q, .. }) => {
                assert_eq!((h, p[0].id, p[0].stretch), (i, q[0].id, q[0].stretch));
                assert!((p[0].angle - q[0].angle).abs() < 1e-3);
            }
            (a, b) => panic!("item kind changed: {a:?} vs {b:?}"),
        }
    }
    // The dashed line starts 1000 m (20 mm) before the tile; its kept run starts
    // one segment early, so its phase is 900 m = 18 mm along.
    let dashed = back.items.iter().find_map(|i| match &i.prim {
        Prim::Stroke { stroke, .. } if !stroke.dash.is_empty() => Some(stroke.dash_offset),
        _ => None,
    });
    assert_eq!(dashed, Some(18.0));
}

/// Every truncation and every single-byte corruption of a pack either decodes
/// or fails cleanly; nothing panics, and what decodes passes validation.
#[test]
fn damaged_packs_fail_cleanly() {
    let grid = Grid { origin: Pt::new(0.0, 0.0), tile_size: 1000.0 };
    let full = scene();
    let cut = tile::clip(&full, &grid.bbox(0, 0), 50.0);
    let style = codec::StyleBlock::of(&full, vec![GlyphSet { units_per_em: 1000.0, glyphs: Default::default() }]);
    let raw_tile = codec::encode_tile(&cut, Pt::new(0.0, 0.0));
    let raw_style = codec::encode_style(&style);
    for len in 0..raw_tile.len() {
        let _ = codec::decode_tile(&style, &raw_tile[..len]);
    }
    for len in 0..raw_style.len() {
        let _ = codec::decode_style(&raw_style[..len]);
    }
    for i in 0..raw_tile.len() {
        for flip in [0x01u8, 0x80, 0xff] {
            let mut bad = raw_tile.clone();
            bad[i] ^= flip;
            let _ = codec::decode_tile(&style, &bad);
        }
    }
    for i in 0..raw_style.len() {
        let mut bad = raw_style.clone();
        bad[i] ^= 0xff;
        let _ = codec::decode_style(&bad);
    }
    // A marker for a symbol the style does not have is refused.
    let mut wrong = full.clone();
    wrong.items = vec![Item {
        z: 0,
        class: 0,
        blend: Blend::Normal,
        bbox: BBox::new(0.0, 0.0, 1.0, 1.0),
        prim: Prim::Markers { symbol: 7, instances: vec![Instance { at: Pt::new(1.0, 1.0), angle: 0.0, scale: 1.0 }] },
    }];
    assert!(codec::decode_tile(&style, &codec::encode_tile(&wrong, Pt::new(0.0, 0.0))).is_err());
    // So are an empty tint raster (no GPU texture can be made from it) and a
    // stroke far wider than any map symbol (it would tessellate without bound).
    let mut empty = full.clone();
    empty.rasters = vec![RasterLayer { origin: Pt::new(0.0, 0.0), pixel: 10.0, width: 0, height: 0, data: Vec::new(), plate: 0 }];
    empty.items = vec![Item { z: 0, class: 0, blend: Blend::Multiply, bbox: BBox::new(0.0, 0.0, 1.0, 1.0), prim: Prim::Raster(0) }];
    assert!(codec::decode_tile(&style, &codec::encode_tile(&empty, Pt::new(0.0, 0.0))).is_err());
    let mut wide = full.clone();
    wide.items.retain(|i| matches!(i.prim, Prim::Stroke { .. }));
    for item in &mut wide.items {
        if let Prim::Stroke { stroke, .. } = &mut item.prim {
            stroke.width = 1e6;
        }
    }
    assert!(codec::decode_tile(&style, &codec::encode_tile(&wide, Pt::new(0.0, 0.0))).is_err());
    // A tile entry pointing past the end of the pack is an error, not a panic.
    let bytes = topo_pack::write(grid, &style, &[((0, 0, 0), raw_tile)]).unwrap();
    let header = topo_pack::read_header(&bytes).unwrap();
    assert!(header.slice(&bytes[..bytes.len() - 1], header.entry(0, 0, 0).unwrap()).is_err());
    assert!(topo_pack::read_header(&bytes[..topo_pack::header_len(&bytes).unwrap() - 1]).is_err());
    // A view over far too many tiles is refused rather than enumerated.
    assert!(grid.cover(&BBox::new(0.0, 0.0, 1e9, 1e9)).is_none());
}

/// One byte of block can declare a list tens of bytes large once decoded.
/// Decoding charges each list before building it, so the block is refused
/// while small rather than after it has been inflated.
#[test]
fn a_block_that_inflates_is_refused() {
    let style = codec::StyleBlock::of(&scene(), vec![GlyphSet { units_per_em: 1000.0, glyphs: Default::default() }]);
    let mut w = topo_pack::wire::Writer::default();
    w.buf.extend_from_slice(b"TPT1");
    w.f64(0.0);
    w.f64(0.0);
    w.uint(0); // rasters
    w.uint(1); // items
    w.int(0); // z
    w.buf.push(0); // an overprinted solid fill
    w.buf.extend_from_slice(&BLACK.0);
    let empty_polygons = 8 << 20;
    w.uint(empty_polygons);
    w.buf.resize(w.buf.len() + empty_polygons as usize, 0);
    let err = codec::decode_tile(&style, &w.buf).unwrap_err();
    assert!(err.to_string().contains("more than a renderer should hold"), "{err}");
}

#[test]
fn raster_samples_survive_tile_and_pack_round_trip() {
    let mut full = scene();
    let mut seed = 0x1234_5678u32;
    for (width, height) in [(1, 1), (1, 127), (127, 1), (17, 31), (256, 3)] {
        for pattern in 0..4 {
            let data: Vec<u8> = (0..width * height)
                .map(|i| match pattern {
                    0 => 255,
                    1 => (i % 256) as u8,
                    2 => {
                        if i % 2 == 0 {
                            0
                        } else {
                            255
                        }
                    }
                    _ => {
                        seed ^= seed << 13;
                        seed ^= seed >> 17;
                        seed ^= seed << 5;
                        seed as u8
                    }
                })
                .collect();
            full.rasters = vec![RasterLayer { origin: Pt::new(0.0, 0.0), pixel: 10.0, width, height, data: data.clone(), plate: 0 }];
            let style = codec::StyleBlock::of(&full, vec![GlyphSet { units_per_em: 1000.0, glyphs: Default::default() }]);
            let raw = codec::encode_tile(&full, Pt::new(0.0, 0.0));
            let back = codec::decode_tile(&style, &raw).unwrap();
            assert_eq!(back.rasters[0].data, data);
            let grid = Grid { origin: Pt::new(0.0, 0.0), tile_size: 1000.0 };
            let pack = topo_pack::write(grid, &style, &[((0, 0, 0), raw)]).unwrap();
            let head = topo_pack::read_header(&pack).unwrap();
            let back = head.tile(head.slice(&pack, &head.tiles[0]).unwrap()).unwrap();
            assert_eq!(back.rasters[0].data, data);
        }
    }
}

#[test]
fn malformed_raster_dimensions_are_rejected_before_prediction() {
    let full = scene();
    let style = codec::StyleBlock::of(&full, vec![GlyphSet { units_per_em: 1000.0, glyphs: Default::default() }]);
    for (width, height, data) in [(0, 1, vec![1]), (1, 0, vec![1]), (2, 2, vec![1; 3]), (1, 1, vec![1; 2]), (2049, 1, vec![1; 2049])] {
        let mut w = topo_pack::wire::Writer::default();
        w.buf.extend_from_slice(b"TPT1");
        w.f64(0.0);
        w.f64(0.0);
        w.uint(1);
        w.f64(0.0);
        w.f64(0.0);
        w.f64(10.0);
        w.uint(width);
        w.uint(height);
        w.u8(0);
        w.bytes(&data);
        w.uint(0);
        assert!(codec::decode_tile(&style, &w.buf).is_err());
    }
}
