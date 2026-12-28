//! What the Topo50 style tells the watch and print hides, as it comes out of a pack. The watch's
//! renderer depends on it: see "What print hides" in style/README.md before changing it.

use anyhow::Result;
use std::collections::BTreeMap;
use topo_core::build::{Inputs, build_scene};
use topo_core::expr::Value;
use topo_core::geom::{BBox, Geometry, Pt};
use topo_core::scene::*;
use topo_core::style::{Blend, Rgba, Style};
use topo_pack::{Grid, codec, overview, tile};

const GRID: Grid = Grid { origin: Pt { x: 0.0, y: 0.0 }, tile_size: 4000.0 };
const LAND: Rgba = Rgba([0xf1, 0x91, 0, 255]);
const ON_ICE: Rgba = Rgba([0, 0x8b, 0xca, 255]);
const UNSEEN: Rgba = Rgba([255, 255, 255, 0]);
const ICE: Rgba = Rgba([0, 255, 255, 0]);

/// Elevation and the width that tells it.
const CONTOURS: [(f64, f64); 9] =
    [(1000.0, 0.2603), (0.0, 0.2603), (1500.0, 0.2602), (1200.0, 0.2601), (1100.0, 0.26), (300.0, 0.26), (1040.0, 0.1301), (80.0, 0.1301), (1060.0, 0.13)];
const RIVERS: [(Option<&str>, f64); 3] = [(Some("Dart River/Te Awa Whakatipu"), 0.2602), (Some("Emily Creek"), 0.2601), (None, 0.26)];
const COVER: [&str; 5] = ["scree", "moraine", "shingle", "sand", "ice"];

/// Each contour runs east on a line of its own, is on ice from 2000 m, and passes under a number at 1000 and at 3000 m.
/// North of them are the rivers, and then a row of squares of land cover.
struct Ground;

fn text(s: &str) -> Value {
    Value::Text(s.into())
}

fn line(row: usize) -> Geometry {
    Geometry::Lines(vec![vec![Pt::new(0.0, row as f64 * 100.0 + 50.0), Pt::new(4000.0, row as f64 * 100.0 + 50.0)]])
}

fn square(x: f64, y: f64, w: f64, h: f64) -> Geometry {
    Geometry::Polygons(vec![vec![vec![Pt::new(x, y), Pt::new(x + w, y), Pt::new(x + w, y + h), Pt::new(x, y + h), Pt::new(x, y)]]])
}

impl FeatureSource for Ground {
    fn query(&mut self, _: &str, table: &str, _: BBox) -> Result<Table> {
        let (columns, rows): (&[&str], Vec<(Geometry, Vec<Value>)>) = match table {
            "contour" => {
                let formation = |i: usize| if i.is_multiple_of(2) { Value::Null } else { text("depression") };
                let told = CONTOURS.iter().enumerate().map(|(i, c)| (line(i), vec![Value::Num(c.0), Value::Null, formation(i)]));
                let between = (line(CONTOURS.len()), vec![Value::Num(1010.0), text("supplementary"), Value::Null]);
                (&["elevation", "designation", "formation"], told.chain([between]).collect())
            }
            "nztopo50_carto_symbol" => {
                let number = |i: usize| {
                    (
                        Geometry::Points([1000.0, 3000.0].map(|x| Pt::new(x, i as f64 * 100.0 + 50.0)).to_vec()),
                        vec![text("contour_number"), text("1000"), Value::Num(0.0)],
                    )
                };
                (&["type", "label", "orientation"], (0..=CONTOURS.len()).map(number).collect())
            }
            "water_line" => {
                let river = |(i, r): (usize, &(Option<&str>, f64))| (line(20 + i), vec![text("river"), r.0.map_or(Value::Null, text)]);
                (&["type", "name"], RIVERS.iter().enumerate().map(river).collect())
            }
            "landcover" => {
                let cover = |(i, t): (usize, &&str)| {
                    let (x, ice) = (i as f64 * 500.0, *t == "ice");
                    (if ice { square(x, 0.0, 2000.0, 1000.0) } else { square(x, 3000.0, 400.0, 400.0) }, vec![text(t)])
                };
                (&["type"], COVER.iter().enumerate().map(cover).collect())
            }
            _ => unreachable!("{table}"),
        };
        Ok(Table { columns: columns.iter().map(|c| c.to_string()).collect(), rows: rows.into_iter().map(|(geom, values)| Feature { geom, values }).collect() })
    }
}

impl RasterSource for Ground {
    fn load(&mut self, _: &str, _: BBox) -> Result<Option<TintData>> {
        Ok(None)
    }
}

/// The ground above through the style and a pack, as a reader finds it.
fn told() -> Scene {
    let mut style = Style::load_dir(&std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../style/topo50")).unwrap();
    style.fonts.clear();
    let ids = ["relief_contour", "relief_contour_under", "relief_contour_ice", "water_line", "land_cover"];
    let only = |id: &str| ids.contains(&id);
    let svg = |_: &_| Ok(Symbol::default());
    let bbox = GRID.bbox(0, 0);
    let inputs = Inputs { source: &mut Ground, rasters: &mut Ground, svg: &svg, fonts: &BTreeMap::new(), only: Some(&only) };
    let mut scene = tile::clip(&build_scene(&style, bbox, inputs).unwrap(), &bbox, 0.0);
    tile::compact(&mut scene);
    let block = codec::encode_tile(&scene, Pt::new(0.0, 0.0));
    let bytes = topo_pack::write(GRID, &codec::StyleBlock::of(&scene, vec![]), &[((0, 0, 0), block)]).unwrap();
    let header = topo_pack::read_header(&bytes).unwrap();
    header.tile(header.slice(&bytes, header.entry(0, 0, 0).unwrap()).unwrap()).unwrap()
}

/// Lines at `z`: where they start and end, their colour, their width and whether they are dashed.
fn lines(scene: &Scene, z: i32) -> Vec<(Pt, Pt, Rgba, f64, bool)> {
    let strokes =
        scene.items.iter().filter(|i| i.z == z).filter_map(|i| if let Prim::Stroke { lines, stroke, .. } = &i.prim { Some((lines, stroke)) } else { None });
    let mut out: Vec<_> = strokes.flat_map(|(l, s)| l.iter().map(|l| (l[0], l[l.len() - 1], s.color, s.width, !s.dash.is_empty()))).collect();
    out.sort_by(|a, b| (a.0.y, a.0.x).partial_cmp(&(b.0.y, b.0.x)).unwrap());
    out
}

fn is(width: f64, told: f64) -> bool {
    (width - told).abs() < 0.00005
}

#[test]
fn a_contour_says_what_it_is_a_multiple_of_on_ice_and_under_its_number() {
    let scene = told();
    let all = lines(&scene, 200);
    for (row, (elevation, width)) in CONTOURS.iter().enumerate() {
        let parts: Vec<_> = all.iter().filter(|l| l.0.y == row as f64 * 100.0 + 50.0).collect();
        assert_eq!(parts.iter().map(|p| p.2).collect::<Vec<_>>(), [LAND, UNSEEN, LAND, ON_ICE, UNSEEN, ON_ICE], "{elevation} m");
        assert!(parts.iter().all(|p| is(p.3, *width) && !p.4), "{elevation} m: {parts:?}");
        assert!(parts.windows(2).all(|p| p[0].1 == p[1].0) && parts[0].0.x == 0.0 && parts[5].1.x == 4000.0, "{elevation} m: {parts:?}");
    }
    let between: Vec<_> = all.iter().filter(|l| l.0.y == CONTOURS.len() as f64 * 100.0 + 50.0).map(|l| (l.2, l.4)).collect();
    assert_eq!(between, [(LAND, true), (LAND, true), (ON_ICE, false), (ON_ICE, false)]);
}

#[test]
fn a_river_says_whether_it_has_a_name() {
    let widths: Vec<f64> = lines(&told(), 330).iter().map(|l| l.3).collect();
    assert!(widths.len() == RIVERS.len() && widths.iter().zip(RIVERS).all(|(w, r)| is(*w, r.1)), "{widths:?}");
}

#[test]
fn ice_and_scree_are_told_from_what_prints_the_same() {
    let scene = told();
    let mut found = Vec::new();
    for i in &scene.items {
        let Prim::Fill { polys, paint } = &i.prim else { continue };
        for p in polys {
            let kind = COVER[(BBox::of(p[0].iter().copied()).min_x / 500.0) as usize];
            let what = match paint {
                Paint::Solid(c) => format!("{c:?}"),
                Paint::Pattern(n) => {
                    let p = &scene.patterns[*n as usize];
                    let down: Vec<f64> = p.items.iter().map(|(_, at)| at.0[5]).collect();
                    let order = if down.is_sorted() { "in order" } else { "last to first" };
                    assert!(down.is_sorted() || down.iter().rev().is_sorted());
                    format!("{:.4} {order}", p.tile[0])
                }
            };
            found.push((kind, i.z, what));
        }
    }
    found.sort();
    let (a, b, c) = ("1.9182 in order", "2.2186 in order", "2.5191 in order");
    let (a2, c2) = ("1.9182 last to first", "2.5191 last to first");
    let mut wanted: Vec<_> = [("scree", a2), ("scree", b), ("scree", c2), ("moraine", a2), ("moraine", b), ("moraine", c2)]
        .into_iter()
        .chain([("shingle", a), ("shingle", b), ("shingle", c), ("sand", a), ("sand", b)])
        .map(|(kind, dots)| (kind, 197, dots.to_string()))
        .chain([("ice", 153, format!("{ICE:?}"))])
        .collect();
    wanted.sort();
    assert_eq!(found, wanted);

    // The order is all that differs, so the print is the same.
    let dots = |tile: f64| {
        let same = scene.patterns.iter().filter(move |p| is(p.tile[0], tile));
        same.map(|p| p.items.iter().map(|(_, at)| [at.0[4], at.0[5]].map(|v| (v * 1e4).round() as i64)).collect::<std::collections::BTreeSet<_>>())
    };
    for tile in [1.91823, 2.51905] {
        assert!(dots(tile).count() > 1 && dots(tile).all(|d| Some(d) == dots(tile).next()));
    }
}

#[test]
fn an_unseen_mark_takes_nothing_off_the_print() {
    let scene = told();
    let blends = |colour: Rgba| -> Vec<Blend> {
        let has = |prim: &Prim| match prim {
            Prim::Fill { paint, .. } => *paint == Paint::Solid(colour),
            Prim::Stroke { stroke, .. } => stroke.color == colour,
            _ => false,
        };
        scene.items.iter().filter(|i| has(&i.prim)).map(|i| i.blend).collect()
    };
    // Knocked out, a mark in no colour is white paper over all that lies beneath it.
    for colour in [UNSEEN, ICE] {
        let found = blends(colour);
        assert!(!found.is_empty() && found.iter().all(|b| *b == Blend::Multiply), "{colour:?}: {found:?}");
    }
}

#[test]
fn overviews_carry_nothing_unseen() {
    let wide = overview::parent(&[&told()], 20.0).unwrap();
    let colours: Vec<Rgba> = [200, 330].iter().flat_map(|z| lines(&wide, *z)).map(|l| l.2).collect();
    assert!(colours.contains(&LAND) && colours.contains(&ON_ICE) && !colours.contains(&UNSEEN));
    assert!(!wide.items.iter().any(|i| i.z == 153));
}
