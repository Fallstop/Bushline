use topo_core::geom::Pt;
use topo_net::encode::{EdgeIn, pack, write_file};
use topo_net::{Class, Graph, Grid, Outcome, Profile, Route, Search, flag, read_header};

const GRID: Grid = Grid { quantum: 0.5, tile: 2000 };

/// Two junctions, the kind of line, and the shape between them.
type EdgeSpec<'a> = (u32, u32, Class, &'a [(f64, f64)]);

/// A network from junctions (metres) and edges (junction pair, class, shape between).
fn network(nodes: &[(f64, f64)], edges: &[EdgeSpec]) -> Vec<u8> {
    let q = |p: &(f64, f64)| GRID.q(Pt::new(p.0, p.1));
    let nodes: Vec<_> = nodes.iter().map(q).collect();
    let names = vec!["Ridge Track".to_string()];
    let edges: Vec<_> = edges
        .iter()
        .map(|&(a, b, class, mid)| EdgeIn {
            a,
            b,
            class,
            flags: flag::LINZ,
            name: if class == Class::FootTrack { 0 } else { u32::MAX },
            mid: mid.iter().map(q).collect(),
        })
        .collect();
    write_file(&GRID, "2026-11-24T00:00:00Z", &["test".to_string()], pack(&GRID, &nodes, &edges, &names, 3).unwrap()).unwrap()
}

/// Routes, loading tiles as the search asks for them; returns the route and how many were loaded.
fn route(file: &[u8], from: (f64, f64), to: (f64, f64)) -> (Route, usize) {
    let mut g = Graph::new(read_header(file).unwrap());
    let mut s = Search::new(&g.header.grid.clone(), Pt::new(from.0, from.1), Pt::new(to.0, to.1), Profile::foot());
    loop {
        match s.run(&g) {
            Outcome::Done(r) => return (r, g.loaded()),
            Outcome::Need(tiles) => {
                assert!(!tiles.is_empty());
                for t in tiles {
                    let e = g.header.tiles[t as usize];
                    g.insert(t, &file[e.offset as usize..(e.offset + e.len) as usize]).unwrap();
                }
            }
        }
    }
}

fn classes(r: &Route) -> Vec<(Class, i64)> {
    r.runs.iter().map(|r| (r.class, r.metres.round() as i64)).collect()
}

#[test]
fn follows_a_track_across_tiles() {
    // Tiles are 1 km; the track bends through three of them.
    let file = network(&[(100.0, 100.0), (1500.0, 100.0), (1500.0, 2500.0)], &[(0, 1, Class::FootTrack, &[(800.0, 300.0)]), (1, 2, Class::FootTrack, &[])]);
    let (r, loaded) = route(&file, (100.0, 100.0), (1500.0, 2500.0));
    assert!(r.followed);
    assert_eq!(loaded, 4);
    let want = (700.0f64.hypot(200.0) * 2.0 + 2400.0).round() as i64;
    assert_eq!(classes(&r), vec![(Class::FootTrack, want)]);
    assert_eq!(r.runs[0].name.as_deref(), Some("Ridge Track"));
    assert_eq!(r.line().first(), Some(&Pt::new(100.0, 100.0)));
    assert_eq!(r.line().last(), Some(&Pt::new(1500.0, 2500.0)));
}

#[test]
fn starts_and_ends_part_way_along_one_edge() {
    let file = network(&[(0.0, 0.0), (900.0, 0.0)], &[(0, 1, Class::FootTrack, &[])]);
    let (r, _) = route(&file, (700.0, 10.0), (200.0, -10.0));
    assert_eq!(classes(&r), vec![(Class::Off, 10), (Class::FootTrack, 500), (Class::Off, 10)]);
    assert_eq!(r.runs[1].points, vec![Pt::new(700.0, 0.0), Pt::new(200.0, 0.0)]);
}

#[test]
fn one_edge_seen_from_both_of_its_tiles() {
    // The start is only within reach of the first tile, the goal only of the second.
    let file = network(&[(100.0, 100.0), (1900.0, 100.0)], &[(0, 1, Class::FootTrack, &[])]);
    let (r, _) = route(&file, (300.0, 100.0), (1700.0, 100.0));
    assert_eq!(classes(&r), vec![(Class::FootTrack, 1400)]);
}

#[test]
fn prefers_a_track_but_takes_the_road_when_it_is_the_only_link() {
    // A track and a road side by side, then road only.
    let nodes = [(0.0, 0.0), (800.0, 0.0), (1600.0, 0.0)];
    let file = network(&nodes, &[(0, 1, Class::FootTrack, &[(400.0, 60.0)]), (0, 1, Class::RoadSealed, &[]), (1, 2, Class::RoadSealed, &[])]);
    let (r, _) = route(&file, (0.0, 0.0), (1600.0, 0.0));
    assert_eq!(r.runs.iter().map(|r| r.class).collect::<Vec<_>>(), vec![Class::FootTrack, Class::RoadSealed]);
}

#[test]
fn never_walks_a_motorway() {
    let nodes = [(0.0, 0.0), (900.0, 0.0), (0.0, 400.0), (900.0, 400.0)];
    let file = network(&nodes, &[(0, 1, Class::Motorway, &[]), (0, 2, Class::RoadSealed, &[]), (2, 3, Class::RoadSealed, &[]), (3, 1, Class::RoadSealed, &[])]);
    let (r, _) = route(&file, (0.0, 0.0), (900.0, 0.0));
    assert_eq!(classes(&r), vec![(Class::RoadSealed, 1700)]);
}

#[test]
fn dots_the_last_stretch_to_a_hut_off_the_lines() {
    let file = network(&[(0.0, 0.0), (900.0, 0.0)], &[(0, 1, Class::FootTrack, &[])]);
    // 400 m off the end of the track: outside the near reach, inside the far one.
    let (r, _) = route(&file, (0.0, 0.0), (900.0, 400.0));
    assert!(r.followed);
    assert_eq!(classes(&r), vec![(Class::FootTrack, 900), (Class::Off, 400)]);
}

#[test]
fn goes_straight_when_the_lines_are_no_help() {
    // Two points 100 m apart, a kilometre from the only track.
    let file = network(&[(0.0, 0.0), (900.0, 0.0)], &[(0, 1, Class::FootTrack, &[])]);
    let (r, _) = route(&file, (400.0, 1000.0), (500.0, 1000.0));
    assert!(!r.followed);
    assert_eq!(classes(&r), vec![(Class::Off, 100)]);
    // And where there is no network at all.
    let (r, loaded) = route(&file, (40_000.0, 40_000.0), (40_100.0, 40_000.0));
    assert!(!r.followed);
    assert_eq!(loaded, 0);
}

#[test]
fn picks_the_connected_line_over_a_nearer_stray_one() {
    // A stray fragment passes 20 m from the start; the real track is 60 m away.
    let nodes = [(0.0, 20.0), (100.0, 20.0), (0.0, -60.0), (1900.0, -60.0)];
    let file = network(&nodes, &[(0, 1, Class::FootTrack, &[]), (2, 3, Class::FootTrack, &[])]);
    let (r, _) = route(&file, (50.0, 0.0), (1900.0, -60.0));
    assert_eq!(classes(&r), vec![(Class::Off, 60), (Class::FootTrack, 1850)]);
}

#[test]
fn a_session_speaks_degrees_and_bytes() {
    use topo_core::proj::{from_nztm, to_nztm};
    // Somewhere real, so the projection is exercised: near Aoraki / Mount Cook village.
    let (x, y) = (1_366_000.0, 5_157_000.0);
    let file = network(&[(x, y), (x + 1500.0, y)], &[(0, 1, Class::FootTrack, &[])]);
    let mut s = topo_net::Session::open(&file).unwrap();
    assert!(s.step().is_none());
    let deg = |dx: f64| from_nztm(Pt::new(x + dx, y));
    s.begin(deg(0.0), deg(1500.0));
    let need = s.step().unwrap();
    assert_eq!(need[0], 0);
    let count = u32::from_le_bytes(need[1..5].try_into().unwrap()) as usize;
    assert!(count >= 1 && need.len() == 5 + 16 * count);
    for rec in need[5..].chunks(16) {
        let tile = u32::from_le_bytes(rec[0..4].try_into().unwrap());
        let offset = u64::from_le_bytes(rec[4..12].try_into().unwrap()) as usize;
        let len = u32::from_le_bytes(rec[12..16].try_into().unwrap()) as usize;
        s.insert(tile, &file[offset..offset + len]).unwrap();
    }
    let done = s.step().unwrap();
    assert_eq!(&done[..2], &[1, 1]);
    assert!((f64::from_le_bytes(done[2..10].try_into().unwrap()) - 1500.0).abs() < 0.01);
    assert_eq!(u32::from_le_bytes(done[10..14].try_into().unwrap()), 1);
    assert_eq!(done[14], Class::FootTrack as u8);
    let name_len = u16::from_le_bytes(done[24..26].try_into().unwrap()) as usize;
    assert_eq!(&done[26..26 + name_len], b"Ridge Track");
    let at = 26 + name_len;
    // Both ends, and the point where the track was cut at a tile boundary.
    assert_eq!(u32::from_le_bytes(done[at..at + 4].try_into().unwrap()), 3);
    let (lat, lon) = (f64::from_le_bytes(done[at + 4..at + 12].try_into().unwrap()), f64::from_le_bytes(done[at + 12..at + 20].try_into().unwrap()));
    assert!(to_nztm(lon, lat).dist(Pt::new(x, y)) < 0.01);
    assert!(s.step().is_none());
    // A tap 20 m off the track moves onto it; one 80 m off, asked for 35 m, stays.
    let snapped = s.snap(from_nztm(Pt::new(x + 700.0, y + 20.0)), 35.0);
    assert_eq!(&snapped[..2], &[2, 1]);
    let (lat, lon) = (f64::from_le_bytes(snapped[2..10].try_into().unwrap()), f64::from_le_bytes(snapped[10..18].try_into().unwrap()));
    assert!(to_nztm(lon, lat).dist(Pt::new(x + 700.0, y)) < 0.01);
    assert_eq!(&s.snap(from_nztm(Pt::new(x + 700.0, y + 80.0)), 35.0)[..2], &[2, 0]);
}

#[test]
fn a_closed_track_is_walked_only_when_the_open_way_is_far_longer() {
    use topo_net::encode::EdgeIn;
    let q = |x: f64, y: f64| GRID.q(Pt::new(x, y));
    // A closed track straight across, and an open road round by a corner: 1.4 times as far, or 6 times.
    let net = |corner: f64| {
        let nodes = vec![q(0.0, 0.0), q(900.0, 0.0), q(450.0, corner)];
        let edge = |a, b, class, flags| EdgeIn { a, b, class, flags, name: u32::MAX, mid: Vec::new() };
        let edges = vec![
            edge(0, 1, Class::FootTrack, flag::LINZ | flag::CLOSED),
            edge(0, 2, Class::RoadMetalled, flag::LINZ),
            edge(2, 1, Class::RoadMetalled, flag::LINZ),
        ];
        write_file(&GRID, "t", &[], pack(&GRID, &nodes, &edges, &[], 3).unwrap()).unwrap()
    };
    let (r, _) = route(&net(450.0), (0.0, 0.0), (900.0, 0.0));
    assert_eq!(r.runs.iter().map(|r| r.class).collect::<Vec<_>>(), vec![Class::RoadMetalled]);
    let (r, _) = route(&net(2700.0), (0.0, 0.0), (900.0, 0.0));
    assert_eq!(classes(&r), vec![(Class::FootTrack, 900)]);
    assert!(r.runs[0].flags & flag::CLOSED != 0);
}

#[test]
fn follows_a_long_way_round_rather_than_cutting_straight_across() {
    // The track is six times the straight line; with following on it is still the way.
    let nodes = [(0.0, 0.0), (0.0, 1500.0), (600.0, 1500.0), (600.0, 0.0)];
    let file = network(&nodes, &[(0, 1, Class::FootTrack, &[]), (1, 2, Class::FootTrack, &[]), (2, 3, Class::FootTrack, &[])]);
    let (r, _) = route(&file, (0.0, 0.0), (600.0, 0.0));
    assert_eq!(classes(&r), vec![(Class::FootTrack, 3600)]);
}

#[test]
fn a_track_is_found_from_a_tile_it_only_passes_through() {
    // Both junctions are in the bottom row of tiles; the track loops up through the row above,
    // clipping a corner of one tile on the way.
    let file = network(&[(100.0, 100.0), (2900.0, 100.0)], &[(0, 1, Class::FootTrack, &[(900.0, 1900.0), (1100.0, 1950.0), (2100.0, 1900.0)])]);
    for from in [(950.0, 1890.0), (1500.0, 1940.0), (1010.0, 1930.0)] {
        let (r, _) = route(&file, from, (2900.0, 100.0));
        assert!(
            r.followed && r.runs.iter().any(|r| r.class == Class::FootTrack) && r.by_class().iter().all(|c| c.0 != Class::Off || c.1 < 30.0),
            "{from:?}: {:?}",
            classes(&r)
        );
    }
    // Cutting the track at tile boundaries does not change its length or its name.
    let whole: f64 = [(100.0f64, 100.0f64), (900.0, 1900.0), (1100.0, 1950.0), (2100.0, 1900.0), (2900.0, 100.0)]
        .windows(2)
        .map(|w| (w[1].0 - w[0].0).hypot(w[1].1 - w[0].1))
        .sum();
    let (r, _) = route(&file, (100.0, 100.0), (2900.0, 100.0));
    assert_eq!(r.runs.len(), 1);
    assert!((r.metres - whole).abs() < 2.0, "{} vs {whole}", r.metres);
}

#[test]
fn looks_wider_when_the_nearest_line_leads_nowhere() {
    // The goal is 400 m from a stray piece of track and 600 m from the track the start is on;
    // neither is within the near reach, so the first try joins only the stray piece.
    let nodes = [(0.0, 0.0), (3000.0, 0.0), (2800.0, 1000.0), (3200.0, 1000.0)];
    let file = network(&nodes, &[(0, 1, Class::FootTrack, &[]), (2, 3, Class::FootTrack, &[])]);
    let (r, _) = route(&file, (0.0, 0.0), (3000.0, 600.0));
    assert_eq!(classes(&r), vec![(Class::FootTrack, 3000), (Class::Off, 600)]);
}

#[test]
fn a_goal_on_a_loop_is_reached_the_short_way_round() {
    // An access track to a loop walk; the goal is 50 m short of where the loop comes back to its junction.
    let nodes = [(0.0, 0.0), (300.0, 0.0)];
    let file = network(&nodes, &[(0, 1, Class::FootTrack, &[]), (1, 1, Class::FootTrack, &[(800.0, 0.0), (800.0, 500.0), (300.0, 500.0)])]);
    let (r, _) = route(&file, (0.0, 0.0), (300.0, 50.0));
    assert_eq!(classes(&r), vec![(Class::FootTrack, 350)]);
    // And started from there, back out.
    let (r, _) = route(&file, (300.0, 50.0), (0.0, 0.0));
    assert_eq!(classes(&r), vec![(Class::FootTrack, 350)]);
}

#[test]
fn a_track_clipping_a_tiles_far_corner_is_written_in_that_tile() {
    // One straight stretch from a tile's right side to its top: both ends belong to neighbouring tiles.
    let file = network(&[(1300.0, 100.0), (100.0, 1300.0)], &[(0, 1, Class::FootTrack, &[])]);
    let mut g = Graph::new(read_header(&file).unwrap());
    let corner = g.header.tile_at((0, 0)).expect("the tile the stretch crosses is in the file");
    let e = g.header.tiles[corner as usize];
    g.insert(corner, &file[e.offset as usize..(e.offset + e.len) as usize]).unwrap();
    assert!(!g.tile(corner).unwrap().edges.is_empty());
    let (r, _) = route(&file, (640.0, 760.0), (700.0, 700.0));
    assert_eq!(classes(&r), vec![(Class::FootTrack, 85)]);
}
