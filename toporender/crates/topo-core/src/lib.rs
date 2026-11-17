//! Backend-neutral core of the Topo50 vector renderer: geometry, projection,
//! the style model and the scene (display list) builder.

pub mod along;
pub mod build;
pub mod clip;
pub mod draw;
pub mod expr;
pub mod geom;
pub mod ink;
mod masks;
pub mod path;
pub mod prep;
pub mod proj;
pub mod scene;
pub mod snap;
pub mod style;
pub mod text;
