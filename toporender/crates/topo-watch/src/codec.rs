//! Packs a square tile of classes for the watch, lossless, at about a third of
//! a PNG. `pebble/common/c/tile.c` is the decoder that ships; the one here is
//! its twin, for tests.
//!
//! A pixel is guessed from the six drawn before it. Each distinct guess, in a
//! fixed order, costs one binary decision; a pixel none of them match is spelt
//! out in four. Every decision has a context, whose probability starts from a
//! trained prior and adapts within the tile, and feeds a range coder.

/// Pixels along a side.
pub const TILE: usize = 128;
const GUESSES: usize = 384 * 4;
/// One probability per context: guesses, then spelling by the pixel to the left.
pub const CONTEXTS: usize = GUESSES + 256;
pub type Priors = [u8; CONTEXTS];

/// Trained by `topo-watch train` on map from every level.
pub static PRIORS: &Priors = include_bytes!("priors.bin");

const RATE: u32 = 5;

/// The pixels around the next one: left, up, up-left, up-right, two left, two up.
#[derive(Clone, Copy)]
struct Near {
    w: u8,
    n: u8,
    nw: u8,
    ne: u8,
    ww: u8,
    nn: u8,
}

impl Near {
    /// Rows above the tile are paper. Off either side, the row above's end pixel.
    fn at(px: &[u8], x: usize, y: usize) -> Near {
        let up = |x: usize, k: usize| if y < k { 0 } else { px[(y - k) * TILE + x] };
        let row = &px[y * TILE..];
        Near {
            w: if x > 0 { row[x - 1] } else { up(0, 1) },
            n: up(x, 1),
            nw: up(x.saturating_sub(1), 1),
            ne: up((x + 1).min(TILE - 1), 1),
            ww: if x > 1 { row[x - 2] } else { up(0, 1) },
            nn: up(x, 2),
        }
    }

    /// Which of the six are alike, as a number under 384.
    fn shape(&self) -> usize {
        let like = |v: u8, a: &[u8]| a.iter().position(|x| *x == v).unwrap_or(a.len());
        let Near { w, n, nw, ne, ww, nn } = *self;
        like(n, &[w]) + 2 * like(nw, &[w, n]) + 6 * like(ne, &[w, n, nw]) + 24 * like(ww, &[w, n, nw]) + 96 * like(nn, &[w, n, ne])
    }

    /// The distinct guesses, best first.
    fn guesses(&self) -> ([u8; 6], usize) {
        let (mut out, mut len) = ([0; 6], 0);
        for v in [self.w, self.n, self.ne, self.nw, self.ww, self.nn] {
            if !out[..len].contains(&v) {
                out[len] = v;
                len += 1;
            }
        }
        (out, len)
    }
}

/// Something that takes or gives binary decisions by context.
pub trait Bits {
    /// Codes `bit`, or ignores it and returns the one read.
    fn bit(&mut self, context: usize, bit: bool) -> bool;
}

/// Walks every decision of a tile. Encoding, `px` is the tile; decoding, it is filled in.
pub fn walk(px: &mut [u8], bits: &mut impl Bits) {
    for y in 0..TILE {
        for x in 0..TILE {
            let near = Near::at(px, x, y);
            let at = y * TILE + x;
            let want = px[at];
            let shape = near.shape() * 4;
            let (guesses, len) = near.guesses();
            let hit = guesses[..len].iter().enumerate().find(|(i, g)| bits.bit(shape + (*i).min(3), **g == want));
            px[at] = match hit {
                Some((_, g)) => *g,
                None => {
                    let mut node = 1;
                    for k in (0..4).rev() {
                        node = node * 2 + bits.bit(GUESSES + near.w as usize * 16 + node, want >> k & 1 == 1) as usize;
                    }
                    (node & 15) as u8
                }
            };
        }
    }
}

struct Model([u16; CONTEXTS]);

impl Model {
    fn new(priors: &Priors) -> Model {
        Model(priors.map(|p| (p as u16) << 8 | 128))
    }
    /// The chance of a 1, of 4096, never certain.
    fn chance(&self, c: usize) -> u32 {
        (self.0[c] as u32 >> 4).clamp(1, 4095)
    }
    fn learn(&mut self, c: usize, bit: bool) {
        let p = self.0[c] as u32;
        self.0[c] = if bit { p + ((65535 - p) >> RATE) } else { p - (p >> RATE) } as u16;
    }
}

/// Encodes one tile.
pub fn encode(px: &[u8]) -> Vec<u8> {
    encode_with(px, PRIORS)
}

pub fn encode_with(px: &[u8], priors: &Priors) -> Vec<u8> {
    assert_eq!(px.len(), TILE * TILE);
    let mut e = Encoder { model: Model::new(priors), low: 0, range: u32::MAX, held: 0, pending: 0, first: true, out: Vec::new() };
    walk(&mut px.to_vec(), &mut e);
    for _ in 0..5 {
        e.shift();
    }
    // The decoder reads zeros past the end.
    while e.out.last() == Some(&0) {
        e.out.pop();
    }
    e.out
}

pub fn decode(data: &[u8]) -> Vec<u8> {
    let mut d = Decoder { model: Model::new(PRIORS), code: 0, range: u32::MAX, data, at: 0 };
    for _ in 0..4 {
        d.code = d.code << 8 | d.next();
    }
    let mut px = vec![0; TILE * TILE];
    walk(&mut px, &mut d);
    px
}

/// The range coder of LZMA, less its leading zero byte.
struct Encoder {
    model: Model,
    low: u64,
    range: u32,
    held: u8,
    pending: usize,
    first: bool,
    out: Vec<u8>,
}

impl Encoder {
    fn shift(&mut self) {
        if self.low < 0xff00_0000 || self.low > u32::MAX as u64 {
            let carry = (self.low >> 32) as u8;
            if !self.first {
                self.out.push(self.held.wrapping_add(carry));
            }
            self.first = false;
            self.out.extend(std::iter::repeat_n(0xffu8.wrapping_add(carry), self.pending));
            self.pending = 0;
            self.held = (self.low >> 24) as u8;
        } else {
            self.pending += 1;
        }
        self.low = (self.low & 0x00ff_ffff) << 8;
    }
}

impl Bits for Encoder {
    fn bit(&mut self, c: usize, bit: bool) -> bool {
        let split = (self.range >> 12) * self.model.chance(c);
        if bit {
            self.range = split;
        } else {
            self.low += split as u64;
            self.range -= split;
        }
        self.model.learn(c, bit);
        while self.range < 1 << 24 {
            self.range <<= 8;
            self.shift();
        }
        bit
    }
}

struct Decoder<'a> {
    model: Model,
    code: u32,
    range: u32,
    data: &'a [u8],
    at: usize,
}

impl Decoder<'_> {
    fn next(&mut self) -> u32 {
        self.at += 1;
        self.data.get(self.at - 1).copied().unwrap_or(0) as u32
    }
}

impl Bits for Decoder<'_> {
    fn bit(&mut self, c: usize, _: bool) -> bool {
        let split = (self.range >> 12) * self.model.chance(c);
        let bit = self.code < split;
        if bit {
            self.range = split;
        } else {
            self.code -= split;
            self.range -= split;
        }
        self.model.learn(c, bit);
        while self.range < 1 << 24 {
            self.range <<= 8;
            self.code = self.code << 8 | self.next();
        }
        bit
    }
}

/// Learns priors from tiles: a fast pass to find each context's level, then a slow one to settle it.
pub fn train(tiles: &[Vec<u8>]) -> Priors {
    struct Learner {
        p: Vec<f32>,
        rate: f32,
    }
    impl Bits for Learner {
        fn bit(&mut self, c: usize, bit: bool) -> bool {
            self.p[c] += (bit as u8 as f32 - self.p[c]) * self.rate;
            bit
        }
    }
    let mut l = Learner { p: vec![0.5; CONTEXTS], rate: 0.0 };
    for rate in [1.0 / 60.0, 1.0 / 400.0] {
        l.rate = rate;
        for t in tiles {
            walk(&mut t.clone(), &mut l);
        }
    }
    let mut out = [0; CONTEXTS];
    for (o, p) in out.iter_mut().zip(&l.p) {
        *o = (p * 256.0) as u8;
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tiles_come_back_exactly() {
        let mut seed = 1u32;
        let mut random = move || {
            seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            seed >> 16
        };
        let noise: Vec<u8> = (0..TILE * TILE).map(|_| (random() & 15) as u8).collect();
        let mut lines = vec![2u8; TILE * TILE];
        for (i, px) in lines.iter_mut().enumerate() {
            if (i / TILE + i % TILE / 3).is_multiple_of(11) {
                *px = 8;
            }
        }
        for t in [vec![0; TILE * TILE], vec![6; TILE * TILE], lines, noise] {
            assert!(decode(&encode(&t)) == t);
        }
    }

    #[test]
    fn an_empty_tile_costs_next_to_nothing() {
        assert!(encode(&vec![0; TILE * TILE]).len() <= 8);
    }

    /// `coder_tests.blood` in ../../../blood/watch has the same picture and the same numbers. Where the priors have
    /// changed, `embed.py` there takes them over.
    #[test]
    fn codes_as_the_blood_renderer_does() {
        let px: Vec<u8> = (0..TILE * TILE).map(|i| (i % TILE, i / TILE)).map(|(x, y)| ((x * x + 3 * y * y) / 700 + x * y / 90) as u8 % 16).collect();
        let code = encode(&px);
        let digest = code.iter().fold(0xcbf2_9ce4_8422_2325u64, |h, b| (h ^ *b as u64).wrapping_mul(0x100_0000_01b3));
        assert_eq!((code.len(), digest), (3022, 0xe4bf_104d_14e3_c642));
    }
}
