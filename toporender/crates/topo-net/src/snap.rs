//! Where a point meets the network.

use crate::Q;
use crate::class::Profile;
use crate::graph::{Graph, NodeId};

/// A place on an edge near a point.
#[derive(Clone, Copy, Debug)]
pub struct Snap {
    pub tile: u32,
    pub edge: u32,
    /// The place itself, in lattice steps.
    pub at: (f64, f64),
    /// Metres along the edge from its near end.
    pub along: f64,
    /// Metres from the point to the edge.
    pub dist: f64,
}

/// What makes two copies of an edge the same edge: its junctions, its length
/// and its points, whichever tile and direction it was read in.
pub(crate) type EdgeKey = (NodeId, NodeId, u32, i64);

impl Snap {
    /// The edge's identity, and the metres along it measured from the lower junction.
    pub(crate) fn key(&self, g: &Graph) -> (EdgeKey, f64) {
        let tile = g.tile(self.tile).expect("a snap's tile is loaded");
        let e = &tile.edges[self.edge as usize];
        let (a, b) = (NodeId { tile: self.tile, node: e.a }, tile.far(self.tile, e));
        let sum = tile.line(self.edge).iter().fold(0i64, |s, p| s.wrapping_add(i64::from(p.0) * 31 + i64::from(p.1)));
        if a <= b { ((a, b, e.len.to_bits(), sum), self.along) } else { ((b, a, e.len.to_bits(), sum), f64::from(e.len) - self.along) }
    }
}

/// The nearest place on a line: metres along it (in lattice steps), the place,
/// and the squared distance to it.
pub(crate) fn nearest_on(line: &[Q], p: (f64, f64)) -> (f64, (f64, f64), f64) {
    let mut best = (0.0, (f64::from(line[0].0), f64::from(line[0].1)), f64::INFINITY);
    let mut run = 0.0;
    for w in line.windows(2) {
        let (ax, ay) = (f64::from(w[0].0), f64::from(w[0].1));
        let (dx, dy) = (f64::from(w[1].0) - ax, f64::from(w[1].1) - ay);
        let len2 = dx * dx + dy * dy;
        let t = if len2 == 0.0 { 0.0 } else { (((p.0 - ax) * dx + (p.1 - ay) * dy) / len2).clamp(0.0, 1.0) };
        let at = (ax + dx * t, ay + dy * t);
        let d2 = (at.0 - p.0).powi(2) + (at.1 - p.1).powi(2);
        let len = len2.sqrt();
        if d2 < best.2 {
            best = (run + len * t, at, d2);
        }
        run += len;
    }
    best
}

/// Usable edges near `p` (lattice steps), nearest first: all within the
/// profile's reach, or failing that the single nearest within its far reach.
/// `wide` takes the nearest edges within the far reach whatever is close, for
/// when the first choice led nowhere. `Err` lists tiles that must be loaded first.
pub(crate) fn snaps(g: &Graph, profile: &Profile, p: (f64, f64), wide: bool) -> Result<Vec<Snap>, Vec<u32>> {
    if wide {
        return within(g, profile, p, profile.far_reach);
    }
    let near = within(g, profile, p, profile.reach)?;
    if !near.is_empty() {
        return Ok(near);
    }
    let mut far = within(g, profile, p, profile.far_reach)?;
    far.truncate(1);
    Ok(far)
}

/// The nearest usable place on the network within `reach` metres of `p`
/// (lattice steps), for moving a tapped point onto the line beside it.
pub fn nearest(g: &Graph, profile: &Profile, p: (f64, f64), reach: f64) -> Result<Option<Snap>, Vec<u32>> {
    Ok(within(g, profile, p, reach)?.into_iter().next())
}

fn within(g: &Graph, profile: &Profile, p: (f64, f64), reach: f64) -> Result<Vec<Snap>, Vec<u32>> {
    let quantum = g.header.grid.quantum;
    let r = reach / quantum;
    let (min, max) = (((p.0 - r).floor() as i32, (p.1 - r).floor() as i32), ((p.0 + r).ceil() as i32, (p.1 + r).ceil() as i32));
    let missing = g.missing(min, max);
    if !missing.is_empty() {
        return Err(missing);
    }
    let mut out: Vec<Snap> = Vec::new();
    for index in g.header.tiles_in(min, max) {
        let tile = g.tile(index).expect("checked above");
        for (i, e) in tile.edges.iter().enumerate() {
            if e.min.0 > max.0 || e.max.0 < min.0 || e.min.1 > max.1 || e.max.1 < min.1 || !profile.cost(&tile.attrs[e.attr as usize]).is_finite() {
                continue;
            }
            let (along, at, d2) = nearest_on(tile.line(i as u32), p);
            if d2 <= r * r {
                out.push(Snap { tile: index, edge: i as u32, at, along: along * quantum, dist: d2.sqrt() * quantum });
            }
        }
    }
    out.sort_by(|a, b| a.dist.total_cmp(&b.dist));
    // An edge between two tiles is in both; keep one copy.
    let mut kept: Vec<Snap> = Vec::new();
    let mut keys = Vec::new();
    for s in out {
        let key = s.key(g).0;
        if !keys.contains(&key) {
            keys.push(key);
            kept.push(s);
            if kept.len() == profile.candidates {
                break;
            }
        }
    }
    Ok(kept)
}
