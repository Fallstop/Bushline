//! The buffers a tile is drawn from, and the commands that draw them.

use bytemuck::{Pod, Zeroable};
use topo_core::geom::Pt;

#[repr(C)]
#[derive(Clone, Copy, Debug, Pod, Zeroable)]
pub struct TriVertex {
    /// Ground metres relative to the tile origin (x east, y north).
    pub pos: [f32; 2],
    /// Position in pattern repeats, for pattern fills.
    pub uv: [f32; 2],
    /// Coverage | plate << 8 | (pattern + 1) << 16.
    pub ink: u32,
}

#[repr(C)]
#[derive(Clone, Copy, Debug, Pod, Zeroable)]
pub struct LineInst {
    pub p0: [f32; 2],
    pub p1: [f32; 2],
    /// Distance along the line at `p0`, paper mm (drives dashes).
    pub dist0: f32,
    /// Stroke width, paper mm.
    pub width: f32,
    /// Index into `TileMesh::dashes`, or -1 for a solid line.
    pub dash: f32,
    /// Bit 0: butt cap at `p0`; bit 1: butt cap at `p1`.
    pub caps: f32,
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
}

impl TileMesh {
    /// Bytes of GPU buffers this mesh uploads to.
    pub fn bytes(&self) -> usize {
        std::mem::size_of_val(&self.verts[..]) + std::mem::size_of_val(&self.indices[..]) + std::mem::size_of_val(&self.lines[..])
    }
}
