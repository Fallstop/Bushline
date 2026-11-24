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
    assert_eq!(loaded, 3);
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
