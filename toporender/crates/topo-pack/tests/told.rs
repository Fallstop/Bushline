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
const BLACK: Rgba = Rgba([0, 0, 0, 255]);
const UNSEEN: Rgba = Rgba([255, 255, 255, 0]);
const UNSEEN_BLACK: Rgba = Rgba([0, 0, 0, 0]);
const UNSEEN_ORANGE: Rgba = Rgba([0xf1, 0x91, 0, 0]);
const UNSEEN_HIGHWAY: Rgba = Rgba([0xea, 0x63, 0, 0]);
const ICE: Rgba = Rgba([0, 255, 255, 0]);

/// Elevation and the width that tells it.
const CONTOURS: [(f64, f64); 9] =
    [(1000.0, 0.2603), (0.0, 0.2603), (1500.0, 0.2602), (1200.0, 0.2601), (1100.0, 0.26), (300.0, 0.26), (1040.0, 0.1301), (80.0, 0.1301), (1060.0, 0.13)];
const RIVERS: [(Option<&str>, f64); 3] = [(Some("Dart River/Te Awa Whakatipu"), 0.2602), (Some("Emily Creek"), 0.2601), (None, 0.26)];
const COVER: [&str; 5] = ["scree", "moraine", "shingle", "sand", "ice"];

/// Contours between those of 20 m: the elevation, what LINZ calls it, whether it runs about a hollow, and the width on land.
const BETWEEN: [(f64, Option<&str>, bool, f64); 2] = [(1010.0, Some("supplementary"), false, 0.13), (570.0, None, true, 0.1299)];
/// Short lines and small areas, by table and type: the place in the stack of what fills them, and that and the width of their line.
type Edge = (&'static str, &'static str, Option<i32>, Option<(i32, f64)>);
const EDGES: [Edge; 8] = [
    ("relief_line", "cliff_edge", None, Some((250, 0.09))),
    ("relief_line", "slip_edge", None, Some((250, 0.1))),
    ("relief_line", "cutting_edge", None, Some((250, 0.0901))),
    ("water", "moana", Some(195), None),
    ("linz_sea_poly", "", Some(194), None),
    ("water", "lake", Some(196), Some((310, 0.26))),
    ("relief", "rapid", Some(194), Some((310, 0.2))),
    ("relief", "waterfall", Some(194), Some((310, 0.2601))),
];

/// A road, track or railway: its table and values there, where print has it (the place in the stack, the width and the dashes),
/// and its unseen line: the colour, the dashes, and whether it runs all the way or only where print stops.
type Way = (&'static str, [&'static str; 3], Option<(i32, f64, &'static [f64])>, Option<(Rgba, &'static [f64], bool)>);
const VEHICLE: &[f64] = &[2.5, 0.5];
const FOOT: &[f64] = &[1.0, 0.5];
const CLOSED: &[f64] = &[1.0, 2.0];
const ROUTE: &[f64] = &[0.5, 0.5];
const WAYS: [Way; 15] = [
    // Highway number, surface, lanes.
    ("road_line", ["1", "sealed", "1"], Some((514, 0.34, &[])), Some((UNSEEN_HIGHWAY, &[], false))),
    ("road_line", ["", "sealed", "1"], Some((512, 0.34, &[])), Some((UNSEEN_ORANGE, &[], false))),
    ("road_line", ["", "metalled", "1"], Some((510, 0.34, &[])), Some((UNSEEN, &[], false))),
    ("road_line", ["", "unmetalled", "1"], Some((510, 0.34, &[])), Some((UNSEEN, &[], false))),
    // Subtype, track type, status.
    ("track_line", ["vehicle", "", ""], Some((502, 0.275, VEHICLE)), Some((UNSEEN_BLACK, VEHICLE, false))),
    ("track_line", ["vehicle", "route", "closed"], Some((502, 0.275, VEHICLE)), Some((UNSEEN_BLACK, VEHICLE, false))),
    ("track_line", ["foot", "", ""], Some((502, 0.275, FOOT)), Some((UNSEEN_BLACK, FOOT, false))),
    ("track_line", ["foot", "", "closed"], Some((502, 0.275, CLOSED)), Some((UNSEEN_BLACK, FOOT, false))),
    ("track_line", ["foot", "route", ""], None, Some((UNSEEN_BLACK, ROUTE, true))),
    ("track_line", ["foot", "route", "closed"], Some((502, 0.2751, CLOSED)), Some((UNSEEN_BLACK, ROUTE, true))),
    ("track_line", ["foot", "connector", ""], None, Some((UNSEEN_BLACK, FOOT, true))),
    // Vehicle, subtype, track type.
    ("railway_line", ["train", "", "single"], Some((504, 0.43, &[])), Some((UNSEEN_BLACK, &[4.0, 1.0], true))),
    ("railway_line", ["train", "", "multiple"], Some((504, 0.43, &[])), Some((UNSEEN_BLACK, &[4.0, 1.0], true))),
    ("railway_line", ["train", "siding", "single"], Some((504, 0.17, &[])), None),
    ("railway_line", ["tram", "", "single"], Some((504, 0.25, &[])), None),
];
/// What crosses all of those, or that they run through: from and to, in metres east.
const GAPS: [(&str, &str, f64, f64); 5] = [
    ("bridge_line", "foot_traffic", 400.0, 500.0),
    ("bridge_line", "vehicle", 1000.0, 1200.0),
    ("tunnel_line", "vehicle", 1900.0, 2500.0),
    ("bridge_line", "train", 3100.0, 3200.0),
    ("tunnel_line", "train", 3500.0, 3700.0),
];
/// Rows of the ground below.
const BETWEEN_AT: usize = CONTOURS.len();
const RIVERS_AT: usize = 12;
const WAYS_AT: usize = 15;
const EDGES_AT: usize = 36;

/// Each contour runs east on a line of its own, is on ice from 2000 m, and passes under a number at 1000 and at 3000 m.
/// North of them are the rivers, roads, tracks and railways, a row of squares of land cover, and a row of edges.
struct Ground;

fn text(s: &str) -> Value {
    Value::Text(s.into())
}

/// Text, or null for none.
fn word(s: &str) -> Value {
    if s.is_empty() { Value::Null } else { text(s) }
}

fn north(row: usize) -> f64 {
    row as f64 * 100.0 + 50.0
}

fn line(row: usize) -> Geometry {
    Geometry::Lines(vec![vec![Pt::new(0.0, north(row)), Pt::new(4000.0, north(row))]])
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
                let between = BETWEEN.iter().enumerate().map(|(i, b)| {
                    let formation = if b.2 { text("depression") } else { Value::Null };
                    (line(BETWEEN_AT + i), vec![Value::Num(b.0), b.1.map_or(Value::Null, text), formation])
                });
                (&["elevation", "designation", "formation"], told.chain(between).collect())
            }
            "nztopo50_carto_symbol" => {
                let number = |i: usize| {
                    (Geometry::Points([1000.0, 3000.0].map(|x| Pt::new(x, north(i))).to_vec()), vec![text("contour_number"), text("1000"), Value::Num(0.0)])
                };
                (&["type", "label", "orientation"], (0..BETWEEN_AT + BETWEEN.len()).map(number).collect())
            }
            "water_line" => {
                let river = |(i, r): (usize, &(Option<&str>, f64))| (line(RIVERS_AT + i), vec![text("river"), r.0.map_or(Value::Null, text)]);
                (&["type", "name"], RIVERS.iter().enumerate().map(river).collect())
            }
            "landcover" => {
                let cover = |(i, t): (usize, &&str)| {
                    let (x, ice) = (i as f64 * 500.0, *t == "ice");
                    (if ice { square(x, 0.0, 2000.0, 1100.0) } else { square(x, 3000.0, 400.0, 400.0) }, vec![text(t)])
                };
                (&["type"], COVER.iter().enumerate().map(cover).collect())
            }
            "road_line" | "track_line" | "railway_line" => {
                let columns: &[&str] = match table {
                    "road_line" => &["highway_number", "surface", "lane_count"],
                    "track_line" => &["subtype", "track_type", "status"],
                    _ => &["vehicle_type", "subtype", "track_type"],
                };
                let value = |(c, v): (&&str, &str)| if *c == "lane_count" { Value::Num(v.parse().unwrap()) } else { word(v) };
                let ways = WAYS.iter().enumerate().filter(|(_, w)| w.0 == table);
                (columns, ways.map(|(i, w)| (line(WAYS_AT + i), columns.iter().zip(w.1).map(value).collect())).collect())
            }
            "bridge_line" | "tunnel_line" => {
                let across = |g: &(&str, &str, f64, f64)| {
                    let row = |i| vec![Pt::new(g.2, north(WAYS_AT + i)), Pt::new(g.3, north(WAYS_AT + i))];
                    (Geometry::Lines((0..WAYS.len()).map(row).collect()), vec![text(g.1), Value::Null])
                };
                (&["type", "subtype"], GAPS.iter().filter(|g| g.0 == table).map(across).collect())
            }
            "relief_line" | "relief" | "water" | "linz_sea_poly" => {
                let edge = |(i, e): (usize, &Edge)| {
                    let (x, y) = (i as f64 * 400.0, north(EDGES_AT));
                    let line = Geometry::Lines(vec![vec![Pt::new(x, y), Pt::new(x + 80.0, y)]]);
                    (if table == "relief_line" { line } else { square(x, y, 80.0, 40.0) }, vec![text(e.1), Value::Null])
                };
                (&["type", "subtype"], EDGES.iter().enumerate().filter(|(_, e)| e.0 == table).map(edge).collect())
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
    let relief = ["relief_contour", "relief_contour_under", "relief_contour_ice", "relief_line", "water_relief_poly"];
    let ways = ["road_narrow", "road_unseen", "road_track", "road_track_unseen", "road_track_dotted_unseen", "rail_line", "rail_line_unseen"];
    let only = |id: &str| relief.contains(&id) || ways.contains(&id) || ["water_line", "water_poly", "land_cover", "land_sea"].contains(&id);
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
}

#[test]
fn a_contour_between_those_of_20_m_is_dashed_or_says_so_and_has_no_unseen_part() {
    let all = lines(&told(), 200);
    for (i, (elevation, _, hollow, width)) in BETWEEN.iter().enumerate() {
        let parts: Vec<_> = all.iter().filter(|l| l.0.y == north(BETWEEN_AT + i)).collect();
        assert_eq!(parts.iter().map(|p| p.2).collect::<Vec<_>>(), [LAND, LAND, ON_ICE, ON_ICE], "{elevation} m");
        assert!(parts[..2].iter().all(|p| is(p.3, *width) && p.4 != *hollow), "{elevation} m: {parts:?}");
        assert!(parts[2..].iter().all(|p| is(p.3, 0.1299) && !p.4), "{elevation} m: {parts:?}");
    }
}

/// The lines of a row: from and to in metres east, the place in the stack, the colour, the width, the dashes and how many mm
/// along them the line starts.
fn row(scene: &Scene, row: usize) -> Vec<(f64, f64, i32, StrokeStyle)> {
    let mut out = Vec::new();
    for i in &scene.items {
        let Prim::Stroke { lines, stroke, .. } = &i.prim else { continue };
        out.extend(lines.iter().filter(|l| l.iter().all(|p| p.y == north(row))).map(|l| (l[0].x, l[l.len() - 1].x, i.z, stroke.clone())));
    }
    out.sort_by(|a, b| a.0.partial_cmp(&b.0).unwrap());
    out
}

#[test]
fn roads_tracks_and_railways_go_on_unseen_where_print_leaves_them_out() {
    let scene = told();
    for (i, (table, values, print, unseen)) in WAYS.iter().enumerate() {
        let what = format!("{table} {values:?}");
        let all = row(&scene, WAYS_AT + i);
        let same = |a: &[f64], b: &[f64]| a.len() == b.len() && a.iter().zip(b).all(|(a, b)| is(*a, *b));
        // Dashes go on from the start of the whole line, whichever part of it this is.
        let on = |p: &(f64, f64, i32, StrokeStyle)| p.3.dash.is_empty() || (p.3.dash_offset - p.0 / 50.0).abs() < 1e-3;
        let (blank, shown): (Vec<_>, Vec<_>) = all.into_iter().partition(|p| p.3.color.0[3] == 0);
        assert!(shown.iter().chain(&blank).all(on), "{what}: {shown:?} {blank:?}");
        assert_eq!(blank.is_empty(), unseen.is_none(), "{what}");
        let mut parts = Vec::new();
        if let Some((z, width, dash)) = print {
            parts.extend(shown.into_iter().filter(|p| p.2 == *z && is(p.3.width, *width) && same(&p.3.dash, dash)));
            assert!(!parts.is_empty(), "{what}");
        }
        let Some((colour, dash, whole)) = unseen else { continue };
        assert!(blank.iter().all(|p| p.2 == 502 && p.3.color == *colour && is(p.3.width, 0.1) && same(&p.3.dash, dash)), "{what}: {blank:?}");
        if *whole {
            parts.clear();
        }
        parts.extend(blank);
        parts.sort_by(|a, b| a.0.partial_cmp(&b.0).unwrap());
        assert!(parts[0].0 == 0.0 && parts[parts.len() - 1].1 == 4000.0, "{what}: {parts:?}");
        assert!(parts.windows(2).all(|p| p[0].1 == p[1].0), "{what}: {parts:?}");
        // A road goes on over a footbridge.
        let wanted = match (*whole, *table) {
            (true, _) => 1,
            (_, "road_line") => 7,
            _ => 9,
        };
        assert_eq!(parts.len(), wanted, "{what}");
    }
}

#[test]
fn cuttings_rapids_and_an_older_sea_are_told_from_cliffs_and_water() {
    let scene = told();
    for (i, (table, kind, fill, line)) in EDGES.iter().enumerate() {
        let x = i as f64 * 400.0;
        let here = |p: &Pt| p.x >= x && p.x <= x + 80.0 && p.y >= north(EDGES_AT);
        let (mut fills, mut lines) = (Vec::new(), Vec::new());
        for i in &scene.items {
            match &i.prim {
                Prim::Fill { polys, .. } => fills.extend(polys.iter().filter(|p| here(&p[0][0])).map(|_| i.z)),
                Prim::Stroke { lines: l, stroke, .. } => lines.extend(l.iter().filter(|l| here(&l[0])).map(|_| (i.z, stroke.width))),
                _ => {}
            }
        }
        assert_eq!(fills, Vec::from_iter(*fill), "{table} {kind}");
        assert!(lines.len() == line.iter().len() && lines.iter().zip(line).all(|(a, b)| a.0 == b.0 && is(a.1, b.1)), "{table} {kind}: {lines:?}");
    }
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
    for i in scene.items.iter().filter(|i| [153, 197].contains(&i.z)) {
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

/// The colours of a scene's marks that do not print, and how those marks are laid.
fn blanks(scene: &Scene) -> BTreeMap<[u8; 4], Vec<Blend>> {
    let mut out: BTreeMap<_, Vec<_>> = BTreeMap::new();
    for i in &scene.items {
        let colour = match &i.prim {
            Prim::Fill { paint: Paint::Solid(c), .. } => *c,
            Prim::Stroke { stroke, .. } => stroke.color,
            _ => continue,
        };
        if colour.0[3] == 0 {
            out.entry(colour.0).or_default().push(i.blend);
        }
    }
    out
}

#[test]
fn an_unseen_mark_takes_nothing_off_the_print() {
    let found = blanks(&told());
    let mut wanted = [UNSEEN, UNSEEN_BLACK, UNSEEN_ORANGE, UNSEEN_HIGHWAY, ICE].map(|c| c.0);
    wanted.sort();
    assert!(found.keys().eq(&wanted), "{found:?}");
    // Knocked out, a mark in no colour is white paper over all that lies beneath it.
    assert!(found.values().flatten().all(|b| *b == Blend::Multiply), "{found:?}");
}

#[test]
fn overviews_carry_nothing_unseen() {
    let wide = overview::parent(&[&told()], 20.0).unwrap();
    let colours: Vec<Rgba> = [200, 330, 504, 512].iter().flat_map(|z| lines(&wide, *z)).map(|l| l.2).collect();
    assert!(colours.contains(&LAND) && colours.contains(&ON_ICE) && colours.contains(&BLACK));
    assert!(blanks(&wide).is_empty(), "{:?}", blanks(&wide));
}
