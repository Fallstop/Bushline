//! A prepared tile as bytes, so a browser worker can hand its mesh to the
//! render thread in one transferable buffer.

use crate::Prepared;
use anyhow::{Result, bail};
use topo_core::geom::Pt;
use topo_core::scene::{RasterLayer, Scene};
use topo_gpu::mesh::{Cmd, CmdKind, TileMesh};
use topo_pack::wire::{Reader, Writer};

impl Prepared {
    pub fn encode(&self) -> Vec<u8> {
        let (m, s) = (&self.mesh, &self.scene);
        let mut w = Writer::default();
        w.f64(m.origin.x);
        w.f64(m.origin.y);
        m.clip.iter().for_each(|v| w.f32(*v));
        w.bytes(bytemuck::cast_slice(&m.verts));
        w.bytes(bytemuck::cast_slice(&m.indices));
        w.bytes(bytemuck::cast_slice(&m.lines));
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
            w.bytes(&r.data);
        }
        w.buf
    }

    pub fn decode(bytes: &[u8]) -> Result<Prepared> {
        let mut r = Reader::new(bytes, usize::MAX);
        let origin = Pt::new(r.f64()?, r.f64()?);
        let clip = [r.f32()?, r.f32()?, r.f32()?, r.f32()?];
        // Copies, because the bytes need not be aligned for the vertex types.
        let verts = bytemuck::pod_collect_to_vec(r.bytes()?);
        let indices = bytemuck::pod_collect_to_vec(r.bytes()?);
        let lines = bytemuck::pod_collect_to_vec(r.bytes()?);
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
            rasters.push(RasterLayer { origin, pixel, width, height, plate, data: r.bytes()?.to_vec() });
        }
        let mesh = TileMesh { origin, verts, indices, lines, cmds, dashes, clip };
        Ok(Prepared { mesh, scene: Scene { metres_per_mm, rasters, ..Scene::default() } })
    }
}
