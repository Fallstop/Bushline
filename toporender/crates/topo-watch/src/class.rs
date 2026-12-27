//! What a watch pixel can be. A tile stores these four-bit classes, not
//! colours, so the watch chooses the colours: day, night or dimmed under the time.

use topo_core::style::Rgba;

pub const PAPER: u8 = 0;
pub const PAPER_SHADE: u8 = 1;
pub const FOREST: u8 = 2;
pub const FOREST_SHADE: u8 = 3;
pub const SCRUB: u8 = 4;
pub const SCRUB_SHADE: u8 = 5;
pub const WATER: u8 = 6;
pub const STREAM: u8 = 7;
pub const CONTOUR: u8 = 8;
pub const INDEX: u8 = 9;
pub const ROAD: u8 = 10;
pub const TRACK: u8 = 11;
pub const INK: u8 = 12;
pub const ROCK: u8 = 13;
pub const ICE: u8 = 14;
pub const URBAN: u8 = 15;

/// How a styled colour lands on the canvas. The style writes `#PPSSCC`:
/// pattern, size (markers only) and class.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Ink {
    pub pattern: u8,
    pub class: u8,
}

impl From<Rgba> for Ink {
    fn from(c: Rgba) -> Ink {
        Ink { pattern: c.0[0], class: c.0[2] & 15 }
    }
}

/// Whether a pattern marks the pixel at `x`, `y` of the level's national grid.
/// Anchored to the ground, so tiles meet without a seam.
pub fn marks(pattern: u8, x: i64, y: i64) -> bool {
    let (mx, my) = (|m: i64| x.rem_euclid(m), |m: i64| y.rem_euclid(m));
    match pattern {
        0 => true,
        // Loose dots for shingle, sand and scree.
        1 => (mx(6) == 0 && my(6) == 0) || (mx(6) == 3 && my(6) == 3),
        2 => (mx(4) == 0 && my(4) == 0) || (mx(4) == 2 && my(4) == 2),
        // Swamp: short blue dashes in staggered rows.
        3 => (my(8) == 0 && mx(10) < 4) || (my(8) == 4 && (5..9).contains(&mx(10))),
        _ => false,
    }
}

/// The land tint under relief shade.
pub fn shaded(class: u8) -> u8 {
    match class {
        PAPER => PAPER_SHADE,
        FOREST => FOREST_SHADE,
        SCRUB => SCRUB_SHADE,
        c => c,
    }
}
