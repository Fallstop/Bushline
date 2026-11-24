//! What a search hands back: the way as runs of one kind of line each.

use crate::Q;
use crate::class::{Attr, Class};
use topo_core::geom::Pt;

/// A stretch of the way over one kind of line.
#[derive(Clone, Debug, PartialEq)]
pub struct Run {
    pub class: Class,
    pub flags: u8,
    pub name: Option<String>,
    /// NZTM metres.
    pub points: Vec<Pt>,
    pub metres: f64,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Route {
    pub runs: Vec<Run>,
    pub metres: f64,
    /// False when no way along the network beat the straight line.
    pub followed: bool,
}

impl Route {
    /// The whole way as one line, shared points written once.
    pub fn line(&self) -> Vec<Pt> {
        let mut out: Vec<Pt> = Vec::new();
        for r in &self.runs {
            out.extend(r.points.iter().skip(usize::from(!out.is_empty())));
        }
        out
    }
    /// Metres by class, in order of first use.
    pub fn by_class(&self) -> Vec<(Class, f64)> {
        let mut out: Vec<(Class, f64)> = Vec::new();
        for r in &self.runs {
            match out.iter_mut().find(|(c, _)| *c == r.class) {
                Some((_, m)) => *m += r.metres,
                None => out.push((r.class, r.metres)),
            }
        }
        out
    }
}

/// Builds a route piece by piece, joining pieces of the same kind.
pub(crate) struct Builder {
    quantum: f64,
    runs: Vec<Run>,
}

impl Builder {
    pub fn new(quantum: f64) -> Builder {
        Builder { quantum, runs: Vec::new() }
    }
    pub fn off(&mut self, a: (f64, f64), b: (f64, f64)) {
        // Under half a metre is the point sitting on the line, not a stretch off it.
        if (a.0 - b.0).hypot(a.1 - b.1) * self.quantum >= 0.5 {
            self.push(Class::Off, 0, None, vec![a, b]);
        }
    }
    pub fn edge(&mut self, attr: &Attr, name: Option<&str>, pts: Vec<(f64, f64)>) {
        self.push(attr.class, attr.flags, name, pts);
    }
    fn push(&mut self, class: Class, flags: u8, name: Option<&str>, pts: Vec<(f64, f64)>) {
        let points: Vec<Pt> = pts.iter().map(|p| Pt::new(p.0 * self.quantum, p.1 * self.quantum)).collect();
        let metres: f64 = points.windows(2).map(|w| w[0].dist(w[1])).sum();
        if metres == 0.0 {
            return;
        }
        match self.runs.last_mut() {
            Some(r) if r.class == class && r.flags == flags && r.name.as_deref() == name => {
                r.points.extend(points.into_iter().skip(1));
                r.metres += metres;
            }
            _ => self.runs.push(Run { class, flags, name: name.map(str::to_string), points, metres }),
        }
    }
    pub fn finish(self, followed: bool) -> Route {
        let metres = self.runs.iter().map(|r| r.metres).sum();
        Route { runs: self.runs, metres, followed }
    }
}

/// The part of a line between two distances along it (lattice steps), in the
/// direction from `from` to `to`.
pub(crate) fn cut(line: &[Q], from: f64, to: f64) -> Vec<(f64, f64)> {
    let (lo, hi) = (from.min(to), from.max(to));
    let mut out = Vec::new();
    let mut run = 0.0;
    for w in line.windows(2) {
        let (a, b) = ((f64::from(w[0].0), f64::from(w[0].1)), (f64::from(w[1].0), f64::from(w[1].1)));
        let len = (b.0 - a.0).hypot(b.1 - a.1);
        let (s, e) = (run, run + len);
        run = e;
        if e < lo || s > hi || len == 0.0 {
            continue;
        }
        let at = |d: f64| {
            let t = ((d - s) / len).clamp(0.0, 1.0);
            (a.0 + (b.0 - a.0) * t, a.1 + (b.1 - a.1) * t)
        };
        if out.is_empty() {
            out.push(at(lo));
        }
        let p = at(hi.min(e));
        if out.last() != Some(&p) {
            out.push(p);
        }
    }
    if out.len() == 1 {
        out.push(out[0]);
    }
    if from > to {
        out.reverse();
    }
    out
}
