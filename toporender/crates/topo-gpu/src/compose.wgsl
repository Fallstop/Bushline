// Composition pass: plate coverages -> colour. Plates multiply.

@group(0) @binding(0) var plates_a: texture_2d<f32>;
@group(0) @binding(1) var plates_b: texture_2d<f32>;
// 256 x 6: colour of each plate at each coverage.
@group(0) @binding(2) var ramps: texture_2d<f32>;
@group(0) @binding(3) var ramp_smp: sampler;

struct Out {
    @builtin(position) pos: vec4f,
    @location(0) uv: vec2f,
}

@vertex
fn vs(@builtin(vertex_index) vi: u32) -> Out {
    // One oversized triangle covering the viewport.
    let p = vec2f(f32((vi << 1u) & 2u), f32(vi & 2u));
    var out: Out;
    out.pos = vec4f(p * 2.0 - 1.0, 0.0, 1.0);
    out.uv = vec2f(p.x, 1.0 - p.y);
    return out;
}

fn ramp(plate: i32, cov: f32) -> vec3f {
    // One filtered lookup: texel centres are the 256 coverage levels, rows the plates.
    let uv = vec2f((clamp(cov, 0.0, 1.0) * 255.0 + 0.5) / 256.0, (f32(plate) + 0.5) / 6.0);
    return textureSampleLevel(ramps, ramp_smp, uv, 0.0).rgb;
}

@fragment
fn fs(in: Out) -> @location(0) vec4f {
    // The plates may be smaller than the output (reduced resolution while the
    // map is moving); filtering is exact when they are the same size.
    let a = textureSampleLevel(plates_a, ramp_smp, in.uv, 0.0).rgb;
    let b = textureSampleLevel(plates_b, ramp_smp, in.uv, 0.0).rgb;
    var c = ramp(0, a.r) * ramp(1, a.g) * ramp(2, a.b);
    c *= ramp(3, b.r) * ramp(4, b.g) * ramp(5, b.b);
    return vec4f(c, 1.0);
}
