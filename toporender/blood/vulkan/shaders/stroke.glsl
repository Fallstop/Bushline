// Anti-aliased coverage by a stroke whose middle is `far` away, in pixels.
float stroke_alpha(float half_width, float far) {
    // A line thinner than a pixel can cover at most its own width of it.
    return min(clamp(half_width - far + 0.5, 0.0, 1.0), clamp(half_width * 2.0, 0.0, 1.0));
}
