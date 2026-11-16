//! The vector Topo layer of Bushline's web app. A MapLibre custom layer asks
//! it for a frame with MapLibre's camera; it draws the pack in NZTM, placed
//! tile by tile into Web Mercator, onto its own canvas, transparent where the
//! pack has no tiles. Tiles stream over HTTP range requests and are decoded
//! and meshed in Web Workers.

pub mod camera;
#[cfg(target_arch = "wasm32")]
mod shared;
#[cfg(target_arch = "wasm32")]
mod source;
#[cfg(target_arch = "wasm32")]
mod web;
