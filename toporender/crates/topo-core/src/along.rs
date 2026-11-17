//! Work along an outline: making room behind it, and placing or bending symbols along it.

use crate::draw::{MarkersDraw, Placement};
use crate::geom::{Pt, SegmentGrid, line_length, offset_line, point_at};
use crate::path::Seg;
use crate::scene::{Instance, StrokeStyle, Symbol};

/// `line`, which has its polygon on its right, moved outward by `shift`
/// where the polygon behind it is narrower than `depth`, ramping in and out
/// over a piece (at most `piece` long) and rounding the corners it moves, as
/// a buffer would. The room is what lies between the line and the part of
/// the outline facing it: all of it when that part is only in `all` (it is
/// not drawn), half when it is in `drawn` (it moves out to meet this one). A
/// corner's other arm does not face the line, so corners stay put.
pub fn make_room(line: &[Pt], all: &SegmentGrid, drawn: &SegmentGrid, depth: f64, shift: f64, piece: f64) -> Vec<Pt> {
    let room = |p: Pt, dir: Pt| {
        let inward = Pt::new(dir.y, -dir.x);
        // Facing: running back the other way, as a square corner's other arm does not.
        let facing = |(d, along): (f64, Option<Pt>)| along.filter(|a| a.x * dir.x + a.y * dir.y < -0.3).map(|_| d);
        let skip = piece / 16.0;
        match (facing(all.hit(p, inward, skip, 2.0 * depth)), facing(drawn.hit(p, inward, skip, 2.0 * depth))) {
            (Some(a), Some(d)) if d <= a + 1e-6 => d / 2.0,
            (Some(a), _) => a,
            _ => depth,
        }
    };
    // Where each piece starts, how far along its middle is, and whether it is narrow behind it.
    let (mut pts, mut mids, mut narrow) = (Vec::new(), Vec::new(), Vec::new());
    let mut total = 0.0;
    for w in line.windows(2) {
        let len = w[0].dist(w[1]);
        if len <= 1e-9 {
            continue;
        }
        let dir = Pt::new((w[1].x - w[0].x) / len, (w[1].y - w[0].y) / len);
        let n = (len / piece).ceil().max(1.0);
        for i in 0..n as usize {
            let (a, b) = (w[0].lerp(w[1], i as f64 / n), w[0].lerp(w[1], (i + 1) as f64 / n));
            // The middle of three soundings, so one stray ray does not decide.
            let mut rooms = [0.2, 0.5, 0.8].map(|t| room(a.lerp(b, t), dir));
            rooms.sort_by(f64::total_cmp);
            pts.push(a);
            mids.push(total + (i as f64 + 0.5) * len / n);
            narrow.push(rooms[1] < depth);
        }
        total += len;
    }
    if !narrow.contains(&true) {
        return line.to_vec();
    }
    pts.push(line[line.len() - 1]);
    let (n, ring) = (narrow.len(), line.len() > 3 && line[0].dist(line[line.len() - 1]) <= 1e-9);
    // A piece moves when most of those within twice `depth` along the line
    // are narrow, so that the line does not flicker in and out, and a small
    // ring moves as a whole.
    let out: Vec<bool> = (0..n)
        .map(|i| {
            let near = |j: &usize| {
                let d = (mids[*j] - mids[i]).abs();
                d.min(if ring { total - d } else { d }) <= 2.0 * depth
            };
            let (yes, all) = (0..n).filter(near).fold((0, 0), |(yes, all), j| (yes + narrow[j] as u32, all + 1));
            2 * yes > all
        })
        .collect();
    // A point goes out by the mean of the pieces either side of it.
    let by = |i: usize| {
        let before = if i > 0 { out[i - 1] } else { out[if ring { n - 1 } else { 0 }] };
        shift * (before as u8 + out[i.min(n - 1)] as u8) as f64 / 2.0
    };
    let left = |a: Pt, b: Pt| Pt::new(-(b.y - a.y) / a.dist(b), (b.x - a.x) / a.dist(b));
    // In a notch the ends of a short piece cross over, turning it round. A
    // point now reached more than 60 degrees off the way the line ran into
    // it is left out.
    let backwards = |from: Pt, to: Pt, i: usize| {
        let (a, b) = if i > 0 { (pts[i - 1], pts[i]) } else { (pts[n - 1], pts[n]) };
        (to.x - from.x) * (b.x - a.x) + (to.y - from.y) * (b.y - a.y) <= 0.5 * from.dist(to) * a.dist(b)
    };
    let mut moved: Vec<Pt> = Vec::with_capacity(pts.len());
    for i in 0..if ring { n } else { n + 1 } {
        let (p, d) = (pts[i], by(i));
        let before = if i > 0 { Some(left(pts[i - 1], p)) } else { ring.then(|| left(pts[n - 1], pts[n])) };
        let after = (i < n).then(|| left(p, pts[i + 1]));
        let first = moved.len();
        match (before, after) {
            (Some(a), Some(b)) => {
                // The turn from one side's square to the other's; negative
                // turns right, which opens a gap on the outside.
                let turn = (a.x * b.y - a.y * b.x).atan2(a.x * b.x + a.y * b.y);
                // A wide gap is closed with an arc, in steps of 20 degrees
                // at most; anything else with one point on the bisector.
                let steps = if d > 0.0 && turn < -0.35 { (-turn / 0.35).ceil() } else { 0.0 };
                for k in 0..=steps as usize {
                    let (sin, cos) = (turn * if steps > 0.0 { k as f64 / steps } else { 0.5 }).sin_cos();
                    moved.push(Pt::new(p.x + (a.x * cos - a.y * sin) * d, p.y + (a.x * sin + a.y * cos) * d));
                }
            }
            (Some(a), None) | (None, Some(a)) => moved.push(Pt::new(p.x + a.x * d, p.y + a.y * d)),
            (None, None) => moved.push(p),
        }
        if first > 0 && backwards(moved[first - 1], moved[first], i) {
            moved.remove(first);
        }
    }
    if ring {
        if moved.len() > 3 && backwards(moved[moved.len() - 1], moved[0], 0) {
            moved.remove(0);
        }
        moved.push(moved[0]);
    }
    moved
}

/// The stroked parts of `symbol`, repeated every `interval` from `start`
/// along `line` and bent to follow it: a symbol point (x, y) lies x along the
/// line and y to its right, so a stroke running along the line turns with it.
/// "Right" is square to the chord `smooth` either side of the point, which
/// rounds the line's corners; at 0 it is square to each segment, and to the
/// bisector at a corner. Line lengths are `unit` to a symbol unit. What
/// would pass the line's end is cut off there; curves are drawn as chords.
pub fn bend(symbol: &Symbol, line: &[Pt], interval: f64, start: f64, smooth: f64, unit: f64) -> Vec<(StrokeStyle, Vec<Vec<Pt>>)> {
    // Each segment's start, unit direction and distance along.
    let mut segs = Vec::new();
    let mut total = 0.0;
    for w in line.windows(2) {
        let len = w[0].dist(w[1]);
        if len > 1e-9 {
            segs.push((w[0], Pt::new((w[1].x - w[0].x) / len, (w[1].y - w[0].y) / len), total));
            total += len;
        }
    }
    if segs.is_empty() || interval <= 0.0 {
        return Vec::new();
    }
    let ring = line.len() > 3 && line[0].dist(line[line.len() - 1]) <= 1e-9;
    let point = |s: f64| {
        let s = if ring { s.rem_euclid(total) } else { s.clamp(0.0, total) };
        let (p, d, s0) = segs[segs.partition_point(|g| g.2 <= s).max(1) - 1];
        Pt::new(p.x + d.x * (s - s0), p.y + d.y * (s - s0))
    };
    // A sliver of chord even unsmoothed, so a corner gets its bisector.
    let half = smooth.max(1e-3 * unit);
    let at = |s: f64, y: f64| {
        let (a, b, p) = (point(s - half), point(s + half), point(s));
        let len = a.dist(b).max(1e-12);
        Pt::new(p.x + (b.y - a.y) / len * y, p.y - (b.x - a.x) / len * y)
    };
    let mut out = Vec::new();
    for part in &symbol.parts {
        let Some(stroke) = &part.stroke else { continue };
        let mut strokes: Vec<Vec<Pt>> = Vec::new();
        for seg in &part.path.0 {
            match *seg {
                Seg::Move(p) => strokes.push(vec![p]),
                Seg::Line(p) | Seg::Quad(_, p) | Seg::Cubic(_, _, p) => strokes.last_mut().into_iter().for_each(|s| s.push(p)),
                Seg::Close => strokes.last_mut().into_iter().for_each(|s| s.push(s[0])),
            }
        }
        // Round a ring the repeats start at its first point and stretch to a
        // whole number, so there is no seam.
        let (first, step) = if ring { (0.0, total / (total / interval).round().max(1.0)) } else { (start, interval) };
        let mut bent = Vec::new();
        for origin in (0..).map(|k| first + k as f64 * step).take_while(|s| *s < total - 1e-6) {
            for stroke in &strokes {
                let mut pts: Vec<Pt> = Vec::new();
                for w in stroke.windows(2) {
                    let along = |p: &Pt| (origin + p.x * unit * step / interval, p.y * unit);
                    let ((mut s0, mut y0), (mut s1, mut y1)) = (along(&w[0]), along(&w[1]));
                    // What passes the line's end is cut off there.
                    let (past0, past1) = (s0 > total + 1e-6, s1 > total + 1e-6);
                    if past0 && past1 {
                        continue;
                    } else if past1 {
                        (s1, y1) = (total, y0 + (y1 - y0) * (total - s0) / (s1 - s0));
                    } else if past0 {
                        (s0, y0) = (total, y1 + (y0 - y1) * (total - s1) / (s0 - s1));
                    }
                    if pts.is_empty() || past0 {
                        bent.extend((pts.len() > 1).then(|| std::mem::take(&mut pts)));
                        pts = vec![at(s0, y0)];
                    }
                    // On the way: the line's corners and, where the turn is
                    // smoothed, a point every `smooth`.
                    let (lo, hi) = (s0.min(s1), s0.max(s1));
                    let from = segs.partition_point(|g| g.2 <= lo);
                    let mut stops: Vec<f64> = segs[from..segs.partition_point(|g| g.2 < hi).max(from)].iter().map(|g| g.2).collect();
                    if smooth > 0.0 {
                        stops.extend((1..).map(|k| lo + k as f64 * smooth).take_while(|s| *s < hi));
                        stops.sort_by(f64::total_cmp);
                    }
                    if s1 < s0 {
                        stops.reverse();
                    }
                    pts.extend(stops.iter().map(|s| at(*s, y0 + (y1 - y0) * (s - s0) / (s1 - s0))));
                    pts.push(at(s1, y1));
                    if past1 {
                        bent.extend((pts.len() > 1).then(|| std::mem::take(&mut pts)));
                        pts.clear();
                    }
                }
                bent.extend((pts.len() > 1).then_some(pts));
            }
        }
        out.push((stroke.clone(), bent));
    }
    out
}

/// `bend` over several lines, gathered into one stroke list per symbol part.
pub fn bend_all(symbol: &Symbol, lines: &[Vec<Pt>], interval: f64, start: f64, smooth: f64, unit: f64) -> Vec<(StrokeStyle, Vec<Vec<Pt>>)> {
    let mut parts: Vec<(StrokeStyle, Vec<Vec<Pt>>)> = Vec::new();
    for line in lines {
        for (i, (stroke, bent)) in bend(symbol, line, interval, start, smooth, unit).into_iter().enumerate() {
            match parts.get_mut(i) {
                Some(part) => part.1.extend(bent),
                None => parts.push((stroke, bent)),
            }
        }
    }
    parts.retain(|p| !p.1.is_empty());
    parts
}

/// Gap kept between an inward marker and the far side of its polygon, mm.
pub const GAP: f64 = 0.05;

/// Rigid markers along `line`. With `grid` (the polygon's outline and the
/// marker's depth), each one shrinks to the room behind it.
pub fn place(m: &MarkersDraw, line: &[Pt], closed: bool, grid: Option<(&SegmentGrid, f64)>, mpm: f64) -> Vec<Instance> {
    let mut out = Vec::new();
    let line = if m.offset != 0.0 { offset_line(line, m.offset * mpm) } else { line.to_vec() };
    let total = line_length(&line);
    let ring = closed && line.len() > 3 && line[0].dist(line[line.len() - 1]) <= 1e-9;
    let dists: Vec<f64> = match m.placement {
        Placement::Interval if m.interval > 0.0 => {
            let step = m.interval * mpm;
            let first = m.start.map_or(step / 2.0, |s| s * mpm);
            (0..).map(|i| first + i as f64 * step).take_while(|x| *x <= total).collect()
        }
        Placement::Interval => Vec::new(),
        Placement::Fit if m.interval <= 0.0 => Vec::new(),
        Placement::Fit => {
            let gaps = (total / (m.interval * mpm)).ceil().max(1.0);
            (0..=gaps as usize).map(|i| total * i as f64 / gaps).collect()
        }
        Placement::First => vec![0.0],
        Placement::Last => vec![total],
        Placement::Ends => vec![0.0, total],
        Placement::Center => vec![total / 2.0],
        Placement::Vertex => std::iter::once(0.0)
            .chain(line.windows(2).scan(0.0, |acc, w| {
                Some({
                    *acc += w[0].dist(w[1]);
                    *acc
                })
            }))
            .collect(),
    };
    // Distance along the line, wrapped round a ring, clamped on a line.
    let along = |d: f64| if ring { d.rem_euclid(total) } else { d.clamp(0.0, total) };
    for dist in dists {
        let Some((p, mut t)) = point_at(&line, dist.min(total)) else { continue };
        if m.smooth > 0.0 {
            let s = m.smooth * mpm;
            if let (Some((a, _)), Some((b, _))) = (point_at(&line, along(dist - s)), point_at(&line, along(dist + s))) {
                let len = a.dist(b);
                if len > 1e-9 {
                    t = Pt::new((b.x - a.x) / len, (b.y - a.y) / len);
                }
            }
        }
        let mut scale = m.scale;
        if let Some((grid, reach)) = grid {
            // Right of travel, skipping the outline the marker hangs from
            // and stopping GAP short of the far side.
            let skip = (m.offset.max(0.0) + 0.05) * mpm;
            let room = grid.ray(p, Pt::new(t.y, -t.x), skip, reach + GAP * mpm) - GAP * mpm;
            // Never below half size: a narrow rock still prints as rock.
            scale *= (room / reach).clamp(0.5, 1.0);
        }
        // Ground y is north, paper y is down, so the paper tangent is (tx, -ty).
        let angle = if m.rotate { (-t.y).atan2(t.x) as f32 } else { 0.0 };
        out.push(Instance { at: p, angle, scale: scale as f32 });
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::path::Path;

    /// A clockwise box (its inside on the right), `w` by `h`, from the origin.
    fn boxed(w: f64, h: f64) -> Vec<Pt> {
        vec![Pt::new(0.0, 0.0), Pt::new(0.0, h), Pt::new(w, h), Pt::new(w, 0.0), Pt::new(0.0, 0.0)]
    }

    #[test]
    fn a_narrow_outline_moves_out_and_a_wide_one_stays() {
        let grid = |lines: &[&[Pt]]| SegmentGrid::new(lines.iter().copied(), 1.1);
        // 1.5 across with both long sides drawn: each has 0.75 to itself.
        let thin = boxed(20.0, 1.5);
        let all = grid(&[&thin]);
        let moved = make_room(&thin, &all, &all, 1.1, 0.4, 0.8);
        assert_eq!(moved.first(), moved.last());
        let (low, high) = moved.iter().fold((0.0_f64, 0.0_f64), |(lo, hi), p| (lo.min(p.y), hi.max(p.y)));
        assert!((low + 0.4).abs() < 1e-9 && (high - 1.9).abs() < 1e-9, "{low} {high}");
        // The far side cut away (a coast): the near side has all 1.5, enough.
        let near = &thin[..3];
        assert_eq!(make_room(near, &all, &grid(&[near]), 1.1, 0.4, 0.8), near);
        // 1.0 across is too little even so.
        let thinner = boxed(20.0, 1.0);
        let moved = make_room(&thinner[..3], &grid(&[&thinner]), &grid(&[&thinner[..3]]), 1.1, 0.4, 0.8);
        assert!(moved.iter().any(|p| (p.y - 1.4).abs() < 1e-9), "{moved:?}");
        // Wide, and its corners do not count as narrow.
        let wide = boxed(20.0, 10.0);
        let all = grid(&[&wide]);
        assert_eq!(make_room(&wide, &all, &all, 1.1, 0.4, 0.8), wide);
    }

    #[test]
    fn a_bent_symbol_turns_the_corner_with_its_line() {
        // East, then south: the right of travel is south, then west.
        let line = [Pt::new(0.0, 0.0), Pt::new(10.0, 0.0), Pt::new(10.0, -10.0)];
        let stroke = StrokeStyle {
            color: crate::style::Rgba([0, 0, 0, 255]),
            width: 0.1,
            cap: Default::default(),
            join: Default::default(),
            dash: Vec::new(),
            dash_offset: 0.0,
        };
        let path = Path::parse_svg("M 0 0 L 0 1 M 0 0.5 L 2 0.5").unwrap();
        let symbol = Symbol { parts: vec![crate::scene::SymbolPart { path, fill: None, even_odd: false, stroke: Some(stroke) }] };
        let bent = bend(&symbol, &line, 100.0, 9.0, 0.0, 1.0);
        let close = |a: &[Pt], b: &[(f64, f64)]| a.len() == b.len() && a.iter().zip(b).all(|(p, q)| p.dist(Pt::new(q.0, q.1)) < 1e-9);
        // The tooth hangs square to its segment; the bar turns the corner on its bisector.
        let c = 10.0 - 0.5 * 0.5_f64.sqrt();
        assert!(close(&bent[0].1[0], &[(9.0, 0.0), (9.0, -1.0)]), "{:?}", bent[0].1[0]);
        assert!(close(&bent[0].1[1], &[(9.0, -0.5), (c, c - 10.0), (9.5, -1.0)]), "{:?}", bent[0].1[1]);
        // Smoothed, the bar is carried round in steps and still ends square to the line.
        let round = &bend(&symbol, &line, 100.0, 9.0, 0.25, 1.0)[0].1[1];
        assert!(round.len() > 5 && round[round.len() - 1].dist(Pt::new(9.5, -1.0)) < 1e-9, "{round:?}");
        // A tooth on a corner stands on the bisector.
        assert!(close(&bend(&symbol, &line, 100.0, 10.0, 0.0, 1.0)[0].1[0], &[(10.0, 0.0), (c - 0.5 * 0.5_f64.sqrt(), 2.0 * (c - 10.0))]));
        // What would pass the end is cut off there.
        let cut = &bend(&symbol, &line, 100.0, 19.0, 0.0, 1.0)[0].1;
        assert!(cut.len() == 2 && close(&cut[1], &[(9.5, -9.0), (9.5, -10.0)]), "{cut:?}");
        // Round a ring the repeats stretch to fit: 3 of 12 round a square of 10, not 4 of 9.
        let ring = [Pt::new(0.0, 0.0), Pt::new(0.0, 10.0), Pt::new(10.0, 10.0), Pt::new(10.0, 0.0), Pt::new(0.0, 0.0)];
        let round = &bend(&symbol, &ring, 12.0, 5.0, 0.0, 1.0)[0].1;
        assert!(round.len() == 6 && close(&round[2], &[(40.0 / 3.0 - 10.0, 10.0), (40.0 / 3.0 - 10.0, 9.0)]), "{round:?}");
    }
}
