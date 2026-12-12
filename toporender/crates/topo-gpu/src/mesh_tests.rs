//! Tests for `mesh::build`.

use super::*;
use topo_core::ink::InkModel;
use topo_core::scene::Item;

const BLACK: Rgba = Rgba([0, 0, 0, 255]);

fn scene(items: Vec<Item>) -> Scene {
    let inks = InkModel::build(&[("black".into(), BLACK)], [BLACK], &[]);
    Scene { metres_per_mm: 50.0, inks, items, ..Scene::default() }
}

fn fill(polys: Vec<Vec<Vec<Pt>>>, blend: Blend) -> Item {
    Item { z: 0, class: 0, blend, bbox: BBox::new(-1e9, -1e9, 1e9, 1e9), prim: Prim::Fill { polys, paint: Paint::Solid(BLACK) } }
}

#[test]
fn overprints_batch_and_knock_outs_stay_ordered() {
    let square = |x: f64| vec![vec![Pt::new(x, 0.0), Pt::new(x + 10.0, 0.0), Pt::new(x + 10.0, 10.0), Pt::new(x, 10.0)]];
    let s = scene(vec![
        fill(vec![square(0.0)], Blend::Multiply),
        fill(vec![square(20.0)], Blend::Normal),
        fill(vec![square(40.0)], Blend::Multiply),
        fill(vec![square(60.0)], Blend::Multiply),
    ]);
    let mesh = build(&s, Pt::new(0.0, 0.0), None).unwrap();
    // Overprint, then the knock-out, then the two later overprints as one draw.
    let modes: Vec<(u8, u32)> = mesh.cmds.iter().map(|c| (c.mode, c.count)).collect();
    assert_eq!(modes, vec![(0, 6), (1, 6), (0, 12)]);
}

#[test]
fn a_shape_that_tessellates_without_bound_fails_the_tile() {
    // Two interleaved combs: every tooth of one crosses every tooth of the
    // other, so the fill has millions of crossings from a few thousand points.
    let comb = |flip: bool| -> Vec<Pt> {
        let mut ring = Vec::new();
        for i in 0..1500 {
            let (a, b) = (i as f64 * 2.0, if i % 2 == 0 { 0.0 } else { 3000.0 });
            ring.push(if flip { Pt::new(b, a) } else { Pt::new(a, b) });
        }
        ring
    };
    let s = scene(vec![fill(vec![vec![comb(false), comb(true)]], Blend::Multiply)]);
    assert!(build(&s, Pt::new(0.0, 0.0), None).is_err());
}

/// The comb again, but under the size caps' radar: what stops it is the clock.
#[test]
fn a_build_stops_at_its_deadline() {
    let comb = |flip: bool| -> Vec<Pt> {
        (0..1500).map(|i| (i as f64 * 2.0, if i % 2 == 0 { 0.0 } else { 3000.0 })).map(|(a, b)| if flip { Pt::new(b, a) } else { Pt::new(a, b) }).collect()
    };
    let s = scene(vec![fill(vec![vec![comb(false), comb(true)]], Blend::Multiply)]);
    let start = web_time::Instant::now();
    assert!(build_until(&s, Pt::new(0.0, 0.0), None, start + std::time::Duration::from_millis(50)).is_err());
    // Not exact: the clock is read every few hundred vertices.
    assert!(start.elapsed() < std::time::Duration::from_millis(500), "took {:?}", start.elapsed());
}

fn labels(items: Vec<Item>) -> Scene {
    let square = topo_core::path::Path(vec![
        Seg::Move(Pt::new(0.0, 0.0)),
        Seg::Line(Pt::new(500.0, 0.0)),
        Seg::Line(Pt::new(500.0, 700.0)),
        Seg::Line(Pt::new(0.0, 700.0)),
        Seg::Close,
    ]);
    let set = topo_core::scene::GlyphSet { units_per_em: 1000.0, glyphs: [(1, square)].into_iter().collect() };
    Scene { glyph_sets: std::sync::Arc::new(vec![set]), ..scene(items) }
}

fn label(x: f64) -> Item {
    let glyphs = vec![topo_core::scene::Glyph { id: 1, at: Pt::new(x, 0.0), angle: 0.0, size: 2.0, stretch: 1.0 }];
    Item { z: 0, class: 0, blend: Blend::Multiply, bbox: BBox::new(-1e9, -1e9, 1e9, 1e9), prim: Prim::Glyphs { font: 0, color: BLACK, halo: 0.2, glyphs } }
}

#[test]
fn consecutive_label_halos_share_one_erase() {
    let kinds = |s: &Scene| build(s, Pt::new(0.0, 0.0), None).unwrap().cmds.iter().map(|c| (c.kind, c.mode)).collect::<Vec<_>>();
    // Three labels in a row: every halo erases first, then all their type prints.
    assert_eq!(kinds(&labels(vec![label(0.0), label(500.0), label(1000.0)])), vec![(CmdKind::Tris, 2), (CmdKind::Tris, 0)]);
    // A mark between two labels must still be erased by the second halo.
    let square = vec![vec![Pt::new(0.0, 0.0), Pt::new(10.0, 0.0), Pt::new(10.0, 10.0), Pt::new(0.0, 10.0)]];
    let between = labels(vec![label(0.0), fill(vec![square], Blend::Multiply), label(500.0)]);
    assert_eq!(kinds(&between), vec![(CmdKind::Tris, 2), (CmdKind::Tris, 0), (CmdKind::Tris, 2), (CmdKind::Tris, 0)]);
}

fn stroke(lines: Vec<Vec<Pt>>, closed: bool, blend: Blend, dash: Vec<f64>) -> Item {
    let stroke = StrokeStyle { color: BLACK, width: 0.3, cap: Cap::Butt, join: Join::Round, dash, dash_offset: 0.25 };
    Item { z: 0, class: 0, blend, bbox: BBox::EMPTY, prim: Prim::Stroke { lines, closed, stroke } }
}

#[test]
fn solid_paths_keep_caps_closed_edges_and_command_order() {
    let p = |x| Pt::new(x, 0.0);
    let lines = vec![vec![], vec![p(-1e9)], vec![p(0.0), p(1.0), p(1.0)], vec![p(2.0), p(3.0)]];
    let s = scene(vec![
        stroke(lines, false, Blend::Multiply, vec![]),
        stroke(vec![vec![p(4.0), p(5.0)]], false, Blend::Multiply, vec![]),
        stroke(vec![vec![], vec![p(0.0)], vec![p(6.0), p(7.0)]], true, Blend::Normal, vec![]),
        stroke(vec![vec![p(8.0), p(9.0)]], false, Blend::Erase, vec![]),
    ]);
    let mesh = build(&s, p(0.0), None).unwrap();
    assert!(mesh.quant[0] < 0.001, "a singleton of an open path must not widen the grid");
    let cmds: Vec<_> = mesh.cmds.iter().map(|c| (c.mode, c.start, c.count)).collect();
    assert_eq!(cmds, [(0, 0, 4), (1, 4, 3), (2, 7, 1)]);
    let caps: Vec<_> = mesh.lines.iter().map(|s| s.style >> 16).collect();
    assert_eq!(caps, [1, 2, 3, 3, 0, 0, 0, 3]);
    assert!(mesh.lines.iter().all(|s| s.dist0 == 0.0 && s.width == 0.3));
    assert_eq!(mesh.lines[0].p1, mesh.lines[1].p0);
    assert_eq!(mesh.lines[5].p0, mesh.lines[6].p1);
    assert_eq!(mesh.lines[5].p1, mesh.lines[6].p0);
}

#[test]
fn clipping_counts_only_visible_segments_but_dashes_include_the_hidden_length() {
    // Reach extends this tile by 50 m on each side. At 50 m/mm the dash
    // starts three mm further on, across one hidden edge and part of another.
    let p = |x| Pt::new(x, 20.0);
    let paths = vec![vec![p(-200.0), p(-100.0), p(50.0), p(600.0)], vec![p(50.0), p(60.0)]];
    let s = scene(vec![stroke(paths, false, Blend::Normal, vec![2.0, 1.0])]);
    let mesh = build(&s, Pt::new(0.0, 0.0), Some(BBox::new(0.0, 0.0, 400.0, 400.0))).unwrap();
    assert_eq!(mesh.cmds[0].count, 3);
    assert_eq!(mesh.dashes, [[2.0, 1.0, 2.0, 1.0]]);
    let lines: Vec<_> = mesh.lines.iter().map(|l| (l.style >> 16, l.dist0)).collect();
    assert_eq!(lines, [(4, 3.25), (4, 5.25), (7, 0.25)]);
    let x = |q: [u16; 2]| f32::from(q[0]) * mesh.quant[0] + mesh.quant[1];
    assert_eq!((x(mesh.lines[0].p0), x(mesh.lines[1].p1)), (-50.0, 450.0));
}

#[test]
fn a_label_prints_with_the_same_fill_vertices_as_its_erase() {
    let s = labels(vec![label(0.0)]);
    let m = build(&s, Pt::new(0.0, 0.0), None).unwrap();
    let fill = &m.cmds[1];
    let (start, n) = (fill.start as usize, fill.count as usize);
    assert_eq!(n, 6);
    assert_eq!(m.indices[start - n..start], m.indices[start..start + n]);
    let mut white = label(100.0);
    white.blend = Blend::Normal;
    if let Prim::Glyphs { color, .. } = &mut white.prim {
        *color = Rgba([255; 4]);
    }
    let m = build(&labels(vec![white]), Pt::new(0.0, 0.0), None).unwrap();
    assert_eq!(m.cmds.len(), 1);
    assert_eq!((m.cmds[0].mode, m.cmds[0].count), (1, 6));
}
