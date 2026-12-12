//! A frame drawn a part at a time. A phone's GPU can need more than one
//! display frame for a plates pass over dense tiles; a host that keeps what
//! it draws (cached cells) spreads the pass over several frames instead, so
//! no frame of its own waits on it.

use crate::cull::Clip;
use crate::mesh::CmdKind;
use crate::renderer::{Draw, Gpu, GpuTile, Placement, Renderer, SAMPLES};
use topo_core::geom::Pt;

/// Roughly the vertices a draw makes the GPU shade.
fn cost(tile: &GpuTile, draw: &Draw) -> u64 {
    let Some(i) = draw.cmd else { return 6 };
    let cmd = &tile.cmds[i];
    match cmd.kind {
        CmdKind::Tris | CmdKind::Patterns => draw.count as u64,
        // Four vertices a segment, and the costlier shader.
        CmdKind::Lines => draw.count as u64 * 6,
        CmdKind::Raster(_) => 6,
    }
}

/// A plates pass in progress. The plates of its size belong to it until
/// `finish_slices`: nothing else may draw at that size meanwhile, and its
/// tiles must be passed again, in the same order, to each call.
pub struct Slices {
    size: [u32; 2],
    samples: u32,
    draws: Vec<Draw>,
    next: usize,
    started: bool,
    /// The cost of every draw, and of those made so far.
    pub total: u64,
    pub done: u64,
}

impl Renderer {
    /// Start drawing `tiles` into a `size` pixel frame, each placed by `place`.
    pub fn begin_slices(&mut self, gpu: &Gpu, size: [u32; 2], place: &dyn Fn(Pt) -> Placement, tiles: &[&GpuTile]) -> Slices {
        let samples = if self.set(self.samples).is_some() { self.samples } else { SAMPLES };
        let clips: Vec<_> = tiles
            .iter()
            .map(|tile| {
                let view = self.aim(gpu, tile, place, size, size);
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
        let total = draws.iter().map(|d| cost(tiles[d.tile], d)).sum();
        Slices { size, samples, draws, next: 0, started: false, total, done: 0 }
    }

    /// Print the next draws, about `budget` of cost (at least one draw).
    /// True once the plates are complete.
    pub fn advance_slices(&mut self, gpu: &Gpu, job: &mut Slices, tiles: &[&GpuTile], budget: u64) -> bool {
        let i = self.targets(gpu, job.size[0], job.size[1], job.samples);
        let (start, mut spent) = (job.next, 0);
        while let Some(draw) = job.draws.get(job.next) {
            // Fragments of one command stay in the same submission. Splitting
            // it to skip work must not add frames to a cell.
            if spent >= budget && job.next != start {
                let prev = &job.draws[job.next - 1];
                if (prev.tile, prev.cmd) != (draw.tile, draw.cmd) {
                    break;
                }
            }
            spent += cost(tiles[draw.tile], draw);
            job.next += 1;
        }
        let last = job.next == job.draws.len();
        let mut enc = gpu.device.create_command_encoder(&Default::default());
        let set = self.set(job.samples).expect("the job began with a built set");
        self.draw_plates(&mut enc, tiles, &self.targets[i].plates, set, &job.draws[start..job.next], !job.started, last);
        gpu.queue.submit([enc.finish()]);
        job.started = true;
        job.done += spent;
        last
    }

    /// Compose the finished plates into `target`.
    pub fn finish_slices(&mut self, gpu: &Gpu, job: Slices, target: &wgpu::TextureView) {
        let i = self.targets(gpu, job.size[0], job.size[1], job.samples);
        let mut enc = gpu.device.create_command_encoder(&Default::default());
        self.compose_pass(&mut enc, i, target);
        gpu.queue.submit([enc.finish()]);
    }
}
