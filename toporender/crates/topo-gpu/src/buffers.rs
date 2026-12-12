//! The buffers a tile is drawn from, and the commands that draw them.

use bytemuck::{Pod, Zeroable};
use topo_core::geom::Pt;

/// Positions are kept small: in steps of the tile's grid (`TileMesh::quant`),
/// which is fine enough to keep every pack coordinate exact at level 0.
#[repr(C)]
#[derive(Clone, Copy, Debug, Pod, Zeroable)]
pub struct TriVertex {
    pub pos: [u16; 2],
    /// Coverage | plate << 8 | (pattern + 1) << 16. Pattern fills take their
    /// pattern coordinates from the position.
    pub ink: u32,
}

#[repr(C)]
#[derive(Clone, Copy, Debug, Pod, Zeroable)]
pub struct LineInst {
    /// Ends, in steps of the tile's grid.
    pub p0: [u16; 2],
    pub p1: [u16; 2],
    /// Distance along the line at `p0`, paper mm, for dashes. Zero for a solid stroke.
    pub dist0: f32,
    /// Stroke width, paper mm.
    pub width: f32,
    /// Coverage | plate << 8 | butt cap at `p0` << 16 | butt cap at `p1` << 17
    /// | (index into `TileMesh::dashes` + 1, or 0 for a solid line) << 18.
    pub style: u32,
}

/// A quad in tile-local metres: tint rasters and the paper under a tile.
#[repr(C)]
#[derive(Clone, Copy, Debug, Pod, Zeroable)]
pub(crate) struct QuadVertex {
    pub pos: [f32; 2],
    pub uv: [f32; 2],
    pub ink: u32,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CmdKind {
    Tris,
    /// Triangles filled from a pattern tile; same buffers as `Tris`.
    Patterns,
    Lines,
    /// Index into `Scene::rasters`.
    Raster(u32),
}

#[derive(Clone, Debug)]
pub struct Cmd {
    pub kind: CmdKind,
    /// 0 overprint, 1 knock-out, 2 erase (see `topo_core::style::Blend`).
    pub mode: u8,
    pub start: u32,
    pub count: u32,
}

#[derive(Default)]
pub struct TileMesh {
    /// Ground position the vertex coordinates are relative to.
    pub origin: Pt,
    pub verts: Vec<TriVertex>,
    pub indices: Vec<u32>,
    pub lines: Vec<LineInst>,
    pub cmds: Vec<Cmd>,
    /// Dash patterns as (on, off, on, off) in mm.
    pub dashes: Vec<[f32; 4]>,
    /// The box this tile owns, relative to `origin` (min x, min y, max x, max y).
    /// Nothing is drawn outside it.
    pub clip: [f32; 4],
    /// The vertex grid: a position `q` is `q * quant[0] + (quant[1], quant[2])`
    /// metres from `origin`.
    pub quant: [f32; 3],
}

impl TileMesh {
    /// Uncompressed array bytes, before the upload may rebase indices.
    pub fn bytes(&self) -> usize {
        std::mem::size_of_val(&self.verts[..]) + std::mem::size_of_val(&self.indices[..]) + std::mem::size_of_val(&self.lines[..])
    }
}
