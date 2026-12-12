//! What a host gives the layer and gets back.

use crate::affine::Affine;
use std::sync::Arc;
use topo_pack::Header;
use topo_view::TileSource;

/// A pack to draw and where its tiles come from.
pub struct Pack {
    pub header: Arc<Header>,
    pub source: Box<dyn TileSource>,
    /// The widest view it is drawn at, ground metres per pixel.
    pub max_upp: f64,
}

#[derive(Clone, Copy, Debug)]
pub struct Options {
    /// GPU memory each pack's tiles may hold.
    pub tile_bytes: usize,
    /// GPU memory drawn cells may hold.
    pub cell_bytes: usize,
    /// Views at or closer than this many ground metres per pixel draw
    /// without multisampling (0: never). See `MapView::set_samples`.
    pub single_sample_upp: f64,
    /// Leave drawn cells ready for a sampler outside wgpu (see `Sealer`).
    pub seal: bool,
    /// Redraw the whole view whenever the camera changes, as a renderer
    /// without the cache would: a baseline to measure the cache against.
    pub direct: bool,
    /// How much of a cell is drawn in one frame, in `topo_gpu::Slices` cost
    /// (0: the default). A cell costing more is spread over several frames.
    pub slice: u64,
    /// While the map moves, draw the cells it is heading for before they show.
    pub ahead: bool,
    /// How many times a frame's usual share a cell gets while it is blank on screen (0: the default).
    pub urgent: u64,
}

/// One frame's camera.
#[derive(Clone, Copy, Debug)]
pub struct Camera {
    /// Web Mercator world units (0..1, y down) to output pixels.
    pub mercator: Affine,
    pub size: [u32; 2],
    /// MapLibre's zoom, which picks the pack.
    pub zoom: f64,
    /// Whether the host knows the camera is still changing.
    pub moving: bool,
}

/// A cell to draw: `affine` maps its pixels (0..size) to output pixels.
#[derive(Clone, Copy, Debug)]
pub struct Quad {
    pub texture: u64,
    pub size: [u32; 2],
    pub affine: [f32; 6],
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum State {
    #[default]
    Drawing,
    /// Zoomed out past what the packs draw.
    TooWide,
}

#[derive(Debug, Default)]
pub struct Frame {
    /// Bottom first.
    pub quads: Vec<Quad>,
    /// The layer has more to do without the camera changing: draw another frame.
    pub more: bool,
    pub state: State,
    /// Cells finished this frame, and whether the overview pack is on show.
    pub rendered: u32,
    pub overview: bool,
    /// Missing or less detailed map data on screen, excluding the prefetch ring.
    pub detail: topo_view::Detail,
    /// Tiles the view still lacks.
    pub missing: u32,
    /// Drawing done this frame, in `topo_gpu::Slices` cost.
    pub work: u64,
    /// Cells on screen with nothing to show yet: the backdrop shows through there.
    pub blank: u32,
    /// Whether a cell on screen is waiting for tiles rather than for its turn to be drawn.
    pub waiting: bool,
    /// Of the cells finished, those that replaced one already drawn; and how many generations there have been.
    pub redrawn: u32,
    pub generations: u64,
}
