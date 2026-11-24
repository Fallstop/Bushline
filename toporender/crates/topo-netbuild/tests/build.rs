use topo_core::geom::Pt;
use topo_net::{Class, Graph, Outcome, Profile, Route, Search, flag, read_header};
use topo_netbuild::{Input, Line, Network, Options, build, doc::Track, write};

fn line(class: Class, pts: &[(f64, f64)]) -> Line {
    Line { pts: pts.iter().map(|p| Pt::new(p.0, p.1)).collect(), class, flags: flag::LINZ, name: u32::MAX, tol: 0.5 }
}

fn make(lines: Vec<Line>, barriers: &[&[(f64, f64)]], tracks: &[Track]) -> (Network, Vec<u8>) {
    let input = Input { lines, names: Vec::new(), barriers: barriers.iter().map(|b| b.iter().map(|p| Pt::new(p.0, p.1)).collect()).collect() };
    let opts = Options::default();
    let net = build(input, tracks, &opts);
    let file = write(&net, &opts, "2026-11-24T00:00:00Z", &[]).unwrap();
    (net, file)
}

fn route(file: &[u8], from: (f64, f64), to: (f64, f64)) -> Route {
    let mut g = Graph::new(read_header(file).unwrap());
    let mut s = Search::new(&g.header.grid.clone(), Pt::new(from.0, from.1), Pt::new(to.0, to.1), Profile::foot());
    loop {
        match s.run(&g) {
            Outcome::Done(r) => return r,
            Outcome::Need(tiles) => {
                for t in tiles {
                    let e = g.header.tiles[t as usize];
                    g.insert(t, &file[e.offset as usize..(e.offset + e.len) as usize]).unwrap();
                }
            }
        }
    }
}

fn runs(r: &Route) -> Vec<(Class, i64)> {
    r.runs.iter().map(|r| (r.class, r.metres.round() as i64)).collect()
}

#[test]
fn a_line_ending_on_another_joins_it() {
    // The side track stops 0.3 m short of the main one, as digitised ends do.
    let (net, file) = make(vec![line(Class::FootTrack, &[(0.0, 0.0), (1000.0, 0.0)]), line(Class::FootTrack, &[(400.0, 600.0), (400.0, 0.3)])], &[], &[]);
    assert_eq!((net.stats.junctions, net.stats.edges), (4, 3));
    assert_eq!(runs(&route(&file, (400.0, 600.0), (1000.0, 0.0))), vec![(Class::FootTrack, 1200)]);
}

#[test]
fn lines_that_cross_join_unless_a_bridge_is_there() {
    let cross = || vec![line(Class::RoadSealed, &[(0.0, 0.0), (1000.0, 0.0)]), line(Class::FootTrack, &[(500.0, -500.0), (500.0, 500.0)])];
    let (net, file) = make(cross(), &[], &[]);
    assert_eq!((net.stats.crossings, net.stats.junctions, net.stats.edges), (1, 5, 4));
    assert_eq!(runs(&route(&file, (0.0, 0.0), (500.0, 500.0))), vec![(Class::RoadSealed, 500), (Class::FootTrack, 500)]);

    let (net, file) = make(cross(), &[&[(480.0, 0.0), (520.0, 0.0)]], &[]);
    assert_eq!((net.stats.crossings, net.stats.separated, net.stats.edges), (0, 1, 2));
    // With no way between them the leg takes one line and a straight stretch; it never turns from one onto the other.
    let r = route(&file, (0.0, 0.0), (500.0, 500.0));
    assert!(!r.runs.iter().any(|r| r.class == Class::RoadSealed) || !r.runs.iter().any(|r| r.class == Class::FootTrack), "{:?}", runs(&r));
    assert!(r.runs.iter().any(|r| r.class == Class::Off && r.metres > 400.0), "{:?}", runs(&r));
}

#[test]
fn a_shared_point_that_neither_line_ends_at_is_a_junction() {
    let (net, _) = make(
        vec![line(Class::RoadSealed, &[(0.0, 0.0), (500.0, 0.0), (1000.0, 0.0)]), line(Class::RoadMetalled, &[(500.0, -500.0), (500.0, 0.0), (500.0, 500.0)])],
        &[],
        &[],
    );
    assert_eq!((net.stats.junctions, net.stats.edges), (5, 4));
}

#[test]
fn lines_of_one_kind_end_to_end_become_one_edge() {
    let (net, _) = make(
        vec![
            line(Class::FootTrack, &[(0.0, 0.0), (300.0, 40.0)]),
            line(Class::FootTrack, &[(300.0, 40.0), (600.0, 0.0)]),
            line(Class::RoadSealed, &[(600.0, 0.0), (900.0, 0.0)]),
        ],
        &[],
        &[],
    );
    assert_eq!((net.stats.junctions, net.stats.edges), (3, 2));
    assert_eq!(net.edges.iter().map(|e| e.mid.len()).sum::<usize>(), 1);
}

#[test]
fn ramps_off_a_motorway_are_motorway_but_its_end_is_not() {
    let (net, _) = make(
        vec![
            line(Class::Motorway, &[(0.0, 0.0), (1000.0, 0.0)]),
            line(Class::Motorway, &[(1000.0, 0.0), (2000.0, 0.0)]),
            // A ramp leaving the fork between the two carriageway pieces.
            line(Class::Highway, &[(1000.0, 0.0), (1300.0, 150.0)]),
            line(Class::RoadSealed, &[(1300.0, 150.0), (1300.0, 600.0)]),
            // Where the motorway stops, the highway carries on as a road.
            line(Class::Highway, &[(2000.0, 0.0), (5000.0, 0.0)]),
        ],
        &[],
        &[],
    );
    assert_eq!(net.stats.ramps, 1);
    assert_eq!(net.stats.km[&Class::Highway].round(), 3.0);
}

#[test]
fn doc_names_the_line_it_follows_and_adds_what_linz_lacks() {
    // DOC's line shadows the LINZ track 8 m to the side, then carries on 400 m past its end.
    let track =
        Track { name: "Ridge Track".into(), category: 2, closed: false, parts: vec![vec![Pt::new(0.0, 8.0), Pt::new(1000.0, 8.0), Pt::new(1400.0, 8.0)]] };
    let (net, file) = make(vec![line(Class::FootTrack, &[(0.0, 0.0), (1000.0, 0.0)])], &[], &[track]);
    assert_eq!(net.stats.doc_edges, 1);
    assert!((net.stats.doc_added_km - 0.4).abs() < 0.03, "{}", net.stats.doc_added_km);
    let r = route(&file, (0.0, 0.0), (1400.0, 8.0));
    assert!(r.followed);
    assert!(r.runs.iter().all(|r| r.class == Class::FootTrack && r.name.as_deref() == Some("Ridge Track")), "{:?}", runs(&r));
    assert!((r.metres - 1400.0).abs() < 15.0, "{}", r.metres);
    // The stretch DOC shares is LINZ's line: the route lies on it, not 8 m off.
    assert_eq!(r.line()[0], Pt::new(0.0, 0.0));
    assert!(r.runs[0].flags & flag::DOC != 0 && r.runs[0].flags & flag::LINZ != 0);
}

#[test]
fn a_closed_doc_track_says_it_is_closed_unless_it_is_a_road() {
    let track = |closed| Track { name: "Slip Track".into(), category: 2, closed, parts: vec![vec![Pt::new(0.0, 3.0), Pt::new(1000.0, 3.0)]] };
    let closed = |class, t| {
        route(&make(vec![line(class, &[(0.0, 0.0), (1000.0, 0.0)])], &[], &[track(t)]).1, (0.0, 0.0), (1000.0, 0.0)).runs[0].flags & flag::CLOSED != 0
    };
    assert!(!closed(Class::FootTrack, false));
    assert!(closed(Class::FootTrack, true));
    assert!(closed(Class::VehicleTrack, true));
    assert!(!closed(Class::RoadMetalled, true));
}

#[test]
fn where_a_dual_carriageway_motorway_ends_the_highway_beyond_stays_a_highway() {
    let (net, _) = make(
        vec![
            // Two carriageways arriving side by side at the motorway's end.
            line(Class::Motorway, &[(0.0, 10.0), (900.0, 10.0), (1000.0, 0.0)]),
            line(Class::Motorway, &[(0.0, -10.0), (900.0, -10.0), (1000.0, 0.0)]),
            line(Class::Highway, &[(1000.0, 0.0), (1500.0, 0.0)]),
        ],
        &[],
        &[],
    );
    assert_eq!(net.stats.ramps, 0);
}

#[test]
fn doc_bridges_a_gap_linz_left_between_two_tracks() {
    // LINZ drew the track in two pieces 45 m apart; DOC's record runs through.
    let lines = || vec![line(Class::FootTrack, &[(0.0, 0.0), (500.0, 0.0)]), line(Class::FootTrack, &[(545.0, 0.0), (1000.0, 0.0)])];
    assert!(!route(&make(lines(), &[], &[]).1, (0.0, 0.0), (1000.0, 0.0)).runs.iter().all(|r| r.class == Class::FootTrack));
    let track = Track { name: "Through Track".into(), category: 2, closed: false, parts: vec![vec![Pt::new(0.0, 5.0), Pt::new(1000.0, 5.0)]] };
    let r = route(&make(lines(), &[], &[track]).1, (0.0, 0.0), (1000.0, 0.0));
    assert!(r.followed && r.runs.iter().all(|r| r.class == Class::FootTrack), "{:?}", runs(&r));
    assert!((r.metres - 1000.0).abs() < 2.0, "{}", r.metres);
}

#[test]
fn track_ends_that_stop_either_side_of_a_hut_are_linked_by_a_straight_stretch() {
    // 36 m between the two ends, as either side of Blyth Hut.
    let lines = vec![line(Class::FootTrack, &[(0.0, 0.0), (800.0, 0.0)]), line(Class::FootTrack, &[(836.0, 0.0), (1500.0, 0.0)])];
    let (net, file) = make(lines, &[], &[]);
    assert_eq!(net.stats.links, 1);
    assert_eq!(runs(&route(&file, (0.0, 0.0), (1500.0, 0.0))), vec![(Class::FootTrack, 800), (Class::Off, 36), (Class::FootTrack, 664)]);
    // Two road ends the same distance apart are two culs-de-sac.
    let roads = vec![line(Class::RoadSealed, &[(0.0, 0.0), (800.0, 0.0)]), line(Class::RoadSealed, &[(836.0, 0.0), (1500.0, 0.0)])];
    assert_eq!(make(roads, &[], &[]).0.stats.links, 0);
}
