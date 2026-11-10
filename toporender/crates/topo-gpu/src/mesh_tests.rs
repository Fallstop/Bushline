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
