//! Motorway ramps. LINZ names a motorway's carriageways but not its ramps,
//! which are plain state highway in the data.

use crate::edges::Raw;
use topo_core::geom::{Pt, line_length};
use topo_net::Class;

/// Nothing longer is a ramp, so a mistake cannot run down a highway.
const LONGEST_RAMP: f64 = 2000.0;
/// How far along an edge its direction at a junction is taken, metres.
const LOOK: f64 = 25.0;

/// The direction an edge leaves junction `n` in, as a unit vector.
fn away(r: &Raw, n: u32) -> (f64, f64) {
    let from_a = r.a == n;
    let start = if from_a { r.pts[0] } else { r.pts[r.pts.len() - 1] };
    let mut at = start;
    let mut step = |p: Pt| {
        at = p;
        start.dist(p) >= LOOK
    };
    if from_a {
        r.pts.iter().skip(1).any(|&p| step(p));
    } else {
        r.pts.iter().rev().skip(1).any(|&p| step(p));
    }
    let d = start.dist(at).max(f64::MIN_POSITIVE);
    ((at.x - start.x) / d, (at.y - start.y) / d)
}

/// A highway edge is a ramp where it peels off a motorway that carries
/// straight on: a junction of highway and motorway edges only, two of the
/// motorway edges running through it in opposite directions, and the highway
/// edge leaving within 75 degrees of one of them. Where a motorway ends, its
/// carriageways arrive from one side and nothing runs through, so the highway
/// beyond stays a highway. Returns how many edges were marked.
pub fn mark(nodes: usize, raw: &mut [Raw]) -> usize {
    let mut at: Vec<Vec<u32>> = vec![Vec::new(); nodes];
    for (i, r) in raw.iter().enumerate() {
        at[r.a as usize].push(i as u32);
        if r.b != r.a {
            at[r.b as usize].push(i as u32);
        }
    }
    let dot = |a: (f64, f64), b: (f64, f64)| a.0 * b.0 + a.1 * b.1;
    let mut marked = 0;
    for _ in 0..3 {
        let ramps: Vec<usize> = (0..raw.len())
            .filter(|&i| {
                let r = &raw[i];
                r.class == Class::Highway
                    && r.a != r.b
                    && line_length(&r.pts) <= LONGEST_RAMP
                    && [r.a, r.b].iter().any(|&n| {
                        let e = &at[n as usize];
                        if e.len() < 3 || !e.iter().all(|&j| matches!(raw[j as usize].class, Class::Highway | Class::Motorway)) {
                            return false;
                        }
                        let ways: Vec<(f64, f64)> = e
                            .iter()
                            .filter(|&&j| raw[j as usize].class == Class::Motorway && raw[j as usize].a != raw[j as usize].b)
                            .map(|&j| away(&raw[j as usize], n))
                            .collect();
                        let through = ways.iter().enumerate().any(|(k, &a)| ways[k + 1..].iter().any(|&b| dot(a, b) < -0.707));
                        let mine = away(r, n);
                        through && ways.iter().any(|&w| dot(mine, w) > 0.259)
                    })
            })
            .collect();
        if ramps.is_empty() {
            break;
        }
        marked += ramps.len();
        for i in ramps {
            raw[i].class = Class::Motorway;
        }
    }
    marked
}
