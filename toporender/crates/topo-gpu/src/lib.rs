//! GPU renderer for Topo50 scenes (wgpu: Vulkan, Metal, GLES, WebGPU, WebGL2).
//!
//! `mesh` turns a scene into buffers on the CPU; `renderer` draws them. Marks
//! are printed onto ink plates and the plates are multiplied into colour in a
//! second pass, the same model as the CPU reference in `topo-raster`.
//!
//! Where it differs from the reference: anti-aliased edges. An overprinted
//! edge of coverage `a` over existing coverage `d` is `max(d, a * s)` here
//! (a fixed-function MAX blend, which is what lets marks batch freely) and
//! `d + a * max(s - d, 0)` on the CPU. They agree on solid areas and differ
//! by part of a level-step on the edge pixels of a line crossing a tint of
//! its own ink. Strokes also always have round joins here.

mod buffers;
mod cull;
mod indices;
mod lines;
pub mod mesh;
mod offscreen;
mod patterns;
mod plates;
mod quant;
pub mod renderer;
mod setup;
mod sink;
mod slices;
mod upload;

pub use cull::DrawBounds;
pub use indices::IndexWindow;
pub use mesh::TileMesh;
pub use offscreen::{render_rgba, time_frames};
pub use renderer::{Gpu, GpuTile, Placement, Renderer, View};
pub use slices::Slices;
pub use upload::{PendingTile, TileBytes};
