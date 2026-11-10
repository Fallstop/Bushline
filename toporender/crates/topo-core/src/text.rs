//! Text layout: characters to positioned glyphs. No shaping beyond the cmap and
//! advance widths, which is all the printed map's Latin labels need.

use crate::geom::{Pt, line_length};
use crate::scene::Glyph;
use ttf_parser::Face;

/// How text fills a baseline longer than itself.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Fit {
    /// Sit centred at natural width (rows of a multi-line label).
    Centre,
    /// Spread the gaps between words.
    Word,
    /// Spread every gap.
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
        Fit::Centre => {
            let s = ratio.min(1.0);
            (s, (length - width * s) / 2.0, 0.0, 0.0)
        }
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

/// Lay text centred on `at`, rotated `degrees` clockwise, centred vertically on
/// the capital height.
#[allow(clippy::too_many_arguments)]
pub fn on_point(face: &Face, text: &str, em: f64, at: Pt, degrees: f64, mpm: f64, tracking: f64, rise: f64, out: &mut Vec<Glyph>) {
    let width: f64 = shape(face, text, em, tracking).iter().map(|g| g.advance).sum::<f64>() - tracking;
    let cap = face.capital_height().unwrap_or((face.units_per_em() as f64 * 0.7) as i16) as f64 / face.units_per_em() as f64 * em;
    let (s, c) = degrees.to_radians().sin_cos();
    // Paper direction (c, s) with y down is ground direction (c, -s).
    let t = Pt::new(c, -s);
    let half = width / 2.0 * mpm;
    let path = [Pt::new(at.x - t.x * half, at.y - t.y * half), Pt::new(at.x + t.x * half, at.y + t.y * half)];
    on_baseline(face, text, em, &path, mpm, Fit::Centre, tracking, rise - cap / 2.0, out);
}
