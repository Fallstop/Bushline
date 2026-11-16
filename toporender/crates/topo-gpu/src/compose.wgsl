// Coloured inks add reciprocal-reflectance densities; neutral inks and relief multiply.

@group(0) @binding(0) var plates_a: texture_2d<f32>;
@group(0) @binding(1) var plates_b: texture_2d<f32>;
// 256 x 6: RGB is the ramp; alpha selects density mixing instead of multiplication.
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

fn ramp(plate: i32, cov: f32) -> vec4f {
    // One filtered lookup: texel centres are the 256 coverage levels, rows the plates.
    let uv = vec2f((clamp(cov, 0.0, 1.0) * 255.0 + 0.5) / 256.0, (f32(plate) + 0.5) / 6.0);
    return textureSampleLevel(ramps, ramp_smp, uv, 0.0);
}

@fragment
fn fs(in: Out) -> @location(0) vec4f {
    return vec4f(colour(in.uv), 1.0);
}

// Premultiplied, transparent where no tile is drawn: for layering under other maps.
@fragment
fn fs_alpha(in: Out) -> @location(0) vec4f {
    let pa = textureSampleLevel(plates_a, ramp_smp, in.uv, 0.0);
    let pb = textureSampleLevel(plates_b, ramp_smp, in.uv, 0.0);
    // Bare paper, no ink on any plate, is left transparent as well, so the
    // map's own background shows there: offshore, coarse tiles carry no sea
    // tint, and the page paints the sea colour beneath. Land always carries
    // relief ink. Two levels of ink make a pixel opaque, so edges stay smooth.
    let ink = max(max(max(pa.r, pa.g), pa.b), max(max(pb.r, pb.g), pb.b));
    let a = pa.a * clamp(ink * 127.5, 0.0, 1.0);
    return vec4f(colour(in.uv) * a, a);
}

fn colour(uv: vec2f) -> vec3f {
    // The plates may be smaller than the output (reduced resolution while the
    // map is moving); filtering is exact when they are the same size.
    let a = textureSampleLevel(plates_a, ramp_smp, uv, 0.0).rgb;
    let b = textureSampleLevel(plates_b, ramp_smp, uv, 0.0).rgb;
    // No local arrays: strict GLSL ES compilers reject the precision-less
    // float[6] naga writes for one.
    var product = vec3f(1.0);
    var density = vec3f(0.0);
    for (var p = 0; p < 6; p++) {
        var cov: f32;
        if p < 3 {
            cov = a[p];
        } else {
            cov = b[p - 3];
        }
        let ink = ramp(p, cov);
        if ink.a > 0.5 {
            density += 1.0 / max(ink.rgb, vec3f(1e-10)) - 1.0;
        } else {
            product *= ink.rgb;
        }
    }
    return product / (1.0 + density);
}
