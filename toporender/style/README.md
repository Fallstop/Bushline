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

## What print hides

The Android app draws the watch's map at 4, 8 and 16 m per pixel from Topo50
packs (`../blood/watch`), and needs a few facts that the printed map does not
show. The Topo50 style says them in ways that leave the print as it was: widths
that differ by less than 0.0004 mm, overprinted marks in a colour with alpha 0,
and two patterns whose dots are listed last to first. A pack that says them is
*told*. The watch relies on what follows, and
`../crates/topo-pack/tests/told.rs` holds it: change the two together, or not at
all. The watch knows what does print by its z, colour, dashes and width in
`topo50/`. `../crates/topo-pack/tests/marks.rs` holds those, and
`../blood/watch/kinds.blood` has to follow a change to any of them.

**Whether a pack is told.** The pattern with a tile of 2.5191 mm is twice in the
style block, and in one of them the first item lies further down than the last.
Patterns and symbols have no names in a pack, and their numbers move when the
style changes, so know them by their size and items.

**Contours** are solid, overprinted lines at z 200. The width says what the
elevation is a multiple of:

| Width, mm | Multiple of | and not of |
|---|---|---|
| 0.2603 | 1000 m | |
| 0.2602 | 500 m | 1000 m |
| 0.2601 | 200 m | 1000 m |
| 0.26 | 100 m | 200 or 500 m |
| 0.1301 | 40 m | 200 m |
| 0.13 | 20 m | 40 or 100 m |
| 0.1299 | none of these | |

So each 40 m is 0.1301, 0.2601 and 0.2603, and each 500 m 0.2602 and 0.2603.
The colour says where a contour is: `ink_orange` on land, `ink_blue` on ice, and
`unseen` (`#ffffff00`) under a contour number, on land or ice, where print leaves
a gap. The parts meet end to end. A depression contour has its ticks as markers,
and is a line like the others. Supplementary contours, between those of 20 m, are
dashed on land, and have no unseen part under numbers.

**Roads, tracks and railways** stop in print at bridges, under railway bridges and
in tunnels. Overprinted lines of 0.1 mm at z 502 show what is left out there, and
the whole of what prints as dots or is easier told whole:

| Colour | Dashes, mm | What it is | Where |
|---|---|---|---|
| `unseen_highway` (`#ea630000`) | | highway | where print stops |
| `unseen_orange` (`#f1910000`) | | other sealed road | where print stops |
| `unseen` (`#ffffff00`) | | road that is not sealed | where print stops |
| `unseen_black` (`#00000000`) | 2.5, 0.5 | track for vehicles | where print stops |
| `unseen_black` | 1, 0.5 | foot track | where print stops |
| `unseen_black` | 1, 0.5 | connector, which prints as small dots | all the way |
| `unseen_black` | 0.5, 0.5 | route, which prints as dots | all the way |
| `unseen_black` | 4, 1 | railway, but for sidings, trams and cable cars | all the way |

The parts meet end to end, and dashes count from the start of the whole line, as
in print. There is one line for a road or track in each bridge or tunnel, so two
lie on each other where a bridge crosses a tunnel, and a road of two or more
lanes may have its print on a bridge too. The lines do not say whether they are
on a bridge or in a tunnel. A closed route prints dashes of 0.2751 mm, and any
other closed track 0.275 mm.

**Cuttings** are lines of 0.0901 mm at z 250, cliffs of 0.09 mm and slips of
0.1 mm.

**Seas, lakes and wide rivers** are fills at z 195 and 196, and lakes and rivers
have a shore of 0.26 mm at z 310. Fills of the same colour at z 194 are what print
adds from other tables: an older sea, and rapids and waterfalls, whose outlines
are 0.2 and 0.2601 mm. In places those cover beaches and islands.

**Rivers and streams** are lines at z 330: 0.2602 mm if the name has "River" in
it, 0.2601 with any other name and 0.26 with none.

**Permanent snow and ice** is a fill at z 153 in `unseen_ice` (`#00ffff00`).

**Scree and moraine** have the dots of shingle at z 197, but the patterns with
tiles of 1.9182 and 2.5191 mm are those listed last to first. Shingle has them in
order, and sand has the first in order and not the second.

Widths are stored as `f32`, so compare them to within 0.00005 mm. Marks with
alpha 0 are in level 0 only.

## Expressions

SQL-like: `= != < <= > >=`, `and or not`, `is [not] null`, `[not] in (...)`,
`+ - * / %`, `length(text)`, `contains(text, part)`, `if(cond, a, b)`. Strings use single quotes;
double quotes name a column. Comparing with NULL is never true, and `not` of such a
comparison is not true either, so test `status is null` explicitly. An unknown column is an
error.
