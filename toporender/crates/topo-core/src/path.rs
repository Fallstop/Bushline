//! Symbol geometry: paths in paper millimetres, y down, origin at the anchor.

use crate::geom::Pt;
use anyhow::{Result, anyhow, bail};

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Seg {
    Move(Pt),
    Line(Pt),
    Quad(Pt, Pt),
    Cubic(Pt, Pt, Pt),
    Close,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Path(pub Vec<Seg>);

/// Row-major 2x3 affine: x' = a*x + c*y + e, y' = b*x + d*y + f.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Affine(pub [f64; 6]);

impl Affine {
    pub const IDENTITY: Affine = Affine([1.0, 0.0, 0.0, 1.0, 0.0, 0.0]);
    pub fn scale(s: f64) -> Self {
        Affine([s, 0.0, 0.0, s, 0.0, 0.0])
    }
    pub fn translate(x: f64, y: f64) -> Self {
        Affine([1.0, 0.0, 0.0, 1.0, x, y])
    }
    /// Clockwise rotation in a y-down frame.
    pub fn rotate(rad: f64) -> Self {
        let (s, c) = rad.sin_cos();
        Affine([c, s, -s, c, 0.0, 0.0])
    }
    /// `self` applied after `first`.
    pub fn after(self, first: Affine) -> Affine {
        let (m, n) = (self.0, first.0);
        Affine([
            m[0] * n[0] + m[2] * n[1],
            m[1] * n[0] + m[3] * n[1],
            m[0] * n[2] + m[2] * n[3],
            m[1] * n[2] + m[3] * n[3],
            m[0] * n[4] + m[2] * n[5] + m[4],
            m[1] * n[4] + m[3] * n[5] + m[5],
        ])
    }
    pub fn apply(&self, p: Pt) -> Pt {
        let m = self.0;
        Pt::new(m[0] * p.x + m[2] * p.y + m[4], m[1] * p.x + m[3] * p.y + m[5])
    }
}

impl Path {
    pub fn transform(&self, t: Affine) -> Path {
        Path(
            self.0
                .iter()
                .map(|s| match *s {
                    Seg::Move(p) => Seg::Move(t.apply(p)),
                    Seg::Line(p) => Seg::Line(t.apply(p)),
                    Seg::Quad(a, p) => Seg::Quad(t.apply(a), t.apply(p)),
                    Seg::Cubic(a, b, p) => Seg::Cubic(t.apply(a), t.apply(b), t.apply(p)),
                    Seg::Close => Seg::Close,
                })
                .collect(),
        )
    }

    pub fn circle(cx: f64, cy: f64, r: f64) -> Path {
        // Four cubic arcs; k is the standard quarter-circle control distance.
        let k = 0.552_284_749_831 * r;
        let p = Pt::new;
        Path(vec![
            Seg::Move(p(cx + r, cy)),
            Seg::Cubic(p(cx + r, cy + k), p(cx + k, cy + r), p(cx, cy + r)),
            Seg::Cubic(p(cx - k, cy + r), p(cx - r, cy + k), p(cx - r, cy)),
            Seg::Cubic(p(cx - r, cy - k), p(cx - k, cy - r), p(cx, cy - r)),
            Seg::Cubic(p(cx + k, cy - r), p(cx + r, cy - k), p(cx + r, cy)),
            Seg::Close,
        ])
    }

    pub fn rect(x: f64, y: f64, w: f64, h: f64) -> Path {
        let p = Pt::new;
        Path(vec![Seg::Move(p(x, y)), Seg::Line(p(x + w, y)), Seg::Line(p(x + w, y + h)), Seg::Line(p(x, y + h)), Seg::Close])
    }

    pub fn polyline(pts: &[Pt], close: bool) -> Path {
        let mut segs: Vec<Seg> = pts.iter().enumerate().map(|(i, p)| if i == 0 { Seg::Move(*p) } else { Seg::Line(*p) }).collect();
        if close {
            segs.push(Seg::Close);
        }
        Path(segs)
    }

    /// SVG path data subset: M L H V C S Q T Z, absolute and relative. No arcs.
    pub fn parse_svg(d: &str) -> Result<Path> {
        let mut nums = Lexer { s: d.as_bytes(), i: 0 };
        let (mut segs, mut cur, mut start) = (Vec::new(), Pt::default(), Pt::default());
        let mut last_ctrl: Option<Pt> = None;
        let mut cmd = b' ';
        while let Some(c) = nums.command(cmd)? {
            cmd = c;
            let rel = c.is_ascii_lowercase();
            let base = if rel { cur } else { Pt::default() };
            let pt = |n: &mut Lexer| -> Result<Pt> { Ok(Pt::new(base.x + n.num()?, base.y + n.num()?)) };
            let mut ctrl = None;
            match c.to_ascii_uppercase() {
                b'M' => {
                    cur = pt(&mut nums)?;
                    start = cur;
                    segs.push(Seg::Move(cur));
                    // Subsequent coordinate pairs after a moveto are implicit linetos.
                    cmd = if rel { b'l' } else { b'L' };
                }
                b'L' => {
                    cur = pt(&mut nums)?;
                    segs.push(Seg::Line(cur));
                }
                b'H' => {
                    cur = Pt::new(nums.num()? + if rel { cur.x } else { 0.0 }, cur.y);
                    segs.push(Seg::Line(cur));
                }
                b'V' => {
                    cur = Pt::new(cur.x, nums.num()? + if rel { cur.y } else { 0.0 });
                    segs.push(Seg::Line(cur));
                }
                b'C' | b'S' => {
                    let a = if c.eq_ignore_ascii_case(&b'C') { pt(&mut nums)? } else { reflect(cur, last_ctrl) };
                    let (b, p) = (pt(&mut nums)?, pt(&mut nums)?);
                    segs.push(Seg::Cubic(a, b, p));
                    (ctrl, cur) = (Some(b), p);
                }
                b'Q' | b'T' => {
                    let a = if c.eq_ignore_ascii_case(&b'Q') { pt(&mut nums)? } else { reflect(cur, last_ctrl) };
                    let p = pt(&mut nums)?;
                    segs.push(Seg::Quad(a, p));
                    (ctrl, cur) = (Some(a), p);
                }
                b'Z' => {
                    segs.push(Seg::Close);
                    cur = start;
                }
                other => bail!("unsupported path command `{}` in `{d}`", other as char),
            }
            last_ctrl = ctrl;
        }
        Ok(Path(segs))
    }
}

fn reflect(cur: Pt, ctrl: Option<Pt>) -> Pt {
    ctrl.map_or(cur, |c| Pt::new(2.0 * cur.x - c.x, 2.0 * cur.y - c.y))
}

struct Lexer<'a> {
    s: &'a [u8],
    i: usize,
}

impl Lexer<'_> {
    fn skip(&mut self) {
        while self.i < self.s.len() && (self.s[self.i].is_ascii_whitespace() || self.s[self.i] == b',') {
            self.i += 1;
        }
    }
    /// Next command letter, or `prev` again when more numbers follow (implicit repeat).
    fn command(&mut self, prev: u8) -> Result<Option<u8>> {
        self.skip();
        let Some(&c) = self.s.get(self.i) else { return Ok(None) };
        if c.is_ascii_alphabetic() {
            self.i += 1;
            return Ok(Some(c));
        }
        if prev == b' ' || prev.eq_ignore_ascii_case(&b'z') {
            bail!("path data must start with a command");
        }
        Ok(Some(prev))
    }
    fn num(&mut self) -> Result<f64> {
        self.skip();
        let st = self.i;
        let mut seen_dot = false;
        while let Some(&c) = self.s.get(self.i) {
            let sign_ok = self.i == st || matches!(self.s[self.i - 1], b'e' | b'E');
            let ok = c.is_ascii_digit() || (c == b'.' && !seen_dot) || ((c == b'-' || c == b'+') && sign_ok) || ((c == b'e' || c == b'E') && self.i > st);
            if !ok {
                break;
            }
            seen_dot |= c == b'.';
            self.i += 1;
        }
        let txt = std::str::from_utf8(&self.s[st..self.i])?;
        txt.parse().map_err(|_| anyhow!("bad number `{txt}` in path data"))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_relative_and_implicit() {
        let p = Path::parse_svg("M1,2 3,4 h-1 v2 c1 1 2 2 3 3z").unwrap();
        assert_eq!(p.0.len(), 6);
        assert_eq!(p.0[1], Seg::Line(Pt::new(3.0, 4.0)));
        assert_eq!(p.0[3], Seg::Line(Pt::new(2.0, 6.0)));
        assert_eq!(p.0[4], Seg::Cubic(Pt::new(3.0, 7.0), Pt::new(4.0, 8.0), Pt::new(5.0, 9.0)));
    }
}
