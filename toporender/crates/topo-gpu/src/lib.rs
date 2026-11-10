//! GPU renderer for Topo50 scenes (wgpu: Vulkan, Metal, GLES, WebGPU, WebGL2).
//!
//! `mesh` turns a scene into buffers on the CPU; `renderer` draws them. Marks
//! are printed onto ink plates with a MAX blend and the plates are multiplied
//! into colour in a second pass, mirroring the CPU reference in `topo-raster`.

mod buffers;
pub mod mesh;
mod offscreen;
mod patterns;
pub mod renderer;
mod setup;

pub use mesh::TileMesh;
pub use offscreen::{render_rgba, time_frames};
pub use renderer::{Gpu, GpuTile, Renderer, View};
