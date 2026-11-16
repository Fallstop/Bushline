//! Text layout: characters to positioned glyphs. No shaping beyond the cmap and
//! advance widths, which is all the printed map's Latin labels need.

use crate::geom::{Pt, line_length};
use crate::path::{Path, Seg};
use crate::scene::Glyph;
use ttf_parser::Face;

/// How a line of text sits on its baseline.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Fit {
    /// At natural width from the start of the baseline, overhanging its end if longer.
    Start,
    /// At natural width, centred on the baseline.
    Centre,
    /// At natural width, ending at the end of the baseline.
    End,
    /// Fitted to the baseline: spread the gaps between words.
    Word,
    /// Fitted to the baseline: spread every gap.
    Character,
}

/// Baselines within this factor of the natural width differ only because the
/// original typeface had other metrics; the glyphs are scaled sideways to fit.
const CONDENSE: std::ops::Range<f64> = 0.55..1.12;

struct Shaped {
    id: u16,
    /// Advance in mm.
    advance: f64,
    space: bool,
}

fn shape(face: &Face, text: &str, em: f64, tracking: f64) -> Vec<Shaped> {
    let upm = face.units_per_em() as f64;
    text.chars()
        .filter_map(|c| {
            let id = face.glyph_index(c)?;
            let adv = face.glyph_hor_advance(id).unwrap_or(0) as f64 / upm * em;
            Some(Shaped { id: id.0, advance: adv + tracking, space: c == ' ' })
        })
        .collect()
}

/// Point and unit tangent at distance `d` (metres) along `path`, extrapolating
/// the end segments so text may overhang a short baseline.
fn along(path: &[Pt], d: f64) -> (Pt, Pt) {
    let mut acc = 0.0;
    // The last segment with any length carries text that overhangs the end.
    let Some(last) = path.windows(2).rposition(|w| w[0].dist(w[1]) > 0.0) else { return (path[0], Pt::new(1.0, 0.0)) };
    for (i, w) in path.windows(2).enumerate() {
        let len = w[0].dist(w[1]);
        if len <= 0.0 {
            continue;
        }
        if d <= acc + len || i == last {
            let t = Pt::new((w[1].x - w[0].x) / len, (w[1].y - w[0].y) / len);
            return (Pt::new(w[0].x + t.x * (d - acc), w[0].y + t.y * (d - acc)), t);
        }
        acc += len;
    }
    (path[0], Pt::new(1.0, 0.0))
}

/// Lay one line of text along a baseline (ground metres), from its start to its end.
#[allow(clippy::too_many_arguments)]
pub fn on_baseline(face: &Face, text: &str, em: f64, path: &[Pt], mpm: f64, fit: Fit, tracking: f64, rise: f64, out: &mut Vec<Glyph>) {
    let glyphs = shape(face, text, em, tracking);
    if glyphs.is_empty() || path.len() < 2 {
        return;
    }
    let width: f64 = glyphs.iter().map(|g| g.advance).sum::<f64>() - tracking;
    let length = line_length(path) / mpm;
    let ratio = length / width;
    let spaces = glyphs.iter().filter(|g| g.space).count();
    let (stretch, start, per_space, per_gap) = match fit {
        // Unfitted text keeps its natural width and may overhang the baseline.
        Fit::Start => (1.0, 0.0, 0.0, 0.0),
        Fit::Centre => (1.0, (length - width) / 2.0, 0.0, 0.0),
        Fit::End => (1.0, length - width, 0.0, 0.0),
        _ if CONDENSE.contains(&ratio) => (ratio, 0.0, 0.0, 0.0),
        Fit::Word if spaces > 0 => (1.0, 0.0, (length - width) / spaces as f64, 0.0),
        _ if glyphs.len() > 1 => (1.0, 0.0, 0.0, (length - width) / (glyphs.len() - 1) as f64),
        _ => (1.0, 0.0, 0.0, 0.0),
    };
    let mut d = start;
    for g in &glyphs {
        let adv = g.advance * stretch;
        let (centre, t) = along(path, (d + adv / 2.0) * mpm);
        // Ground y is north; "up" from the baseline is to the left of travel.
        let (nx, ny) = (-t.y, t.x);
        let back = adv / 2.0 * mpm;
        let at = Pt::new(centre.x - t.x * back + nx * rise * mpm, centre.y - t.y * back + ny * rise * mpm);
        out.push(Glyph { id: g.id, at, angle: (-t.y).atan2(t.x) as f32, size: em as f32, stretch: stretch as f32 });
        d += adv + per_gap + if g.space { per_space } else { 0.0 };
    }
}

/// Lay text on a baseline that has one segment (two points) per character,
/// which is how the original stored letter-spaced and curved names: character
/// `i` starts at point `2i` and runs towards point `2i + 1`. Returns false,
/// placing nothing, when the baseline does not have that shape.
#[allow(clippy::too_many_arguments)]
pub fn on_segments(face: &Face, text: &str, em: f64, path: &[Pt], mpm: f64, rise: f64, out: &mut Vec<Glyph>) -> bool {
    let chars: Vec<char> = text.chars().collect();
    if chars.is_empty() || path.len() != chars.len() * 2 {
        return false;
    }
    let upm = face.units_per_em() as f64;
    for (c, seg) in chars.iter().zip(path.chunks(2)) {
        let len = seg[0].dist(seg[1]);
        let Some(id) = face.glyph_index(*c).filter(|_| *c != ' ' && len > 0.0) else { continue };
        let advance = face.glyph_hor_advance(id).unwrap_or(0) as f64 / upm * em;
        let t = Pt::new((seg[1].x - seg[0].x) / len, (seg[1].y - seg[0].y) / len);
        // The segment is the character's width in the original face; ours is
        // within a few per cent, so squeeze or widen the glyph to match.
        let ratio = len / mpm / advance.max(1e-9);
        let stretch = if (0.8..1.25).contains(&ratio) { ratio } else { 1.0 };
        let at = Pt::new(seg[0].x - t.y * rise * mpm, seg[0].y + t.x * rise * mpm);
        out.push(Glyph { id: id.0, at, angle: (-t.y).atan2(t.x) as f32, size: em as f32, stretch: stretch as f32 });
    }
    true
}

/// Lay text on `at`, rotated `degrees` clockwise and centred vertically on the
/// capital height. `anchor` is the fraction of the text's width before `at`
/// (0 starts there, 0.5 centres), after shifting by `offset` paper mm (x
/// right, y down) turned with the text.
#[allow(clippy::too_many_arguments)]
pub fn on_point(
    face: &Face,
    text: &str,
    em: f64,
    at: Pt,
    degrees: f64,
    anchor: f64,
    offset: [f64; 2],
    mpm: f64,
    tracking: f64,
    rise: f64,
    out: &mut Vec<Glyph>,
) {
    let width: f64 = shape(face, text, em, tracking).iter().map(|g| g.advance).sum::<f64>() - tracking;
    let cap = face.capital_height().unwrap_or((face.units_per_em() as f64 * 0.7) as i16) as f64 / face.units_per_em() as f64 * em;
    let (s, c) = degrees.to_radians().sin_cos();
    // Paper direction (c, s) with y down is ground direction (c, -s); paper
    // down, turned, is (-s, -c) on the ground.
    let t = Pt::new(c, -s);
    let at = Pt::new(at.x + (t.x * offset[0] - s * offset[1]) * mpm, at.y + (t.y * offset[0] - c * offset[1]) * mpm);
    let (before, after) = (width * anchor * mpm, width * (1.0 - anchor) * mpm);
    let path = [Pt::new(at.x - t.x * before, at.y - t.y * before), Pt::new(at.x + t.x * after, at.y + t.y * after)];
    on_baseline(face, text, em, &path, mpm, Fit::Centre, tracking, rise - cap / 2.0, out);
}

/// The outline of a glyph in font units, y up; `None` for glyphs with no
/// outline (a space). Only call this on fonts you trust: outlining walks the
/// font's own composite and subroutine structure without limit.
pub fn outline(face: &Face, id: u16) -> Option<Path> {
    struct Collect(Vec<Seg>);
    impl ttf_parser::OutlineBuilder for Collect {
        fn move_to(&mut self, x: f32, y: f32) {
            self.0.push(Seg::Move(Pt::new(x as f64, y as f64)));
        }
        fn line_to(&mut self, x: f32, y: f32) {
            self.0.push(Seg::Line(Pt::new(x as f64, y as f64)));
        }
        fn quad_to(&mut self, x1: f32, y1: f32, x: f32, y: f32) {
            self.0.push(Seg::Quad(Pt::new(x1 as f64, y1 as f64), Pt::new(x as f64, y as f64)));
        }
        fn curve_to(&mut self, x1: f32, y1: f32, x2: f32, y2: f32, x: f32, y: f32) {
            self.0.push(Seg::Cubic(Pt::new(x1 as f64, y1 as f64), Pt::new(x2 as f64, y2 as f64), Pt::new(x as f64, y as f64)));
        }
        fn close(&mut self) {
            self.0.push(Seg::Close);
        }
    }
    let mut c = Collect(Vec::new());
    face.outline_glyph(ttf_parser::GlyphId(id), &mut c)?;
    Some(Path(c.0))
}
