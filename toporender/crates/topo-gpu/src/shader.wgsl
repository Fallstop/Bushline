// Plates pass: marks write ink coverage into two targets (plates 0-2 and 3-5).
// Output is premultiplied by anti-aliasing coverage, so the same fragment
// output serves both blend states: MAX for overprint, source-over for knock-out.

struct View {
    // Tile-local ground coordinates -> clip space.
    row0: vec4f,
    row1: vec4f,
    // viewport width, height (px), pixels per paper mm, unused.
    px: vec4f,
    // The tile's own box in tile-local coordinates (min x, min y, max x, max y).
    // Fragments outside it are dropped, so each pixel belongs to one tile and
    // a tile can never paint over a neighbour's finished marks.
    clip: vec4f,
    // Second-order terms of a projected view, per output axis: (xx, xy, yy)
    // and the tile-local point they are taken about. Zero for a flat view.
    quad_x: vec4f,
    quad_y: vec4f,
    // The vertex grid: step, then the tile-local position of step 0.
    quant: vec4f,
    // Per pattern: phase at the tile origin and repeats per metre, x then y.
    patterns: array<vec4f, 32>,
    dashes: array<vec4f, 32>,
}
@group(0) @binding(0) var<uniform> view: View;

struct Plates {
    @location(0) a: vec4f,
    @location(1) b: vec4f,
}

fn plates(ink: u32, alpha: f32) -> Plates {
    let cov = f32(ink & 0xffu) / 255.0 * alpha;
    let plate = (ink >> 8u) & 0xffu;
    var out: Plates;
    out.a = vec4f(f32(plate == 0u), f32(plate == 1u), f32(plate == 2u), 0.0) * cov + vec4f(0.0, 0.0, 0.0, alpha);
    out.b = vec4f(f32(plate == 3u), f32(plate == 4u), f32(plate == 5u), 0.0) * cov + vec4f(0.0, 0.0, 0.0, alpha);
    return out;
}

// For the erase blend (per-channel MIN): everything stays except the mark's own plate.
fn erase(ink: u32, alpha: f32) -> Plates {
    let p = plates((ink & 0xff00u) | 255u, alpha);
    var out: Plates;
    out.a = vec4f(1.0 - p.a.rgb, 1.0);
    out.b = vec4f(1.0 - p.b.rgb, 1.0);
    return out;
}

fn outside(local: vec2f) -> bool {
    return any(local < view.clip.xy) || any(local >= view.clip.zw);
}

// A position packed as two u16 grid steps, x in the low half.
fn dequant(q: u32) -> vec2f {
    return vec2f(f32(q & 0xffffu), f32(q >> 16u)) * view.quant.x + view.quant.yz;
}

fn to_clip(p: vec2f) -> vec2f {
    let d = p - vec2f(view.quad_x.w, view.quad_y.w);
    let dd = vec3f(d.x * d.x, 2.0 * d.x * d.y, d.y * d.y);
    let curve = 0.5 * vec2f(dot(view.quad_x.xyz, dd), dot(view.quad_y.xyz, dd));
    return vec2f(dot(view.row0.xy, p) + view.row0.z, dot(view.row1.xy, p) + view.row1.z) + curve;
}

// ---- triangles -------------------------------------------------------------

struct TriOut {
    @builtin(position) pos: vec4f,
    @location(0) uv: vec2f,
    @location(1) @interpolate(flat) ink: u32,
    @location(2) local: vec2f,
}

@vertex
// The vertex is (position, ink).
fn tri_vs(@location(0) v: vec2u) -> TriOut {
    let pos = dequant(v.x);
    let ink = v.y;
    var out: TriOut;
    out.pos = vec4f(to_clip(pos), 0.0, 1.0);
    let pattern = view.patterns[min(max(ink >> 16u, 1u) - 1u, 31u)];
    out.uv = pattern.xy + pos * pattern.zw;
    out.ink = ink;
    out.local = pos;
    return out;
}

// Pattern tiles: layer 2i holds plates 0-2 of pattern i, layer 2i+1 plates 3-5,
// both premultiplied, with the marks' coverage in alpha.
@group(1) @binding(0) var pattern_tex: texture_2d_array<f32>;
@group(1) @binding(1) var pattern_smp: sampler;

// Solid fills, symbols and glyphs: no texture work at all.
@fragment
fn tri_fs(in: TriOut) -> Plates {
    if (outside(in.local)) {
        discard;
    }
    return plates(in.ink, 1.0);
}

// Pattern fills: the baked tile already holds premultiplied plate coverage.
@fragment
fn pattern_fs(in: TriOut) -> Plates {
    let layer = i32(max(in.ink >> 16u, 1u) - 1u) * 2;
    var out: Plates;
    out.a = textureSample(pattern_tex, pattern_smp, in.uv, layer);
    out.b = textureSample(pattern_tex, pattern_smp, in.uv, layer + 1);
    if (outside(in.local)) {
        discard;
    }
    return out;
}

@fragment
fn tri_erase_fs(in: TriOut) -> Plates {
    if (outside(in.local)) {
        discard;
    }
    return erase(in.ink, 1.0);
}

// ---- line segments ---------------------------------------------------------

struct LineOut {
    @builtin(position) pos: vec4f,
    // Pixels along the segment from p0, and across it.
    @location(0) along: f32,
    @location(1) across: f32,
    // Segment length px, half width px, distance at p0 in mm, dash index.
    @location(2) @interpolate(flat) seg: vec4f,
    @location(3) @interpolate(flat) ink: u32,
    @location(4) @interpolate(flat) caps: u32,
    @location(5) local: vec2f,
}

@vertex
// The instance is (p0, p1, distance at p0, width) and the style.
fn line_vs(@builtin(vertex_index) vi: u32, @location(0) seg: vec4u, @location(1) style: u32) -> LineOut {
    let p0 = dequant(seg.x);
    let p1 = dequant(seg.y);
    let params = vec2f(bitcast<f32>(seg.z), bitcast<f32>(seg.w));
    let half_vp = view.px.xy * 0.5;
    let clip0 = to_clip(p0);
    let s0 = clip0 * half_vp;
    let s1 = to_clip(p1) * half_vp;
    let d = s1 - s0;
    let len = length(d);
    let dir = select(vec2f(1.0, 0.0), d / len, len > 1e-6);
    let nrm = vec2f(-dir.y, dir.x);
    let half_w = params.y * view.px.z * 0.5;
    // One pixel of margin for the anti-aliased edge.
    let reach = half_w + 1.0;
    let u = f32(vi & 1u);
    let v = f32(vi >> 1u) * 2.0 - 1.0;
    let along = mix(-reach, len + reach, u);
    let p = s0 + dir * along + nrm * v * reach;
    var out: LineOut;
    out.pos = vec4f(p / half_vp, 0.0, 1.0);
    // Back to tile-local coordinates, from p0 through the inverse of the
    // linear part: the curvature is negligible across a stroke's width.
    let q = out.pos.xy - clip0;
    let det = view.row0.x * view.row1.y - view.row0.y * view.row1.x;
    out.local = p0 + vec2f(view.row1.y * q.x - view.row0.y * q.y, view.row0.x * q.y - view.row1.x * q.x) / det;
    out.along = along;
    out.across = v * reach;
    out.seg = vec4f(len, half_w, params.x, f32(i32(style >> 18u)) - 1.0);
    out.ink = style & 0xffffu;
    out.caps = (style >> 16u) & 3u;
    return out;
}

// Anti-aliased coverage of the fragment by the stroke, dashes included.
fn line_alpha(in: LineOut) -> f32 {
    let len = in.seg.x;
    let half_w = in.seg.y;
    // Capsule distance gives round joins and caps; butt ends are cut square.
    let ax = in.along - clamp(in.along, 0.0, len);
    var dist = length(vec2f(ax, in.across));
    var cut = 1.0;
    if ((in.caps & 1u) != 0u && in.along < 0.5) {
        dist = abs(in.across);
        cut = clamp(in.along + 0.5, 0.0, 1.0);
    }
    if ((in.caps & 2u) != 0u && in.along > len - 0.5) {
        dist = abs(in.across);
        cut = min(cut, clamp(len - in.along + 0.5, 0.0, 1.0));
    }
    // A line thinner than a pixel can cover at most its own width of it.
    var alpha = min(clamp(half_w - dist + 0.5, 0.0, 1.0), clamp(half_w * 2.0, 0.0, 1.0)) * cut;
    if (in.seg.w >= 0.0) {
        let dash = view.dashes[u32(in.seg.w)];
        let period = dash.x + dash.y + dash.z + dash.w;
        let ppm = view.px.z;
        let s = in.seg.z + in.along / ppm;
        let m = s - floor(s / period) * period;
        // Signed distance (mm) into the nearest "on" interval of the two.
        let d1 = min(m, dash.x - m);
        let m2 = m - (dash.x + dash.y);
        let d2 = min(m2, dash.z - m2);
        let wrap = min(m - period, dash.x - (m - period));
        let inside = max(max(d1, d2), wrap);
        alpha *= clamp(inside * ppm + 0.5, 0.0, 1.0);
    }
    return alpha;
}

@fragment
fn line_fs(in: LineOut) -> Plates {
    let alpha = line_alpha(in);
    if (alpha <= 0.0 || outside(in.local)) {
        discard;
    }
    return plates(in.ink, alpha);
}

@fragment
fn line_erase_fs(in: LineOut) -> Plates {
    let alpha = line_alpha(in);
    if (alpha <= 0.0 || outside(in.local)) {
        discard;
    }
    return erase(in.ink, alpha);
}

// ---- relief raster ---------------------------------------------------------

@group(2) @binding(0) var tint_tex: texture_2d<f32>;
@group(2) @binding(1) var tint_smp: sampler;

struct TintOut {
    @builtin(position) pos: vec4f,
    @location(0) uv: vec2f,
    @location(1) @interpolate(flat) ink: u32,
    @location(2) local: vec2f,
}

@vertex
fn tint_vs(@location(0) pos: vec2f, @location(1) uv: vec2f, @location(2) ink: u32) -> TintOut {
    var out: TintOut;
    out.pos = vec4f(to_clip(pos), 0.0, 1.0);
    out.uv = uv;
    out.ink = ink;
    out.local = pos;
    return out;
}

// The paper under a tile: no ink. Alpha on the first target marks where the
// tile is drawn; alpha on the second marks where any mark is printed, white
// knock-outs included, and stays clear here.
@fragment
fn paper_fs(in: TintOut) -> Plates {
    if (outside(in.local)) {
        discard;
    }
    var out = plates(0u, 1.0);
    out.b.a = 0.0;
    return out;
}

@fragment
fn tint_fs(in: TintOut) -> Plates {
    // Samples store paper brightness; ink coverage is what is missing from white.
    let cov = 1.0 - textureSample(tint_tex, tint_smp, in.uv).r;
    if (outside(in.local)) {
        discard;
    }
    return plates((in.ink & 0xff00u) | 255u, cov);
}
