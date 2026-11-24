//! Line ends that stop short of each other. LINZ draws a track up to a hut
//! and starts the next one on the far side; a track reaches a river bank and
//! carries on from the other. Nothing is mapped in between, but people walk
//! it, so the two ends are joined by a straight stretch that says what it is.

use crate::edges::Raw;
use std::collections::HashMap;
use topo_core::geom::Pt;
use topo_net::Class;

/// Farthest apart two ends may be and still be joined, metres.
const GAP: f64 = 50.0;

/// Joins each dead end of a foot track to the nearest other dead end within
/// `GAP`, with an edge of class `Off`. Roads and vehicle tracks are joined
/// only to a foot track: two road ends near each other are two culs-de-sac.
/// Returns how many links were made.
pub fn dead_ends(at: &[Pt], raw: &mut Vec<Raw>) -> usize {
    let mut degree = vec![0u32; at.len()];
    let mut class = vec![Class::Off; at.len()];
    for r in raw.iter() {
        for n in [r.a, r.b] {
            degree[n as usize] += 1;
            class[n as usize] = r.class;
        }
    }
    let foot = |n: u32| matches!(class[n as usize], Class::FootTrack | Class::Route | Class::CycleTrack);
    let walkable = |n: u32| !matches!(class[n as usize], Class::Motorway | Class::Ferry);
    let dead: Vec<u32> = (0..at.len() as u32).filter(|&n| degree[n as usize] == 1 && walkable(n)).collect();
    let cell = |p: Pt| ((p.x / GAP).floor() as i64, (p.y / GAP).floor() as i64);
    let mut grid: HashMap<(i64, i64), Vec<u32>> = HashMap::new();
    for &n in &dead {
        grid.entry(cell(at[n as usize])).or_default().push(n);
    }
    let mut links: Vec<(u32, u32)> = Vec::new();
    for &n in dead.iter().filter(|&&n| foot(n)) {
        let (p, (cx, cy)) = (at[n as usize], cell(at[n as usize]));
        let mut best: Option<(f64, u32)> = None;
        for x in cx - 1..=cx + 1 {
            for y in cy - 1..=cy + 1 {
                for &m in grid.get(&(x, y)).map_or(&[][..], Vec::as_slice) {
                    let d = p.dist(at[m as usize]);
                    if m != n && d <= GAP && d > 0.0 && best.is_none_or(|b| (d, m) < b) {
                        best = Some((d, m));
                    }
                }
            }
        }
        links.extend(best.map(|(_, m)| (n.min(m), n.max(m))));
    }
    links.sort_unstable();
    links.dedup();
    // The two ends of one short edge are already joined, by that edge.
    links.retain(|&(a, b)| !raw.iter().any(|r| (r.a, r.b) == (a, b) || (r.a, r.b) == (b, a)));
    for &(a, b) in &links {
        raw.push(Raw { a, b, line: u32::MAX, from: 0.0, to: 0.0, pts: vec![at[a as usize], at[b as usize]], class: Class::Off, flags: 0, name: u32::MAX });
    }
    links.len()
}
