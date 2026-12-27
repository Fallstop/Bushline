# Style language

A style is a directory of YAML files merged in file-name order. Names of
palette colours, symbols, patterns and layer ids are global, so prefix them
with the family (`water_`, `road_` ...). The schema is `topo-core/src/style.rs`;
unknown keys are errors.

All lengths are **paper millimetres at the style's `scale`** (1:50,000 for
Topo50: 1 mm = 50 m on the ground; 11.811 px at 300 dpi). Symbol coordinates are x right, y **down**, origin at
the anchor.

```yaml
palette:
  water_line: "#008bca"          # colour on white paper, before relief

symbols:
  water_spring:                  # inline geometry
    parts:
      - {circle: [0, 0, 0.3], stroke: water_line, width: 0.1}
      - {d: "M -0.5 0 L 0.5 0", stroke: water_line, width: 0.1, cap: round}
      - {rect: [-0.25, -0.25, 0.5, 0.5], fill: black}
  hut:                           # or an SVG from LINZ's symbol directory
    svg: nztopo50_hut.svg
    size: 1.0                    # width the SVG view box is scaled to
    fill: black                  # replaces param(fill) / param(outline) in the SVG

patterns:
  land_sand:                     # repeats every `tile`, anchored to the ground
    tile: [1.2, 1.2]
    items:
      - {symbol: land_dot, at: [0.3, 0.3]}
      - {symbol: land_dot, at: [0.9, 0.9], angle: 0, scale: 1}

layers:
  - id: water_line
    source: topo.water_line      # database alias (see 00-base.yaml) . table
    where: type != 'drain'       # optional layer filter
    all: false                   # false: first matching rule wins; true: every match draws
    cut:                         # remove line parts (and polygon outlines, not fills) inside these shapes
      - {source: topo.landcover, where: "type = 'ice'"}                      # polygons
      - {source: product.nztopo50_carto_symbol, where: "type = 'contour_number'",
         box: {width: "0.4 + 0.85 * length(label)", height: 1.6, angle: orientation}}  # boxes round points
    within: []                   # keep only line parts inside these shapes
    join:                        # copy attributes from the nearest feature of another table
      - {source: topo.road_line, radius: 0.3, columns: [lane_count, surface], prefix: road_}
    min_length: 1.0              # lengthen shorter lines about their middle (mm)
    rules:
      - name: canal              # names appear in harness output
        when: type = 'canal'
        draw:
          - {z: 330, blend: overprint, line: {color: water_line, width: 0.3, cap: round}}
      - draw: []                 # no `when` matches everything; an empty draw hides it
```

`reach: mm` widens the area a layer fetches its features from, for labels
that run far from their point: a tile must fetch every point whose label
reaches into it.

`snap: {source: db.table, radius: 2.0, length: "<mm expression>"}` lays each
point along the nearest line of another table within `radius` mm: a stretch
`length` mm long centred on the point's foot, running left to right, for
labels along rivers. Points with no line near keep their point and draw as
point labels.

`cut` and `within` shapes come from polygons, from points (`box:` for a
rotated box, or `buffer: r` for a disc) or from lines (`buffer: r` for a band
either side; add `min_length` to match a layer drawn with one). A layer with
`within` draws nothing where no shape is in view. Joined columns are named
`<prefix><column>` and are NULL when nothing is within `radius` of the middle
of the feature.

## Draw items

Every item has `z` (paint order across the whole map, higher on top; ties
keep style order) and optional `blend`, plus exactly one of:

| Key | Applies to | Fields |
|---|---|---|
| `line` | lines, polygon outlines | `color`, `width`, `dash: [on, off, ...]`, `dash_offset`, `cap: butt|round|square`, `join: miter|round|bevel`, `offset` (parallel shift, + is left of the digitised direction) |
| `fill` | polygons | `color` **or** `pattern` |
| `marker` | points (also line midpoints, polygon centroids) | `symbol`, `scale`, `angle` (expression, clockwise degrees), `offset: [x, y]` |
| `markers` | along lines and polygon outlines | `symbol`, `placement: interval|fit|vertex|first|last|ends|center` (`fit`: one at each end, the rest evenly between, as near `interval` apart as fits), `interval`, `start` (first marker's distance, default half the interval), `rotate` (default true: symbol x axis follows the line), `offset` (perpendicular), `scale`, `smooth` (mm either side of a marker its direction is averaged over), `inward` (polygons: the symbol's depth in mm; rings turn so +y points inside, and markers shrink, to half at most, where the polygon is narrower), `narrow` (with `inward`: where the polygon is narrower than that depth, to a cut part of its outline or to halfway across to a drawn one, the outline moves this many mm outward instead and nothing shrinks), `bend` (true: the symbol's strokes are bent along the line rather than placed rigid, a symbol point (x, y) lying x mm along the line and y mm to its right; repeated every `interval` from `start`, cut off at the line's end, and round a ring stretched to a whole number of repeats; `smooth` rounds the line's corners) |
| `text` | `layout: baseline` (lines) or `layout: point` | `text`, `font`, `size` (em, mm), `color`, `fit`, `angle`, `tracking`, `rise`, `scale`, `halo` (mm round each glyph in which the text's ink is erased first), `align` (`start|centre|end` for unfitted text, rows of multi-line labels and point labels), `offset: [x, y]` (point labels: paper mm, y down, turned with the text), `chars` (true when the baseline has one segment per character); `text`/`font`/`size`/`fit`/`angle` are expressions, so quote literals: `font: "'Narrow Italic'"` |

A marker symbol drawn with `rotate: true` has its **x axis along the line**
and negative y to the line's left. A tick on the left side is
`d: "M 0 0 L 0 -0.75"`.

## Blending

The map is printed in inks (`inks:` in `00-base.yaml`), each on its own
plate. Every colour is treated as a tint of the ink nearest it in hue.

- `normal` (default) knocks out whatever is underneath on every plate: road
  fills, the sea tint.
- `overprint` prints over what is there. On its own plate the heavier
  coverage wins (a blue line over the blue sea tint is just blue); different
  plates multiply (a contour over forest darkens). Anything overprinted is
  also darkened by the relief.
- `erase` removes the mark's own ink from its plate and leaves the other
  plates alone. A black disc drawn with `erase` clears fences and casings
  beneath a symbol while contours and tints carry through.

Solid black gives the same result whether it overprints or knocks out; use
`overprint` where order does not matter, because overprinted marks batch
into far fewer GPU draw calls.

The relief raster sits at z 190. Tints that should be relief shaded go below
it; knock-outs that should not be shaded (sea, lakes) go above it.

## z bands

As calibrated against the rasters:

| z | Contents |
|---|---|
| 0–189 | Land tints and area patterns (shaded by relief) |
| 190 | Relief |
| 191–199 | Sea and lake tints, orchard marks (not shaded) |
| 200–299 | Contours and relief features |
| 300–399 | Water linework and water features |
| 400–499 | Fences, pipelines, land-use outlines, buildings (all under roads) |
| 500–599 | Runways, tracks, railways, bridges, road casings, road fills, highways |
| 600–699 | Power and telephone lines (over roads) |
| 700–799 | Point symbols, highway shields |
| 800–899 | Grid |
| 900–999 | Text |

## Expressions

SQL-like: `= != < <= > >=`, `and or not`, `is [not] null`, `[not] in (...)`,
`+ - * / %`, `length(text)`, `contains(text, part)`, `if(cond, a, b)`. Strings use single quotes;
double quotes name a column. Comparing with NULL is never true, and `not` of such a
comparison is not true either, so test `status is null` explicitly. An unknown column is an
error.
