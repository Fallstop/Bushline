//! From lines and junction sites to edges: split, merge through pass-through
//! junctions, simplify and move onto the lattice.

use crate::node::{Sets, Sites};
use crate::segs::cut;
use crate::{Line, Options, Stats};
use topo_core::geom::{Pt, line_length};
use topo_net::encode::EdgeIn;
use topo_net::{Class, Q};

/// An edge before it is on the lattice.
pub struct Raw {
    pub a: u32,
    pub b: u32,
    /// The line it was cut from, and the stretch of it.
    pub line: u32,
    pub from: f64,
    pub to: f64,
    pub pts: Vec<Pt>,
    pub class: Class,
    pub flags: u8,
    pub name: u32,
}

impl Raw {
    fn same_kind(&self, o: &Raw) -> bool {
        (self.class, self.flags, self.name) == (o.class, o.flags, o.name)
    }
}

/// Cuts every line at its junctions. Returns junction positions and the edges.
pub fn split(lines: &[Line], mut sites: Sites, opts: &Options) -> (Vec<Pt>, Vec<Raw>) {
    let mut sets = Sets::new(sites.at.len());
    for (i, l) in lines.iter().enumerate() {
        sites.cuts.push(crate::node::Cut { line: i as u32, along: 0.0, site: 2 * i as u32 });
        sites.cuts.push(crate::node::Cut { line: i as u32, along: line_length(&l.pts), site: 2 * i as u32 + 1 });
    }
    sites.cuts.sort_by(|a, b| (a.line, a.along, a.site).partial_cmp(&(b.line, b.along, b.site)).expect("finite"));
    for w in sites.cuts.windows(2) {
        if w[0].line == w[1].line && w[1].along - w[0].along <= opts.tol {
            sets.union(w[0].site, w[1].site);
        }
    }
    for (i, l) in lines.iter().enumerate() {
        // A closed line's two ends are one junction.
        if l.pts[0].dist(l.pts[l.pts.len() - 1]) <= opts.tol {
            sets.union(2 * i as u32, 2 * i as u32 + 1);
        }
    }
    let mut number = vec![u32::MAX; sites.at.len()];
    let mut at = Vec::new();
    let mut node = |sets: &mut Sets, site: u32| {
        let root = sets.find(site) as usize;
        if number[root] == u32::MAX {
            number[root] = at.len() as u32;
            at.push(sites.at[root]);
        }
        number[root]
    };
    let mut raw = Vec::new();
    for run in sites.cuts.chunk_by(|a, b| a.line == b.line) {
        let l = &lines[run[0].line as usize];
        let mut last = (node(&mut sets, run[0].site), run[0].along);
        for c in &run[1..] {
            let n = node(&mut sets, c.site);
            if n == last.0 && c.along - last.1 <= opts.tol {
                continue;
            }
            raw.push(Raw {
                a: last.0,
                b: n,
                line: c.line,
                from: last.1,
                to: c.along,
                pts: cut(&l.pts, last.1, c.along),
                class: l.class,
                flags: l.flags,
                name: l.name,
            });
            last = (n, c.along);
        }
    }
    for r in &mut raw {
        // The junction's position is the truth; the edge's shape ends on it.
        if r.pts.len() < 2 {
            r.pts = vec![at[r.a as usize], at[r.b as usize]];
        }
        r.pts[0] = at[r.a as usize];
        *r.pts.last_mut().expect("two points") = at[r.b as usize];
    }
    (at, raw)
}

/// Joins edges through junctions where exactly two edges of the same kind meet.
pub fn contract(nodes: usize, raw: Vec<Raw>) -> Vec<Raw> {
    let mut at: Vec<Vec<u32>> = vec![Vec::new(); nodes];
    for (i, r) in raw.iter().enumerate() {
        at[r.a as usize].push(i as u32);
        at[r.b as usize].push(i as u32);
    }
    let through = |n: u32| {
        let e = &at[n as usize];
        e.len() == 2 && e[0] != e[1] && raw[e[0] as usize].same_kind(&raw[e[1] as usize])
    };
    let mut used = vec![false; raw.len()];
    let mut out = Vec::new();
    let chain = |start: u32, first: u32, used: &mut Vec<bool>| {
        let (mut node, mut e) = (start, first);
        let mut pts: Vec<Pt> = Vec::new();
        loop {
            used[e as usize] = true;
            let r = &raw[e as usize];
            let forward = r.a == node;
            let mut piece = r.pts.clone();
            if !forward {
                piece.reverse();
            }
            pts.extend(piece.into_iter().skip(usize::from(!pts.is_empty())));
            node = if forward { r.b } else { r.a };
            if node == start || !through(node) {
                break;
            }
            let next = at[node as usize].iter().copied().find(|&n| n != e).expect("two edges");
            if used[next as usize] {
                break;
            }
            e = next;
        }
        let r = &raw[first as usize];
        Raw { a: start, b: node, line: r.line, from: 0.0, to: 0.0, pts, class: r.class, flags: r.flags, name: r.name }
    };
    for (i, r) in raw.iter().enumerate() {
        for end in [r.a, r.b] {
            if !used[i] && !through(end) {
                out.push(chain(end, i as u32, &mut used));
            }
        }
    }
    // What is left are rings with no junction on them: any point will do.
    for (i, r) in raw.iter().enumerate() {
        if !used[i] {
            out.push(chain(r.a, i as u32, &mut used));
        }
    }
    out
}

/// Simplifies, moves onto the lattice and renumbers the junctions still in use.
pub fn finish(at: &[Pt], raw: Vec<Raw>, opts: &Options, stats: &mut Stats) -> (Vec<Q>, Vec<EdgeIn>) {
    let mut number = vec![u32::MAX; at.len()];
    let mut nodes: Vec<Q> = Vec::new();
    let mut node = |n: u32| {
        if number[n as usize] == u32::MAX {
            number[n as usize] = nodes.len() as u32;
            nodes.push(opts.grid.q(at[n as usize]));
        }
        number[n as usize]
    };
    let mut edges = Vec::with_capacity(raw.len());
    for r in raw {
        *stats.km.entry(r.class).or_default() += line_length(&r.pts) / 1000.0;
        let (a, b) = (node(r.a), node(r.b));
        let mut mid: Vec<Q> = Vec::new();
        let (first, last) = (opts.grid.q(r.pts[0]), opts.grid.q(r.pts[r.pts.len() - 1]));
        for p in simplify(&r.pts, opts.simplify) {
            let q = opts.grid.q(p);
            if q != *mid.last().unwrap_or(&first) {
                mid.push(q);
            }
        }
        while mid.last() == Some(&last) {
            mid.pop();
        }
        stats.points += mid.len();
        edges.push(EdgeIn { a, b, class: r.class, flags: r.flags, name: r.name, mid });
    }
    (stats.junctions, stats.edges) = (nodes.len(), edges.len());
    (nodes, edges)
}

/// Douglas–Peucker: the points between the ends that the line needs to stay within `tol`.
fn simplify(pts: &[Pt], tol: f64) -> Vec<Pt> {
    let mut keep = vec![false; pts.len()];
    let mut stack = vec![(0, pts.len() - 1)];
    while let Some((a, b)) = stack.pop() {
        let (mut worst, mut far) = (0, tol);
        for i in a + 1..b {
            let d = crate::segs::on_segment(pts[i], pts[a], pts[b]).1.sqrt();
            if d > far {
                (worst, far) = (i, d);
            }
        }
        if worst > 0 {
            keep[worst] = true;
            stack.extend([(a, worst), (worst, b)]);
        }
    }
    (1..pts.len() - 1).filter(|&i| keep[i]).map(|i| pts[i]).collect()
}
