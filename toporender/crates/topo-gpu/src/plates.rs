//! The plates pass: every tile's marks printed onto the ink plates, whole or
//! a part at a time.

use crate::cull::Clip;
use crate::mesh::{CmdKind, TriVertex};
use crate::renderer::{Draw, Gpu, GpuTile, Pipe, PipeKind, Placement, PlateTargets, Renderer, SKIP, interleave, pipe};
use topo_core::geom::Pt;

impl Renderer {
    /// The draws of a plates pass over `tiles`, in the order they are made:
    /// each tile's commands (`None`: its paper) in its own order, gathered
    /// by pipeline across tiles, less what profiling asks to skip.
    pub(crate) fn plan(&self, tiles: &[&GpuTile]) -> Vec<Draw> {
        let skip = SKIP.load(std::sync::atomic::Ordering::Relaxed);
        let for_tile = |(t, tile): (usize, &&GpuTile)| {
            let paper = self.transparent.then_some(Draw { tile: t, cmd: None, start: 0, count: 6 });
            let kept = tile.cmds.iter().enumerate().filter_map(|(i, cmd)| {
                let bit = match cmd.kind {
                    CmdKind::Lines => 1,
                    CmdKind::Tris | CmdKind::Patterns => 2,
                    CmdKind::Raster(_) => 4,
                };
                (skip & bit == 0).then_some(Draw { tile: t, cmd: Some(i), start: cmd.start, count: cmd.count })
            });
            paper.into_iter().chain(kept).collect::<Vec<_>>()
        };
        if let [tile] = tiles {
            return for_tile((0, tile));
        }
        let draws: Vec<_> = tiles.iter().enumerate().map(for_tile).collect();
        let keys: Vec<Vec<Pipe>> = draws.iter().zip(tiles).map(|(c, tile)| c.iter().map(|d| pipe(d.cmd.map(|i| &tile.cmds[i]))).collect()).collect();
        interleave(&keys).into_iter().map(|(t, i)| draws[t][i]).collect()
    }

    /// Aim and cull in identical shader coordinates for cached cells and
    /// whole frames, including when the plates use a reduced resolution.
    pub(crate) fn view_plan(&self, gpu: &Gpu, size: [u32; 2], plates: [u32; 2], place: &dyn Fn(Pt) -> Placement, tiles: &[&GpuTile]) -> Vec<Draw> {
        if tiles.iter().all(|t| t.bounds.is_none()) {
            for tile in tiles {
                self.aim(gpu, tile, place, size, plates);
            }
            return self.plan(tiles);
        }
        let clips: Vec<_> = tiles
            .iter()
            .map(|tile| {
                let view = self.aim(gpu, tile, place, size, plates);
                tile.bounds.as_ref().map(|bounds| (bounds, Clip::new(&view, bounds.width)))
            })
            .collect();
        let plan = self.plan(tiles);
        let mut draws = Vec::with_capacity(plan.len());
        for draw in plan {
            if let (Some(cmd), Some((bounds, clip))) = (draw.cmd, &clips[draw.tile]) {
                bounds.visible(clip, draw, tiles[draw.tile].cmds[cmd].kind, &mut draws);
            } else {
                draws.push(draw);
            }
        }
        draws
    }

    /// The plates pass: print every tile's marks onto the ink plates, with
    /// the pipelines of `set` (whose sample count the targets must have).
    pub(crate) fn plates_pass(&self, enc: &mut wgpu::CommandEncoder, tiles: &[&GpuTile], targets: &PlateTargets, set: &crate::setup::PlateSet) {
        self.draw_plates(enc, tiles, targets, set, &self.plan(tiles), true, true);
    }

    /// Part of a plates pass: `draws` of `plan`, in order. The `first` part
    /// clears the plates; the `last` resolves them. Between the two the
    /// plates keep what earlier parts printed, so a pass can be spread over
    /// several frames.
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn draw_plates(
        &self,
        enc: &mut wgpu::CommandEncoder,
        tiles: &[&GpuTile],
        targets: &PlateTargets,
        set: &crate::setup::PlateSet,
        draws: &[Draw],
        first: bool,
        last: bool,
    ) {
        let attach = |i: usize| {
            let load = if first { wgpu::LoadOp::Clear(wgpu::Color::TRANSPARENT) } else { wgpu::LoadOp::Load };
            Some(match &targets.msaa {
                Some(msaa) => wgpu::RenderPassColorAttachment {
                    view: &msaa[i],
                    depth_slice: None,
                    resolve_target: last.then_some(&targets.resolved[i]),
                    // Multisampled storage is only needed until the resolve.
                    ops: wgpu::Operations { load, store: if last { wgpu::StoreOp::Discard } else { wgpu::StoreOp::Store } },
                },
                None => wgpu::RenderPassColorAttachment {
                    view: &targets.resolved[i],
                    depth_slice: None,
                    resolve_target: None,
                    ops: wgpu::Operations { load, store: wgpu::StoreOp::Store },
                },
            })
        };
        let mut pass =
            enc.begin_render_pass(&wgpu::RenderPassDescriptor { label: Some("plates"), color_attachments: &[attach(0), attach(1)], ..Default::default() });
        // What is bound: pipeline, tile (bind group 0) and that tile's vertex buffer.
        let (mut pipeline, mut bound, mut buffer) = (None, usize::MAX, None);
        let mut base = 0;
        for &Draw { tile: t, cmd: index, start, count } in draws {
            let tile = tiles[t];
            let cmd = index.map(|i| &tile.cmds[i]);
            let key = pipe(cmd);
            if bound != t {
                pass.set_bind_group(0, &tile.bind, &[]);
                (bound, buffer) = (t, None);
            }
            if pipeline != Some(key) {
                let k = key.1 as usize;
                pass.set_pipeline(match key.0 {
                    PipeKind::Paper => &set.paper,
                    PipeKind::Tris => &set.tri[k],
                    PipeKind::Patterns => &set.pattern[k.min(1)],
                    PipeKind::Lines => &set.line[k],
                    PipeKind::Tint => &set.tint[k.min(1)],
                });
                if key.0 == PipeKind::Patterns {
                    pass.set_bind_group(1, &self.patterns, &[]);
                }
                pipeline = Some(key);
            }
            let Some(cmd) = cmd else {
                pass.set_vertex_buffer(0, tile.paper.slice(..));
                buffer = None;
                pass.draw(0..6, 0..1);
                continue;
            };
            match cmd.kind {
                CmdKind::Tris | CmdKind::Patterns => {
                    if buffer != Some(CmdKind::Tris) {
                        let format = if tile.windows.is_empty() { wgpu::IndexFormat::Uint32 } else { wgpu::IndexFormat::Uint16 };
                        pass.set_index_buffer(tile.indices.slice(..), format);
                    }
                    crate::indices::ranges(&tile.windows, start..start + count, |next, range| {
                        if buffer != Some(CmdKind::Tris) || base != next {
                            base = next;
                            pass.set_vertex_buffer(0, tile.verts.slice((base as u64 * size_of::<TriVertex>() as u64)..));
                            buffer = Some(CmdKind::Tris);
                        }
                        pass.draw_indexed(range, 0, 0..1);
                    });
                }
                CmdKind::Lines => {
                    if buffer != Some(CmdKind::Lines) {
                        pass.set_vertex_buffer(0, tile.lines.slice(..));
                        buffer = Some(CmdKind::Lines);
                    }
                    pass.draw(0..4, start..start + count);
                }
                CmdKind::Raster(r) => {
                    let Some(Some(tint)) = tile.tints.get(r as usize) else { continue };
                    pass.set_bind_group(2, &tint.bind, &[]);
                    pass.set_vertex_buffer(0, tint.quad.slice(..));
                    buffer = None;
                    pass.draw(0..6, 0..1);
                }
            }
        }
    }
}
