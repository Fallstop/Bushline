//! Motorway ramps. LINZ names a motorway's carriageways but not its ramps,
//! which are plain state highway in the data.

use crate::edges::Raw;
use topo_core::geom::line_length;
use topo_net::Class;

/// Nothing longer is a ramp, so a mistake cannot run down a highway.
const LONGEST_RAMP: f64 = 2000.0;

/// A highway edge is a ramp where it leaves a fork made only of highway and
/// motorway edges, at least one of them motorway. Where a motorway simply
/// ends, two edges meet and the highway stays a highway. Returns how many
/// edges were marked.
pub fn mark(nodes: usize, raw: &mut [Raw]) -> usize {
    let mut at: Vec<Vec<u32>> = vec![Vec::new(); nodes];
    for (i, r) in raw.iter().enumerate() {
        at[r.a as usize].push(i as u32);
        at[r.b as usize].push(i as u32);
    }
    let mut marked = 0;
    for _ in 0..3 {
        let ramps: Vec<usize> = (0..raw.len())
            .filter(|&i| {
                let r = &raw[i];
                r.class == Class::Highway
                    && line_length(&r.pts) <= LONGEST_RAMP
                    && [r.a, r.b].iter().any(|&n| {
                        let e = &at[n as usize];
                        e.len() >= 3
                            && e.iter().all(|&j| matches!(raw[j as usize].class, Class::Highway | Class::Motorway))
                            && e.iter().any(|&j| raw[j as usize].class == Class::Motorway)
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
