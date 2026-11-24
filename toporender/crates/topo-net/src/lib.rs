//! The walking network: every road and track as one routable graph, cut into
//! tiles a device reads by byte range, from a file or over HTTP.
//!
//! Layout: magic, header length, a header (grid, sources, tile index), then one
//! zstd block per tile. A tile holds its junctions, every edge that touches
//! one of them (an edge between two tiles is written in both) and the edges'
//! shapes, so a search needs only the tiles it walks through.
//!
//! Coordinates are NZTM on one national lattice of `Grid::quantum` metres, so
//! a point means the same in every tile.

mod class;
#[cfg(feature = "encode")]
pub mod encode;
mod file;
mod graph;
mod route;
mod search;
mod session;
mod snap;
#[cfg(feature = "encode")]
mod split;
mod tile;
pub mod wire;

pub use class::{Attr, CLASSES, Class, Profile, flag};
pub use file::{Grid, Header, PREFIX, TileEntry, header_len, read_header};
pub use graph::{Graph, NodeId};
pub use route::{Route, Run};
pub use search::{Outcome, Search};
pub use session::{Session, encode_route};
pub use snap::{Snap, nearest};
pub use tile::{Edge, FOREIGN, Tile};

/// A point on the national lattice, in quanta.
pub type Q = (i32, i32);
