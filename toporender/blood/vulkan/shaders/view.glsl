// The View block of the plates pass, `topo.ViewUniform` in Blood.
layout(std140, set = 0, binding = 0) uniform View {
    // Tile-local ground metres to clip space, y up.
    vec4 row0;
    vec4 row1;
    // Plate width and height in pixels, then pixels per paper mm.
    vec4 px;
    // The tile's own box, tile-local (min x, min y, max x, max y).
    vec4 clip;
    // Second-order terms of a projected view (xx, xy, yy) and the tile-local point they are taken about.
    vec4 quad_x;
    vec4 quad_y;
    // The vertex grid: step, then the tile-local position of step 0.
    vec4 grid;
    // Per pattern: phase at the tile's origin and repeats per metre, x then y.
    vec4 patterns[32];
    vec4 dashes[32];
} view;
