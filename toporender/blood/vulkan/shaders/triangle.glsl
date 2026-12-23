// A corner of the triangle round every point within `reach` of the box from `low` to `high`: isosceles, its foot along the
// box and its other sides touching the circle of `reach` round the box's far corners. `t` is the tangent of half a base
// angle, near enough the one of least area: 60 degrees round a dot, flatter as the box grows.
vec2 triangle_corner(int corner, vec2 low, vec2 high, float reach) {
    float middle = (high.x - low.x) * 0.5;
    float tall = high.y - low.y;
    float t = min((reach + 0.5 * tall) / (1.7320508 * reach + middle), 0.75);
    float slope = 2.0 * t / (1.0 - t * t);
    float base = middle + reach / t + tall / slope;
    vec2 at = vec2((low.x + high.x) * 0.5, base * slope - reach);
    if (corner < 2) at = vec2(at.x + (corner == 0 ? -base : base), -reach);
    // The apex goes to the side the box reaches out to, where the triangle narrows.
    at.y = high.y > -low.y ? at.y + low.y : high.y - at.y;
    return at;
}
