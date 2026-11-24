//! A generation: cells on a grid fixed in the ground, drawn for one scale
//! and bearing, and the pack they are drawn from.

use crate::affine::{self, Affine};
use crate::cells::{Tex, Textures};
use crate::types::{Options, Pack, Quad};
use std::cell::RefCell;
use std::collections::HashMap;
use std::sync::Arc;
use topo_core::geom::BBox;
use topo_pack::Header;
use topo_view::mercator::Fit;
use topo_view::{CellJob, Key, MapView};
use web_time::Instant;

/// Scale and turn within this of none count as none: cells then land on whole pixels.
pub(crate) const ALIGNED: f64 = 1e-4;

// A few dozen exist at once; boxing the drawn ones would only add an allocation each.
#[allow(clippy::large_enum_variant)]
pub(crate) enum Slot {
    /// Nothing of the pack is there.
    Empty,
    Drawn {
        tex: Tex,
        sig: u64,
        complete: bool,
    },
}

/// A cell being drawn, a part per frame.
pub(crate) struct Active {
    pub(crate) generation: u64,
    pub(crate) key: (i32, i32),
    pub(crate) tex: Tex,
    pub(crate) sig: u64,
    pub(crate) complete: bool,
    pub(crate) job: CellJob,
    /// Only the composition is left.
    pub(crate) printed: bool,
}

pub(crate) struct Generation {
    pub(crate) id: u64,
    /// Mercator to this generation's pixel grid.
    pub(crate) g: Affine,
    pub(crate) overview: bool,
    pub(crate) cell: [u32; 2],
    pub(crate) cells: HashMap<(i32, i32), Slot>,
    pub(crate) born: Instant,
    /// The pack level its cells are drawn from, chosen with its first frame.
    pub(crate) level: Option<u8>,
    /// The ground under each cell, which never changes while the generation lives, and under the
    /// cells last wanted, kept for that range of cells only. Projecting them afresh in every frame
    /// was over half of a moving frame's time in the layer.
    pub(crate) ground: HashMap<(i32, i32), BBox>,
    pub(crate) wanted: Option<([i64; 4], BBox)>,
}

pub(crate) struct Side {
    pub(crate) map: MapView,
    pub(crate) header: Arc<Header>,
    pub(crate) max_upp: f64,
    /// Each drawn tile's projection fit, by its centre.
    pub(crate) fits: RefCell<HashMap<[u64; 2], Fit>>,
}

impl Side {
    pub(crate) fn new(format: wgpu::TextureFormat, pack: Pack, opts: &Options) -> Side {
        let mut map = MapView::with_source(format, pack.header.clone(), pack.source);
        map.set_transparent(true);
        map.cache_bytes = opts.tile_bytes;
        Side { map, header: pack.header, max_upp: pack.max_upp, fits: RefCell::default() }
    }
}

/// The cells of a `cell`-sized grid that the pixel box `b` touches: first and last column and row.
pub(crate) fn cell_range(b: [f64; 4], cell: [u32; 2]) -> [i64; 4] {
    let (cw, ch) = (cell[0] as f64, cell[1] as f64);
    [(b[0] / cw).floor() as i64, (b[1] / ch).floor() as i64, (b[2] / cw).ceil() as i64 - 1, (b[3] / ch).ceil() as i64 - 1]
}

/// The box of a `w` x `h` output in a generation's pixels, through `inv` (output to generation).
pub(crate) fn view_box(inv: &Affine, w: f64, h: f64) -> [f64; 4] {
    let p = [[0.0, 0.0], [w, 0.0], [0.0, h], [w, h]].map(|p| affine::apply(inv, p));
    let f = |i: usize, pick: fn(f64, f64) -> f64| p.iter().map(|q| q[i]).fold(p[0][i], pick);
    [f(0, f64::min), f(1, f64::min), f(0, f64::max), f(1, f64::max)]
}

pub(crate) fn signature(keys: &[Key]) -> u64 {
    // FNV-1a over the keys in order; `region` returns them in a stable order.
    let mut h = 0xcbf2_9ce4_8422_2325u64;
    for k in keys {
        for v in [k.0 as u64, k.1 as u64, k.2 as u64] {
            h = (h ^ v).wrapping_mul(0x0000_0100_0000_01b3);
        }
    }
    h
}

/// Where the view is travelling over a generation, in cells per frame:
/// `heading` as it was, unless the centre has moved from `was` to `now`
/// (generation pixels); nowhere at rest.
pub(crate) fn travel(heading: [f64; 2], still: bool, was: Option<[f64; 2]>, now: [f64; 2], cell: [f64; 2]) -> [f64; 2] {
    if still {
        return [0.0; 2];
    }
    let Some(was) = was else { return heading };
    let moved = [(now[0] - was[0]) / cell[0], (now[1] - was[1]) / cell[1]];
    if moved[0].hypot(moved[1]) > 1e-4 { moved } else { heading }
}

/// Whether cell `k`, outside the cells on screen (`range`: first and last
/// column and row), lies the way the view is `heading`.
pub(crate) fn heads_for(k: &(i32, i32), range: [i64; 4], heading: [f64; 2]) -> bool {
    let off = |v: i64, lo: i64, hi: i64| (v > hi) as i64 as f64 - (v < lo) as i64 as f64;
    let (ox, oy) = (off(k.0 as i64, range[0], range[2]), off(k.1 as i64, range[1], range[3]));
    let (len, to) = (heading[0].hypot(heading[1]), ox.hypot(oy));
    len > 0.0 && to > 0.0 && (ox * heading[0] + oy * heading[1]) / (len * to) > 0.3
}

impl Generation {
    pub(crate) fn new(id: u64, g: Affine, overview: bool, cell: [u32; 2]) -> Generation {
        Generation { id, g, overview, cell, cells: HashMap::new(), born: Instant::now(), level: None, ground: HashMap::new(), wanted: None }
    }

    /// Put a drawn cell on show; true if it replaced one already drawn, which is retired.
    pub(crate) fn put(&mut self, textures: &mut Textures, frame: u64, key: (i32, i32), tex: Tex, sig: u64, complete: bool) -> bool {
        match self.cells.insert(key, Slot::Drawn { tex, sig, complete }) {
            Some(Slot::Drawn { tex, .. }) => {
                textures.retire(frame, tex);
                true
            }
            _ => false,
        }
    }

    /// The quads that put this generation's drawn cells on a `size` output seen through `camera`.
    pub(crate) fn quads(&self, camera: &Affine, size: [f64; 2], out: &mut Vec<Quad>) {
        let Some(back) = affine::invert(&self.g) else { return };
        let t = affine::compose(camera, &back);
        let Some(inv) = affine::invert(&t) else { return };
        let aligned = (affine::scale(&t) - 1.0).abs() <= ALIGNED && affine::rotation(&t).abs() <= ALIGNED;
        let [x0, y0, x1, y1] = cell_range(view_box(&inv, size[0], size[1]), self.cell);
        for (key, slot) in &self.cells {
            let Slot::Drawn { tex, .. } = slot else { continue };
            if !((x0..=x1).contains(&(key.0 as i64)) && (y0..=y1).contains(&(key.1 as i64))) {
                continue;
            }
            let mut q = affine::compose(&t, &affine::translate(key.0 as f64 * self.cell[0] as f64, key.1 as f64 * self.cell[1] as f64));
            if aligned {
                // Texel for pixel: exactly as drawn.
                q = [1.0, 0.0, q[2].round(), 0.0, 1.0, q[5].round()];
            }
            out.push(Quad { texture: tex.id, size: self.cell, affine: q.map(|v| v as f32) });
        }
    }
}
