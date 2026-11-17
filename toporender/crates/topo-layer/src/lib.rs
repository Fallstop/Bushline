//! A pack as a layer of another map (MapLibre), built so that a moving map
//! costs almost nothing to draw.
//!
//! Drawing the vectors is the expensive part, so it is not done per frame.
//! The layer draws the map once into *cells*: screen-aligned textures on a
//! grid fixed in the ground (a *generation*, made for one scale and bearing).
//! Each frame the host only places the cells that show with its camera, a
//! handful of textured quads. Panning draws at most the cells that come into
//! view, one at a time and a part per frame, so no frame waits on the GPU
//! for long; zooming and turning stretch the cells on
//! show until a generation for the new scale is ready, and a map at rest gets
//! a generation matching its camera exactly, texel for pixel.

pub mod affine;
mod cells;
pub mod compose;
mod generation;
mod layer;
mod types;

pub use layer::Layer;
pub use types::{Camera, Frame, Options, Pack, Quad, State};

#[cfg(all(test, not(target_arch = "wasm32")))]
mod tests;
