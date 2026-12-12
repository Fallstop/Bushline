//! Skip runs of geometry completely outside the viewport. The worker
//! records one box per contiguous block, never sorting by position:
//! knock-outs, erases and pattern fills must keep their exact order.

use crate::mesh::{CmdKind, TileMesh};
use crate::renderer::{Draw, ViewUniform};

// Similar work per block on either pipeline. Index blocks end on triangles.
const INDICES: usize = 3 * 256;
const SEGMENTS: usize = INDICES / 6;
// A few invisible blocks cost less than an extra draw and backend validation.
const GAP: usize = 10;

#[repr(C)]
#[derive(Clone, Copy, bytemuck::Pod, bytemuck::Zeroable)]
struct Bounds {
    lo: [u16; 2],
    hi: [u16; 2],
}

impl Bounds {
    fn of(points: impl Iterator<Item = [u16; 2]>) -> Self {
        let (mut lo, mut hi) = ([u16::MAX; 2], [0u16; 2]);
        for p in points {
            for i in 0..2 {
                lo[i] = lo[i].min(p[i]);
                hi[i] = hi[i].max(p[i]);
            }
        }
        Self { lo, hi }
    }
}

/// Optional CPU-side bounds carried from a tile worker into the cache.
pub struct DrawBounds {
    triangles: Vec<Bounds>,
    lines: Vec<Bounds>,
    pub(crate) width: f32,
}

impl DrawBounds {
    pub(crate) fn new(mesh: &TileMesh) -> Option<Self> {
        // Small tiles are cheap.
        if mesh.indices.len() + 6 * mesh.lines.len() < 64 * 1024 {
            return None;
        }
        let triangles = mesh.indices.chunks(INDICES).map(|c| Bounds::of(c.iter().map(|&i| mesh.verts[i as usize].pos))).collect();
        let mut width = 0f32;
        let lines = mesh
            .lines
            .chunks(SEGMENTS)
            .map(|c| {
                Bounds::of(c.iter().flat_map(|s| {
                    width = width.max(s.width.abs());
                    [s.p0, s.p1]
                }))
            })
            .collect();
        Some(Self { triangles, lines, width })
    }

    /// Native-endian like the vertex data. Worker and reader are from one build.
    pub fn parts(&self) -> (f32, &[u8], &[u8]) {
        (self.width, bytemuck::cast_slice(&self.triangles), bytemuck::cast_slice(&self.lines))
    }

    /// Derive block counts from the mesh. An incomplete table could skip visible geometry.
    pub fn from_parts(width: f32, triangles: &[u8], lines: &[u8], indices: usize, segments: usize) -> Option<Self> {
        fn read(bytes: &[u8], n: usize) -> Option<Vec<Bounds>> {
            if bytes.len() != n.checked_mul(size_of::<Bounds>())? {
                return None;
            }
            // Header fields have no alignment guarantee.
            let mut boxes = vec![bytemuck::Zeroable::zeroed(); n];
            bytemuck::cast_slice_mut(&mut boxes).copy_from_slice(bytes);
            Some(boxes)
        }
        if !width.is_finite() || width < 0.0 {
            return None;
        }
        let triangles = read(triangles, indices.div_ceil(INDICES))?;
        let lines = read(lines, segments.div_ceil(SEGMENTS))?;
        Some(Self { width, triangles, lines })
    }

    pub(crate) fn visible(&self, clip: &Clip, draw: Draw, kind: CmdKind, out: &mut Vec<Draw>) {
        let (blocks, step) = match kind {
            CmdKind::Tris | CmdKind::Patterns => (&self.triangles, INDICES),
            CmdKind::Lines => (&self.lines, SEGMENTS),
            CmdKind::Raster(_) => return out.push(draw),
        };
        let first = draw.start as usize;
        let end = first + draw.count as usize;
        let mut run = None;
        // The first and last blocks can straddle commands (or index
        // windows). Test their full box but draw only this command's part.
        for (i, &block) in blocks.iter().enumerate().take(end.div_ceil(step)).skip(first / step) {
            if !clip.intersects(block) {
                continue;
            }
            let start = (i * step).max(first);
            let stop = ((i + 1) * step).min(end);
            if let Some((a, b)) = run {
                if start - b < GAP * step {
                    run = Some((a, stop));
                    continue;
                }
                out.push(Draw { start: a as u32, count: (b - a) as u32, ..draw });
            }
            run = Some((start, stop));
        }
        if let Some((a, b)) = run {
            out.push(Draw { start: a as u32, count: (b - a) as u32, ..draw });
        }
    }
}

/// For each clip axis, a linear function of the quantised point and
/// a conservative reach beyond [-1, 1]. Use the shader's actual f32
/// coefficients, including its second-order projection and line quads.
pub(crate) struct Clip([[f64; 4]; 2]);

impl Clip {
    pub fn new(u: &ViewUniform, width: f32) -> Self {
        let [step, x, y, _] = u.quant.map(f64::from);
        let span = u16::MAX as f64 * step;
        let far = |x: f64| x.abs().max((x + span).abs());
        let dx = far(x - f64::from(u.quad_x[3]));
        let dy = far(y - f64::from(u.quad_y[3]));
        // Projected line quads extend along and across the segment by
        // half a width plus one antialias pixel. Leave an extra pixel.
        let pad = 3.0 + f64::from(width) * f64::from(u.px[2]).abs();
        let axis = |row: [f32; 4], quad: [f32; 4], px: f32| {
            let [a, b, c, _] = row.map(f64::from);
            let [xx, xy, yy, _] = quad.map(|v| f64::from(v).abs());
            let curve = 0.5 * (xx * dx * dx + yy * dy * dy) + xy * dx * dy;
            let extent = 1.0 + curve + 2.0 * pad / f64::from(px);
            let roundoff = 64.0 * f32::EPSILON as f64 * (extent + a.abs() * far(x) + b.abs() * far(y) + c.abs());
            [a * step, b * step, a * x + b * y + c, extent + roundoff]
        };
        Self([axis(u.row0, u.quad_x, u.px[0]), axis(u.row1, u.quad_y, u.px[1])])
    }

    fn intersects(&self, block: Bounds) -> bool {
        let [x0, y0] = block.lo.map(f64::from);
        let [x1, y1] = block.hi.map(f64::from);
        for [a, b, c, reach] in self.0 {
            let mid = a * (x0 + x1) + b * (y0 + y1) + 2.0 * c;
            let radius = a.abs() * (x1 - x0) + b.abs() * (y1 - y0);
            if mid.abs() > 2.0 * reach + radius {
                return false;
            }
        }
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use bytemuck::Zeroable;

    #[test]
    fn allow_for_rotation_stroke_reach_and_projection_curvature() {
        let mut view = ViewUniform::zeroed();
        view.quant = [1.0, 0.0, 0.0, 0.0];
        view.px = [1000.0, 1000.0, 50.0, 0.0];
        view.row0 = [0.001, -0.001, 0.0, 0.0];
        view.row1 = [0.001, 0.001, -50.0, 0.0];
        let edge = Bounds::of([[25510, 24490]].into_iter());
        // 10 pixels outside in x. Half a millimetre either side of
        // the centreline covers it at 50 pixels/mm.
        assert!(!Clip::new(&view, 0.0).intersects(edge));
        assert!(Clip::new(&view, 1.0).intersects(edge));
        view.quad_x[0] = -1e-10;
        // Curvature moves the endpoint back into clip space.
        assert!(Clip::new(&view, 0.0).intersects(edge));
        let distant = Bounds::of([[32000, 18000], [35000, 15000]].into_iter());
        assert!(!Clip::new(&view, 1.0).intersects(distant));
    }

    #[test]
    fn visible_runs_stay_within_the_command_and_bridge_short_gaps() {
        let inside = Bounds::of([[0, 0]].into_iter());
        let outside = Bounds::of([[2, 2]].into_iter());
        let clip = Clip([[1.0, 0.0, 0.0, 1.0], [0.0, 1.0, 0.0, 1.0]]);
        let mut lines = vec![outside; GAP + 5];
        for i in [0, 2, GAP + 3] {
            lines[i] = inside;
        }
        let boxes = DrawBounds { triangles: Vec::new(), lines, width: 0.1 };
        let start = 7;
        let last = ((GAP + 3) * SEGMENTS) as u32;
        let draw = Draw { tile: 3, cmd: Some(8), start, count: last + 47 - start };
        let mut parts = Vec::new();
        boxes.visible(&clip, draw, CmdKind::Lines, &mut parts);
        assert_eq!(parts.len(), 2);
        assert_eq!((parts[0].start, parts[0].count), (start, 3 * SEGMENTS as u32 - start));
        assert_eq!((parts[1].start, parts[1].count), (last, 47));
        assert!(parts.iter().all(|p| p.tile == draw.tile && p.cmd == draw.cmd));
    }
}
