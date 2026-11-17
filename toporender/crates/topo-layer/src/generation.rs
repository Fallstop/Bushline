//! A generation: cells on a grid fixed in the ground, drawn for one scale
//! and bearing, and the pack they are drawn from.

use crate::affine::{self, Affine};
use crate::cells::Tex;
use crate::types::{Options, Pack};
use std::cell::RefCell;
use std::collections::HashMap;
use std::sync::Arc;
use topo_pack::Header;
use topo_view::mercator::Fit;
use topo_view::{CellJob, Key, MapView};
use web_time::Instant;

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
