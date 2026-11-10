// Composition pass: plate coverages -> colour. Plates multiply.

@group(0) @binding(0) var plates_a: texture_2d<f32>;
@group(0) @binding(1) var plates_b: texture_2d<f32>;
// 256 x 6: colour of each plate at each coverage.
@group(0) @binding(2) var ramps: texture_2d<f32>;

@vertex
fn vs(@builtin(vertex_index) vi: u32) -> @builtin(position) vec4f {
    // One oversized triangle covering the viewport.
    let p = vec2f(f32((vi << 1u) & 2u), f32(vi & 2u));
    return vec4f(p * 2.0 - 1.0, 0.0, 1.0);
}

fn ramp(plate: i32, cov: f32) -> vec3f {
    // Interpolate between ramp entries so anti-aliased coverage stays smooth.
    let x = clamp(cov, 0.0, 1.0) * 255.0;
    let x0 = i32(floor(x));
    let x1 = min(x0 + 1, 255);
    return mix(textureLoad(ramps, vec2i(x0, plate), 0).rgb, textureLoad(ramps, vec2i(x1, plate), 0).rgb, x - f32(x0));
}

@fragment
fn fs(@builtin(position) pos: vec4f) -> @location(0) vec4f {
    let at = vec2i(pos.xy);
    let a = textureLoad(plates_a, at, 0).rgb;
    let b = textureLoad(plates_b, at, 0).rgb;
    var c = ramp(0, a.r) * ramp(1, a.g) * ramp(2, a.b);
    c *= ramp(3, b.r) * ramp(4, b.g) * ramp(5, b.b);
    return vec4f(c, 1.0);
}
