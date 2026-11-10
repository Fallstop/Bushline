# Review ledger

Reviews are by a separate agent that does not edit; the author judges each
finding. Numbers follow the reviewer's report.

## Round 1: engine, 2026-11-10 (Opus 5.5, high)

Scope: all crates and shaders at commit 30913ca. The reviewer reproduced
findings 1–3, 6, 11 and 12 by running probes.

| # | Finding | Decision |
|---|---|---|
| 1 | Pack decoding never validated indices, raster sizes, plates or numbers; renderers then panicked or looped | Fixed: `topo-pack/src/check.rs` validates every decoded style and tile block |
| 2 | Decompression had no output cap | Fixed: 64 MB per block |
| 3 | `Grid::cover` could enumerate ~10^13 tiles from a tiny `tile_size` or huge view | Fixed: `tile_size` must be at least 1 m; `cover` returns `None` above 4,096 tiles |
| 4 | Tile byte ranges were sliced without bounds checks | Fixed: `Header::slice` |
| 5 | One corrupt tile stopped the whole map drawing | Fixed: failed tiles are remembered and left blank |
| 6 | `offset_line`: spikes at repeated vertices, hairpins collapsing inwards, rings offset as open lines | Fixed, with a test |
| 7 | Anti-aliased overprint and erase differ between CPU and GPU; docs overstated the match | Accepted as a limit, documented. The GPU's fixed-function MAX blend is what lets marks batch; the README now says about 1%, not 0.5% |
| 8 | Android: surface outlived its window; lost frames never redrawn | Fixed: surface dropped on suspend; lost, outdated and timed-out frames request a redraw |
| 9 | No level of detail; cache limit ineffective with many tiles in view; linear entry lookup | Partly fixed: at most 30 tiles drawn, zoom-out limited to match, eviction keeps visible tiles plus 8, entries in a map. A real overview level is still to do |
| 10 | A ring cut at its start vertex came out as two runs with caps | Fixed, with a test |
| 11 | Text overhanging a baseline whose last segment has no length fell back to the start; multi-line labels with one point pair lost their later rows | Fixed |
| 12 | `not` was two-valued while comparisons with NULL were false; quoted keywords; case; no quote escape | Fixed: NULL propagates through `not` and comparisons; double-quoted names are always columns; `IF`/`LENGTH` any case; `''` escapes. Tested |
| 13 | A raster command did not flush pending overprints (latent) | Fixed for non-overprint rasters |
| 14 | Dash edge cases: more than four entries, odd counts, more than 32 patterns, zero period | Fixed: styles and packs accept only 2 or 4 non-negative lengths with some length; beyond 32 patterns a line is solid |
| 15 | GPU strokes always round-joined | Documented in the README |
| 16 | `placement: fit` with no interval tried to place 10^8 markers | Fixed: no interval, no markers |
| 17 | One label with a NULL or unknown font failed the whole scene | Fixed: that label is skipped |
| 18 | Zoom past the limits panned; a pinch factor of zero or less poisoned the centre | Fixed |
| 19 | sRGB-only surfaces failed validation | Fixed: non-sRGB view format declared |
| 20 | Erase in white cleared plate 0; erase pattern fills differed between renderers | Fixed: white erases nothing; erase pattern fills are rejected at style load |
| 21 | Chatham longitudes came back above 180; EWKB SRID not skipped | Fixed (Chatham sheets still untested: none are in the raster set) |
| 22 | Coordinate deltas could overflow | Fixed: wrapping add |
| 23 | Overlapping `within` masks keep a line twice | Not fixed: harmless for overprinted lines, and no style overlaps `within` masks today. Revisit if markers are drawn `within` overlapping shapes |

Docs: the missing `header_len` now exists (the header starts with its own
length); the mitre and marker-angle comments are corrected.

Tests added: line offsetting, ring runs, NULL semantics and precedence, pack
round trip, and a truncation and corruption sweep over tile and style blocks.
Still untested: `mesh::build`, the effect of `compact` on rendering, text
layout, ink ramp collisions.
