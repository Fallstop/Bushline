//! The way between two points: A* over the tiles, pausing whenever it reaches
//! a tile the device has not loaded yet.

use crate::class::Profile;
use crate::file::Grid;
use crate::graph::{Graph, NodeId};
use crate::route::{Builder, Route, cut};
use crate::snap::{Snap, snaps};
use std::cmp::Ordering;
use std::collections::{BinaryHeap, HashMap};
use std::hash::{BuildHasherDefault, Hasher};
use topo_core::geom::Pt;

pub enum Outcome {
    /// Load these tiles (`Graph::insert`) and call `run` again.
    Need(Vec<u32>),
    Done(Route),
}

/// Junction ids are already well spread; multiplying is hash enough.
#[derive(Default)]
struct IdHasher(u64);
impl Hasher for IdHasher {
    fn finish(&self) -> u64 {
        self.0
    }
    fn write(&mut self, bytes: &[u8]) {
        for &b in bytes {
            self.0 = (self.0 ^ u64::from(b)).wrapping_mul(0x0100_0000_01b3);
        }
    }
    fn write_u32(&mut self, v: u32) {
        self.0 = (self.0.rotate_left(26) ^ u64::from(v)).wrapping_mul(0x9e37_79b9_7f4a_7c15);
    }
}
type Map<V> = HashMap<NodeId, V, BuildHasherDefault<IdHasher>>;

#[derive(Clone, Copy)]
enum Prev {
    /// Reached straight from a start snap, towards its edge's far end or near end.
    Start { snap: u32, far: bool },
    /// Reached along `edge` of `from`'s tile; `rev` when walked from far end to near.
    Edge { from: NodeId, edge: u32, rev: bool },
}

#[derive(Clone, Copy)]
enum Finish {
    Straight,
    /// Both points on one edge.
    Direct {
        start: u32,
        goal: u32,
    },
    /// Through the network to a junction of the goal's edge.
    Via {
        node: NodeId,
        goal: u32,
    },
}

struct Seen {
    g: f64,
    prev: Prev,
    done: bool,
}

struct Open {
    f: f64,
    g: f64,
    node: NodeId,
}
impl PartialEq for Open {
    fn eq(&self, o: &Open) -> bool {
        self.f == o.f
    }
}
impl Eq for Open {}
impl PartialOrd for Open {
    fn partial_cmp(&self, o: &Open) -> Option<Ordering> {
        Some(self.cmp(o))
    }
}
impl Ord for Open {
    fn cmp(&self, o: &Open) -> Ordering {
        o.f.total_cmp(&self.f)
    }
}

pub struct Search {
    quantum: f64,
    from: (f64, f64),
    to: (f64, f64),
    profile: Profile,
    floor: f64,
    ends: Option<(Vec<Snap>, Vec<Snap>)>,
    /// The second try: every edge within the far reach is a place to join.
    wide: bool,
    open: BinaryHeap<Open>,
    seen: Map<Seen>,
    /// Junctions of the goal snaps' edges: which snap, and whether it is the far end.
    goals: Map<Vec<(u32, bool)>>,
    best: f64,
    finish: Finish,
    /// Junctions expanded so far.
    pub settled: usize,
}

impl Search {
    /// `from` and `to` are NZTM metres.
    pub fn new(grid: &Grid, from: Pt, to: Pt, profile: Profile) -> Search {
        let q = |p: Pt| (p.x / grid.quantum, p.y / grid.quantum);
        let floor = profile.factor.iter().copied().fold(f32::INFINITY, f32::min);
        Search {
            quantum: grid.quantum,
            from: q(from),
            to: q(to),
            floor: f64::from(floor),
            profile,
            ends: None,
            wide: false,
            open: BinaryHeap::new(),
            seen: Map::default(),
            goals: Map::default(),
            best: f64::INFINITY,
            finish: Finish::Straight,
            settled: 0,
        }
    }

    /// Runs until the way is known or a tile is missing.
    pub fn run(&mut self, g: &Graph) -> Outcome {
        if self.ends.is_none() {
            let (a, b) = (snaps(g, &self.profile, self.from, self.wide), snaps(g, &self.profile, self.to, self.wide));
            let (starts, goals) = match (a, b) {
                (Ok(a), Ok(b)) => (a, b),
                (a, b) => {
                    let mut need: Vec<u32> = a.err().into_iter().chain(b.err()).flatten().collect();
                    need.sort_unstable();
                    need.dedup();
                    return Outcome::Need(need);
                }
            };
            self.begin(g, &starts, &goals);
            self.ends = Some((starts, goals));
        }
        while let Some(top) = self.open.peek() {
            if top.f >= self.best || self.settled >= self.profile.most_settled {
                break;
            }
            let Open { g: cost, node, .. } = *top;
            let Some(tile) = g.tile(node.tile) else { return Outcome::Need(vec![node.tile]) };
            self.open.pop();
            match self.seen.get_mut(&node) {
                Some(s) if s.g == cost && !s.done => s.done = true,
                _ => continue,
            }
            self.settled += 1;
            if let Some(ends) = self.goals.get(&node) {
                let goals = &self.ends.as_ref().expect("set above").1;
                for &(i, far) in ends {
                    let total = cost + self.tail(g, &goals[i as usize], far);
                    if total < self.best {
                        (self.best, self.finish) = (total, Finish::Via { node, goal: i });
                    }
                }
            }
            for (e, at_far) in tile.edges_at(node.node) {
                let edge = &tile.edges[e as usize];
                let rate = self.profile.cost(&tile.attrs[edge.attr as usize]);
                if !rate.is_finite() {
                    continue;
                }
                let line = tile.line(e);
                let (other, at) = if at_far { (NodeId { tile: node.tile, node: edge.a }, line[0]) } else { (tile.far(node.tile, edge), line[line.len() - 1]) };
                self.reach(other, at, cost + f64::from(edge.len) * rate, Prev::Edge { from: node, edge: e, rev: at_far });
            }
        }
        // The nearest line may be a stray piece that joins nothing (a spur cut
        // off by a hut, a fragment across a river). Before settling for the
        // straight line, try again from every line within the far reach.
        if matches!(self.finish, Finish::Straight) && !self.wide && self.settled < self.profile.most_settled {
            self.wide = true;
            self.ends = None;
            self.open.clear();
            self.seen.clear();
            self.goals.clear();
            return self.run(g);
        }
        Outcome::Done(self.assemble(g))
    }

    fn begin(&mut self, g: &Graph, starts: &[Snap], goals: &[Snap]) {
        let off = self.profile.off();
        self.best = f64::from(self.profile.straight) * (self.from.0 - self.to.0).hypot(self.from.1 - self.to.1) * self.quantum;
        if goals.is_empty() {
            // Nothing to reach: do not wander the network looking for it.
            return;
        }
        for (j, goal) in goals.iter().enumerate() {
            let tile = g.tile(goal.tile).expect("snapped tiles are loaded");
            let e = &tile.edges[goal.edge as usize];
            self.goals.entry(NodeId { tile: goal.tile, node: e.a }).or_default().push((j as u32, false));
            self.goals.entry(tile.far(goal.tile, e)).or_default().push((j as u32, true));
        }
        for (i, s) in starts.iter().enumerate() {
            let tile = g.tile(s.tile).expect("snapped tiles are loaded");
            let e = &tile.edges[s.edge as usize];
            let rate = self.profile.cost(&tile.attrs[e.attr as usize]);
            let (key, along) = s.key(g);
            for (j, goal) in goals.iter().enumerate() {
                let (other, there) = goal.key(g);
                let total = off * (s.dist + goal.dist) + (along - there).abs() * rate;
                if other == key && total < self.best {
                    (self.best, self.finish) = (total, Finish::Direct { start: i as u32, goal: j as u32 });
                }
            }
            let line = tile.line(s.edge);
            let lead = off * s.dist;
            self.reach(NodeId { tile: s.tile, node: e.a }, line[0], lead + s.along * rate, Prev::Start { snap: i as u32, far: false });
            self.reach(tile.far(s.tile, e), line[line.len() - 1], lead + (f64::from(e.len) - s.along) * rate, Prev::Start { snap: i as u32, far: true });
        }
    }

    /// Cost from a junction of the goal's edge to the goal point itself.
    fn tail(&self, g: &Graph, goal: &Snap, far: bool) -> f64 {
        let tile = g.tile(goal.tile).expect("snapped tiles are loaded");
        let e = &tile.edges[goal.edge as usize];
        let along = if far { f64::from(e.len) - goal.along } else { goal.along };
        along * self.profile.cost(&tile.attrs[e.attr as usize]) + self.profile.off() * goal.dist
    }

    fn reach(&mut self, node: NodeId, at: (i32, i32), cost: f64, prev: Prev) {
        if self.seen.get(&node).is_some_and(|s| s.g <= cost) {
            return;
        }
        self.seen.insert(node, Seen { g: cost, prev, done: false });
        let h = (f64::from(at.0) - self.to.0).hypot(f64::from(at.1) - self.to.1) * self.quantum * self.floor;
        self.open.push(Open { f: cost + h, g: cost, node });
    }

    fn assemble(&self, g: &Graph) -> Route {
        let mut out = Builder::new(self.quantum);
        let Some((starts, goals)) = &self.ends else { unreachable!("assembled before snapping") };
        let q = self.quantum;
        let piece = |out: &mut Builder, s: &Snap, from: f64, to: f64| {
            let tile = g.tile(s.tile).expect("snapped tiles are loaded");
            let attr = &tile.attrs[tile.edges[s.edge as usize].attr as usize];
            out.edge(attr, tile.name(attr), cut(tile.line(s.edge), from / q, to / q));
        };
        let len = |s: &Snap| f64::from(g.tile(s.tile).expect("loaded").edges[s.edge as usize].len);
        match self.finish {
            Finish::Straight => {
                out.off(self.from, self.to);
                return out.finish(false);
            }
            Finish::Direct { start, goal } => {
                let (s, t) = (&starts[start as usize], &goals[goal as usize]);
                out.off(self.from, s.at);
                // The goal may have been read from the other tile's copy, which runs the other way.
                let there = if s.tile == t.tile { t.along } else { len(s) - t.along };
                piece(&mut out, s, s.along, there);
                out.off(t.at, self.to);
            }
            Finish::Via { node, goal } => {
                let mut steps = Vec::new();
                let mut at = node;
                let (snap, far) = loop {
                    match self.seen[&at].prev {
                        Prev::Start { snap, far } => break (snap, far),
                        Prev::Edge { from, edge, rev } => {
                            steps.push((from.tile, edge, rev));
                            at = from;
                        }
                    }
                };
                let s = &starts[snap as usize];
                out.off(self.from, s.at);
                piece(&mut out, s, s.along, if far { len(s) } else { 0.0 });
                for &(tile, edge, rev) in steps.iter().rev() {
                    let t = g.tile(tile).expect("walked tiles are loaded");
                    let attr = &t.attrs[t.edges[edge as usize].attr as usize];
                    let mut pts: Vec<(f64, f64)> = t.line(edge).iter().map(|p| (f64::from(p.0), f64::from(p.1))).collect();
                    if rev {
                        pts.reverse();
                    }
                    out.edge(attr, t.name(attr), pts);
                }
                let t = &goals[goal as usize];
                let tile = g.tile(t.tile).expect("snapped tiles are loaded");
                let far = NodeId { tile: t.tile, node: tile.edges[t.edge as usize].a } != node;
                piece(&mut out, t, if far { len(t) } else { 0.0 }, t.along);
                out.off(t.at, self.to);
            }
        }
        out.finish(true)
    }
}
