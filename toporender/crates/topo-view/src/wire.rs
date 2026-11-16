//! A prepared tile as bytes, so a browser worker can hand its mesh to the
//! render thread in one transferable buffer.
//!
//! Layout: the length of the head (u32, little-endian), the head (everything
//! small, with the length of each bulk array), then the bulk arrays one after
//! another: vertices, indices, line instances, then each raster's samples.
//! A reader that holds the bytes elsewhere (a JavaScript buffer) can copy each
//! array straight into place with `Prepared::decode_with`.

use crate::Prepared;
use anyhow::{Result, bail, ensure};
use bytemuck::Zeroable;
use topo_core::geom::Pt;
use topo_core::scene::{RasterLayer, Scene};
use topo_gpu::mesh::{Cmd, CmdKind, LineInst, TileMesh, TriVertex};
use topo_pack::wire::{Reader, Writer};

impl Prepared {
    pub fn encode(&self) -> Vec<u8> {
        let (m, s) = (&self.mesh, &self.scene);
        let mut w = Writer::default();
        w.f64(m.origin.x);
        w.f64(m.origin.y);
        m.clip.iter().chain(&m.quant).for_each(|v| w.f32(*v));
        w.uint(m.verts.len() as u64);
        w.uint(m.indices.len() as u64);
        w.uint(m.lines.len() as u64);
        w.uint(m.cmds.len() as u64);
        for c in &m.cmds {
            let (kind, raster) = match c.kind {
                CmdKind::Tris => (0, 0),
                CmdKind::Patterns => (1, 0),
                CmdKind::Lines => (2, 0),
                CmdKind::Raster(i) => (3, i),
            };
            w.u8(kind);
            w.uint(raster as u64);
            w.u8(c.mode);
            w.uint(c.start as u64);
            w.uint(c.count as u64);
        }
        w.uint(m.dashes.len() as u64);
        m.dashes.iter().flatten().for_each(|v| w.f32(*v));
        w.f64(s.metres_per_mm);
        w.uint(s.rasters.len() as u64);
        for r in &s.rasters {
            w.f64(r.origin.x);
            w.f64(r.origin.y);
            w.f64(r.pixel);
            w.uint(r.width as u64);
            w.uint(r.height as u64);
            w.u8(r.plate);
            w.uint(r.data.len() as u64);
        }
        let bulk = [bytemuck::cast_slice(&m.verts), bytemuck::cast_slice(&m.indices), bytemuck::cast_slice(&m.lines)];
        let rasters = s.rasters.iter().map(|r| &r.data[..]);
        let total = 4 + w.buf.len() + bulk.iter().map(|b| b.len()).sum::<usize>() + s.rasters.iter().map(|r| r.data.len()).sum::<usize>();
        let mut out = Vec::with_capacity(total);
        out.extend_from_slice(&(w.buf.len() as u32).to_le_bytes());
        out.extend_from_slice(&w.buf);
        bulk.into_iter().chain(rasters).for_each(|b| out.extend_from_slice(b));
        out
    }

    /// Bytes of head that follow the 4-byte length at the start of an encoding.
    pub fn head_len(start: [u8; 4]) -> usize {
        u32::from_le_bytes(start) as usize
    }

    pub fn decode(bytes: &[u8]) -> Result<Prepared> {
        ensure!(bytes.len() >= 4, "prepared tile is truncated");
        let head = 4 + Self::head_len(bytes[..4].try_into()?);
        ensure!(bytes.len() >= head, "prepared tile is truncated");
        let mut at = head;
        Self::decode_with(&bytes[4..head], bytes.len() - head, |dst| {
            dst.copy_from_slice(&bytes[at..at + dst.len()]);
            at += dst.len();
        })
    }

    /// Decode from the head (without its length) and `bulk` bytes held
    /// elsewhere: `fill` is called once per bulk array, in order, to copy the
    /// next `dst.len()` bytes into place.
    pub fn decode_with(head: &[u8], bulk: usize, mut fill: impl FnMut(&mut [u8])) -> Result<Prepared> {
        let (mut p, sizes) = Self::decode_head(head)?;
        ensure!(sizes.iter().sum::<usize>() == bulk, "prepared tile has the wrong length");
        let m = &mut p.mesh;
        m.verts = vec![TriVertex::zeroed(); sizes[0] / size_of::<TriVertex>()];
        fill(bytemuck::cast_slice_mut(&mut m.verts));
        m.indices = vec![0u32; sizes[1] / 4];
        fill(bytemuck::cast_slice_mut(&mut m.indices));
        m.lines = vec![LineInst::zeroed(); sizes[2] / size_of::<LineInst>()];
        fill(bytemuck::cast_slice_mut(&mut m.lines));
        for (layer, len) in p.scene.rasters.iter_mut().zip(&sizes[3..]) {
            layer.data = vec![0; *len];
            fill(&mut layer.data);
        }
        Ok(p)
    }

    /// Decode the head alone: the tile with its arrays and samples left
    /// empty, and the byte length of each bulk part in order (see `TileBytes`).
    pub fn decode_head(head: &[u8]) -> Result<(Prepared, Vec<usize>)> {
        let mut r = Reader::new(head, usize::MAX);
        let origin = Pt::new(r.f64()?, r.f64()?);
        let clip = [r.f32()?, r.f32()?, r.f32()?, r.f32()?];
        let quant = [r.f32()?, r.f32()?, r.f32()?];
        let (nv, ni, nl) = (r.uint()? as usize, r.uint()? as usize, r.uint()? as usize);
        let mut sizes = vec![nv * size_of::<TriVertex>(), ni * 4, nl * size_of::<LineInst>()];
        let mut cmds = Vec::new();
        for _ in 0..r.count::<Cmd>()? {
            let (kind, raster) = (r.u8()?, r.uint()? as u32);
            let kind = match kind {
                0 => CmdKind::Tris,
                1 => CmdKind::Patterns,
                2 => CmdKind::Lines,
                3 => CmdKind::Raster(raster),
                k => bail!("unknown draw command {k}"),
            };
            cmds.push(Cmd { kind, mode: r.u8()?, start: r.uint()? as u32, count: r.uint()? as u32 });
        }
        let mut dashes = Vec::new();
        for _ in 0..r.count::<[f32; 4]>()? {
            dashes.push([r.f32()?, r.f32()?, r.f32()?, r.f32()?]);
        }
        let metres_per_mm = r.f64()?;
        let mut rasters = Vec::new();
        for _ in 0..r.count::<RasterLayer>()? {
            let (origin, pixel) = (Pt::new(r.f64()?, r.f64()?), r.f64()?);
            let (width, height, plate) = (r.uint()? as u32, r.uint()? as u32, r.u8()?);
            let len = r.uint()? as usize;
            ensure!(len == width as usize * height as usize, "raster samples do not match its size");
            rasters.push(RasterLayer { origin, pixel, width, height, plate, data: Vec::new() });
            sizes.push(len);
        }
        let mesh = TileMesh { origin, verts: Vec::new(), indices: Vec::new(), lines: Vec::new(), cmds, dashes, clip, quant };
        Ok((Prepared { mesh, scene: Scene { metres_per_mm, rasters, ..Scene::default() }, bulk: None }, sizes))
    }
}
