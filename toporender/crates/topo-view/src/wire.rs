//! A prepared tile as bytes, so a browser worker can hand its mesh to the
//! render thread in one transferable buffer.
//!
//! Layout: the length of the head (u32, little-endian), the head (everything
//! small, with the length of each bulk array), then the bulk arrays one after
//! another: vertices, indices, line instances, then each raster's samples.
//! Short indices add a table of vertex windows. Large worker transfers can
//! append conservative draw bounds after that table (empty for u32 indices).
//! This is private to workers and the page from the same build. Pack
//! files are unchanged. A head without that table still uses u32 indices.

use crate::Prepared;
use anyhow::{Context, Result, bail, ensure};
use bytemuck::Zeroable;
use std::borrow::Cow;
use topo_core::geom::Pt;
use topo_core::scene::{RasterLayer, Scene};
use topo_gpu::mesh::{Cmd, CmdKind, LineInst, TileMesh, TriVertex};
use topo_gpu::{DrawBounds, IndexWindow};
use topo_pack::wire::{Reader, Writer};

/// Layout of a worker's bulk arrays and the optional CPU-side draw index.
pub struct TransferLayout {
    pub sizes: Vec<usize>,
    pub windows: Vec<IndexWindow>,
    pub bounds: Option<DrawBounds>,
}

impl Prepared {
    pub fn encode(&self) -> Vec<u8> {
        self.encode_parts().concat()
    }

    /// Header and arrays separately so a worker can copy them straight
    /// into one transferable ArrayBuffer, without a second tile in WASM.
    pub fn encode_parts(&self) -> Vec<Cow<'_, [u8]>> {
        self.parts(None)
    }

    /// A worker can append the small draw index to its header. Geometry still
    /// goes straight from the transferable buffer into the GPU upload.
    pub fn worker_parts(&self) -> Vec<Cow<'_, [u8]>> {
        self.parts(self.bulk.as_ref().and_then(|s| s.bounds()))
    }

    fn parts(&self, bounds: Option<&DrawBounds>) -> Vec<Cow<'_, [u8]>> {
        let (m, s) = (&self.mesh, &self.scene);
        let mut parts = Vec::with_capacity(4 + s.rasters.len());
        parts.push(Cow::Borrowed(&[][..]));
        let mut windows = &[][..];
        if let Some(source) = &self.bulk {
            windows = source.index_windows();
            parts.extend((0..3 + s.rasters.len()).map(|part| source.bytes(part)));
        } else {
            parts.push(Cow::Borrowed(bytemuck::cast_slice(&m.verts)));
            parts.push(Cow::Borrowed(bytemuck::cast_slice(&m.indices)));
            parts.push(Cow::Borrowed(bytemuck::cast_slice(&m.lines)));
            parts.extend(s.rasters.iter().map(|r| Cow::Borrowed(&r.data[..])));
        }
        let mut w = Writer::default();
        w.buf.extend_from_slice(&[0; 4]);
        w.f64(m.origin.x);
        w.f64(m.origin.y);
        m.clip.iter().chain(&m.quant).for_each(|v| w.f32(*v));
        w.uint((parts[1].len() / size_of::<TriVertex>()) as u64);
        // Count 4-byte words in either layout (including the final pad).
        w.uint((parts[2].len() / 4) as u64);
        w.uint((parts[3].len() / size_of::<LineInst>()) as u64);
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
        for (r, part) in s.rasters.iter().zip(&parts[4..]) {
            w.f64(r.origin.x);
            w.f64(r.origin.y);
            w.f64(r.pixel);
            w.uint(r.width as u64);
            w.uint(r.height as u64);
            w.u8(r.plate);
            w.uint(part.len() as u64);
        }
        if !windows.is_empty() || bounds.is_some() {
            w.uint(windows.len() as u64);
            for window in windows {
                w.uint(window.first as u64);
                w.uint(window.base as u64);
            }
        }
        if let Some(bounds) = bounds {
            let (width, triangles, lines) = bounds.parts();
            w.f32(width);
            w.bytes(triangles);
            w.bytes(lines);
        }
        let len = (w.buf.len() - 4) as u32;
        w.buf[..4].copy_from_slice(&len.to_le_bytes());
        parts[0] = Cow::Owned(w.buf);
        parts
    }

    /// Bytes of head that follow the 4-byte length at the start of an encoding.
    pub fn head_len(start: [u8; 4]) -> usize {
        u32::from_le_bytes(start) as usize
    }

    pub fn decode(bytes: &[u8]) -> Result<Prepared> {
        ensure!(bytes.len() >= 4, "prepared tile is truncated");
        let head = Self::head_len(bytes[..4].try_into()?).checked_add(4).context("prepared tile is truncated")?;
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
        let (mut p, sizes, windows) = Self::decode_upload_head(head)?;
        ensure!(sizes.iter().try_fold(0usize, |total, &n| total.checked_add(n)) == Some(bulk), "prepared tile has the wrong length");
        let m = &mut p.mesh;
        m.verts = vec![TriVertex::zeroed(); sizes[0] / size_of::<TriVertex>()];
        fill(bytemuck::cast_slice_mut(&mut m.verts));
        if windows.is_empty() {
            m.indices = vec![0u32; sizes[1] / 4];
            fill(bytemuck::cast_slice_mut(&mut m.indices));
            ensure!(m.indices.iter().all(|&i| (i as usize) < m.verts.len()), "bad vertex index");
        } else {
            // Only this CPU round trip needs to expand indices. The page
            // keeps the short form in the worker's buffer through upload.
            let mut short = vec![0u16; sizes[1] / 2];
            fill(bytemuck::cast_slice_mut(&mut short));
            let count = short.len() / 3 * 3;
            m.indices.reserve_exact(count);
            for (i, w) in windows.iter().enumerate() {
                let end = windows.get(i + 1).map_or(count, |next| next.first as usize);
                for &v in &short[w.first as usize..end] {
                    ensure!(v != u16::MAX, "reserved vertex index");
                    let index = w.base.checked_add(u32::from(v)).context("bad vertex index")?;
                    ensure!((index as usize) < m.verts.len(), "bad vertex index");
                    m.indices.push(index);
                }
            }
        }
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
        let (p, sizes, windows) = Self::decode_upload_head(head)?;
        ensure!(windows.is_empty(), "use decode_upload_head for rebased indices");
        Ok((p, sizes))
    }

    /// As `decode_head`, including the vertex windows needed for short indices.
    pub fn decode_upload_head(head: &[u8]) -> Result<(Prepared, Vec<usize>, Vec<IndexWindow>)> {
        let (p, layout) = Self::decode_worker_head(head)?;
        Ok((p, layout.sizes, layout.windows))
    }

    pub fn decode_worker_head(head: &[u8]) -> Result<(Prepared, TransferLayout)> {
        let mut r = Reader::new(head, usize::MAX);
        let origin = Pt::new(r.f64()?, r.f64()?);
        let clip = [r.f32()?, r.f32()?, r.f32()?, r.f32()?];
        let quant = [r.f32()?, r.f32()?, r.f32()?];
        let mut size = |stride| usize::try_from(r.uint()?)?.checked_mul(stride).context("prepared array too large");
        let mut sizes = vec![size(size_of::<TriVertex>())?, size(4)?, size(size_of::<LineInst>())?];
        let mut cmds = Vec::new();
        for _ in 0..r.count::<Cmd>()? {
            let (kind, raster) = (r.u8()?, u32::try_from(r.uint()?)?);
            let kind = match kind {
                0 => CmdKind::Tris,
                1 => CmdKind::Patterns,
                2 => CmdKind::Lines,
                3 => CmdKind::Raster(raster),
                k => bail!("unknown draw command {k}"),
            };
            cmds.push(Cmd { kind, mode: r.u8()?, start: u32::try_from(r.uint()?)?, count: u32::try_from(r.uint()?)? });
        }
        let mut dashes = Vec::new();
        for _ in 0..r.count::<[f32; 4]>()? {
            dashes.push([r.f32()?, r.f32()?, r.f32()?, r.f32()?]);
        }
        let metres_per_mm = r.f64()?;
        let mut rasters = Vec::new();
        for _ in 0..r.count::<RasterLayer>()? {
            let (origin, pixel) = (Pt::new(r.f64()?, r.f64()?), r.f64()?);
            let (width, height, plate) = (u32::try_from(r.uint()?)?, u32::try_from(r.uint()?)?, r.u8()?);
            let len = usize::try_from(r.uint()?)?;
            ensure!(Some(len) == (width as usize).checked_mul(height as usize), "raster samples do not match its size");
            rasters.push(RasterLayer { origin, pixel, width, height, plate, data: Vec::new() });
            sizes.push(len);
        }
        let mut windows: Vec<IndexWindow> = Vec::new();
        if !r.is_empty() {
            let count = r.count::<IndexWindow>()?;
            ensure!(if count == 0 { !r.is_empty() } else { count <= IndexWindow::LIMIT && sizes[1] % 6 <= 2 }, "bad index table");
            for _ in 0..count {
                let first = u32::try_from(r.uint()?)?;
                let base = u32::try_from(r.uint()?)?;
                let ordered = windows.last().map_or(first == 0, |prev| first > prev.first);
                ensure!(ordered && first.is_multiple_of(3) && (first as usize) < sizes[1] / 6 * 3, "bad index window");
                ensure!((base as usize) < sizes[0] / size_of::<TriVertex>(), "bad vertex base");
                windows.push(IndexWindow { first, base });
            }
        }
        let index_count = if windows.is_empty() { sizes[1] / 4 } else { sizes[1] / 6 * 3 };
        let bounds = if r.is_empty() {
            None
        } else {
            let b = DrawBounds::from_parts(r.f32()?, r.bytes()?, r.bytes()?, index_count, sizes[2] / size_of::<LineInst>()).context("bad draw bounds")?;
            ensure!(r.is_empty(), "unexpected bytes after draw bounds");
            Some(b)
        };
        for c in &cmds {
            let end = c.start.checked_add(c.count).context("bad draw range")? as usize;
            let valid = match c.kind {
                CmdKind::Tris | CmdKind::Patterns => c.start.is_multiple_of(3) && c.count.is_multiple_of(3) && end <= index_count,
                CmdKind::Lines => end <= sizes[2] / size_of::<LineInst>(),
                CmdKind::Raster(i) => (i as usize) < rasters.len(),
            };
            ensure!(c.mode <= 2 && valid, "bad draw command");
        }
        let mesh = TileMesh { origin, verts: Vec::new(), indices: Vec::new(), lines: Vec::new(), cmds, dashes, clip, quant };
        Ok((Prepared { mesh, scene: Scene { metres_per_mm, rasters, ..Scene::default() }, bulk: None }, TransferLayout { sizes, windows, bounds }))
    }
}
