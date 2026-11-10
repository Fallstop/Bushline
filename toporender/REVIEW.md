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

## Round 2: re-check of the fixes, 2026-11-10 (Opus 5.5, high)

Scope: commit e44904d. The reviewer confirmed round-1 findings 2–4, 6, 11,
13, 14, 16–19, 21 and 22 fixed, agreed that 7, 15 and 23 are limits, and
reproduced new findings 1–3 and 5 by running probes.

| # | Finding | Decision |
|---|---|---|
| 1 | High: a 0x0 tint raster passed validation and panicked wgpu; raster, pattern and buffer sizes could exceed GPU limits | Fixed: rasters must be 1 to 2,048 samples a side; at most 64 patterns; tested |
| 2 | Medium: sizes were checked as finite but unbounded, so a 1 kB pack could tessellate to gigabytes; a block of empty lines grew 23x | Fixed: stroke widths, halos, glyph sizes, symbol extents and marker scales are bounded to printable values, and each tile has a point budget and a symbol-vertex budget; tested |
| 3 | Medium (introduced in e44904d): joining a ring's runs through its start vertex shifted the dash phase, and a joined run of full length was mistaken for the whole ring | Fixed: runs are joined only for undashed strokes (a dash pattern restarts at that vertex anyway), and a run says explicitly whether it is a whole ring; tested |
| 4 | Medium: at the zoom-out limit a squarish view could touch 36 tiles, more than the 30 allowed, and the map went blank | Fixed: the limit is solved from the view's shape and applied on every draw; the tile list is truncated, never cleared |
| 5 | Low: `and` / `or` were still two-valued under `not` | Fixed: three-valued throughout; tested |
| 6 | Low: cache eviction kept every tile tied at the cut-off frame | Fixed: exactly 8 spare tiles survive |
| 7 | Low: a lost surface was only reconfigured | Fixed: recreated from the window |
| 8 | Low: halo passes and erase markers in white still erased on the GPU | Fixed: the skip is in the mesh emitter |
| 9 | Low: hovering the pointer counted as motion and dropped the resolution | Fixed |
| 10 | Low: a header over 4 GiB truncated silently | Fixed: an error |

Round-1 finding 9 stays partly fixed: there is still one level of detail.

## Round 3: re-check of round 2's fixes, 2026-11-10 (Opus 5.5, high)

Scope: commit 88f44e3. The reviewer confirmed round-2 findings 3, 5, 6 and
8–10 fixed, and reproduced A–D by running probes and a crafted pack.

| # | Finding | Decision |
|---|---|---|
| A | High: glyph size had no lower bound and halos were costed flat, so a few hundred bytes of pack became an 812 MB buffer and panicked the GPU | Fixed structurally, as the reviewer suggested: `topo-gpu/src/sink.rs` stops any single tessellation at 200,000 vertices and `mesh::build` fails a tile past 3 M vertices, 12 M indices or 3 M line segments. A failed tile is left blank. Glyphs must also be at least 0.2 mm with a halo of at most 5 mm, and a halo is never wider than the em. The reviewer's crafted pack is now refused |
| B | Medium: pattern items had no budget | Fixed: at most 512 marks per pattern; a pattern too large to mesh is left blank |
| C | Medium: the symbol and point budgets were not upper bounds on tessellation (curves, round joins, self-crossing fills) | Fixed by the same caps: the bound is enforced where vertices are made, not predicted. Tested with a self-crossing comb, which now fails in under two seconds |
| D | Medium: the zoom-out limit still let a view touch more than 30 tiles, leaving a blank strip | Fixed: the limit solves `(a + 2)(b + 2) = 30` |
| E | Low: a lost surface was recreated while the old one was alive | Fixed: the old surface is dropped first and a failure is logged |

Tests added: draw-command batching and ordering in `mesh::build`, and the
geometry cap.

## Round 4: re-check of round 3's fix, 2026-11-10 (Opus 5.5, high)

Scope: commits cc3ab6c and 2278c17. The reviewer confirmed round-3 findings D
and E fixed, and reproduced new findings 1–4 and 7 by running probes and
crafted packs.

| # | Finding | Decision |
|---|---|---|
| 1 | High: a font file in a pack could make glyph outlining take exponential time and memory (nested composites) | Fixed structurally: packs no longer carry font files. The scene builder outlines the glyphs it draws from the local, trusted fonts; the pack stores those outlines, validated like any other path. Nothing downstream of a pack parses a font, and `topo-gpu` no longer depends on a font parser |
| 2 | High: tessellated shapes that were cached but never drawn were not counted against any cap | Fixed: every vertex the tessellation sink produces counts toward a per-build total; once a limit trips nothing more is tessellated; markers with no instances are skipped before tessellating |
| 3 | Medium: tessellation time grows faster than linearly below the size caps, on the render thread | Mitigated: polygons over 60,000 points fail the tile, and a build is abandoned after 5 s (checked between marks). Not done: meshing on a worker thread, so a slow tile still stalls drawing until the limit. Recorded in the README |
| 4 | Medium (introduced in 2278c17): one real BP25 tile went blank because a 0.11 mm label failed the new minimum glyph size | Fixed: type below the minimum is dropped when a tile is decoded, not treated as an error. Verified on that tile |
| 5 | Medium: caps were per mesh while the renderer holds many (64 patterns, 38 tiles) | Fixed: one vertex-and-index budget across all pattern meshes, and a 512 MB budget across uploaded tiles; a tile that would exceed it is left blank |
| 6 | Low: black overprinted instead of knocked out differs slightly at anti-aliased edges; the rule hard-codes #000000 | Accepted: the difference is within the documented CPU/GPU edge difference, print mode has no anti-aliased edges, and revealing colour under an erase is the intent |
| 7 | Low: the zoom bound failed for packs with tiles under about 25 m | Fixed: tiles must be at least 100 m |
| 8 | Low (introduced in 2278c17): the GPU capped a halo at one em and the CPU did not | Fixed: both cap it |

## Round 5: re-check of round 4's fixes, 2026-11-10 (Opus 5.5, high)

Scope: commit 51da60f. The reviewer confirmed the real-data path (the glyph
outlines in a pack are complete and exact; pack and direct GPU renders differ
by 0.31% of pixels) and round-4 findings 2, 4, 7 and 8 fixed, and reproduced
new findings 1–3 by timing crafted scenes and blocks.

| # | Finding | Decision |
|---|---|---|
| 1 | High: the time limit was only read between marks, and symbol parts and glyph outlines escaped the fill point limit, so one build ran for 121 s | Fixed: the tessellation sink reads the clock every 256 vertices and stops the build, whatever is being tessellated. Tested: the crossing comb with a 50 ms limit stops within half a second |
| 2 | High: pattern baking ran up to 64 builds, each with its own time limit | Fixed: one limit across the whole set, and nothing more is built once the set's budget is spent |
| 3 | Medium: counts were checked after decoding, so an 8 MB style block decoded to 451 MB | Fixed: every list length is charged at its decoded size against a memory budget as it is read (32 MB for a style, 128 MB for a tile, 32 MB for the index). Tested |
| 4 | Low: a tile over the cache budget was failed for good, judged after upload and before spare tiles were evicted | Fixed: judged before upload; spare tiles are evicted first; a tile that only fails beside what is on screen is retried when the view covers different tiles |
| 5 | Low: the format changed without a version bump | Fixed: version 2; older packs are refused by number |

Housekeeping: `mesh.rs` tests and the tile codec moved to their own files to
stay under the length limit.

## Off-thread tile loading, 2026-11-10 (not reviewed)

Follow-up to round 4 finding 3, written by a delegated agent and merged by
the lead without a separate review. Native viewers decode and mesh tiles on
two worker threads with at most two requests outstanding; stale results are
discarded; `draw` stays true until requests drain. The browser still loads on
the render thread, one tile per frame.

Measured on the desktop (RTX 3090, BP25, 800x600, benchmark flight): the
worst frame in a batch where tiles loaded fell from 42.5 ms to 3.4 ms. Tests
cover stale results, eviction, remembered failures, crowding, and an optional
flight over a real pack (`TOPO_TEST_PACK=<absolute path> cargo test --release
-p topo-view real_pack_two_flights -- --ignored`) whose pixels must equal
loading the same tiles synchronously. No phone measurement yet.

## Multi-sheet packs, 2026-11-10 (implementation self-review)

No independent reviewer was started: this task explicitly prohibited subagents.

| Finding | Resolution |
|---|---|
| A union bounding-box scan includes holes and can exceed the viewer's 4,096-tile cover limit even for two distant sheets | Enumerate each sheet separately, filter positive-area intersections and deduplicate; synthetic gap, overlap, duplicate and distant-sheet tests |
| BP26 is locally named BP26ptBP27 and its extent is shifted east | Prefer an exact raster, then accept a combined part-sheet name; document that codes do not guarantee a rectangular block |
| Relief selected by sheet name stops at sheet edges | Index TIFF extents, mosaic intersecting sources on a world-aligned grid, use a four-entry decoded LRU per session; synthetic TIFF and cache-eviction tests |
| A GPU window crossing a sheet edge failed while reading the LINZ reference after writing the output images | Skip the LINZ comparison when the window extends beyond that raster |
| Tile-grid area overstates requested coverage and overlapping sheets double-count | Compute the exact rectangle-union area for land-and-sea kB/km2 |

The relief cache is bounded; the existing pack builder still retains all tile
scenes and encoded blocks in memory. A nationwide build needs a staged or
streaming writer/overview pipeline before its memory use can be considered
bounded. The pack format and viewer/GPU code are unchanged.

Validation: `cargo fmt --check`, `cargo clippy --workspace --release
--all-targets -- -D warnings`, and `cargo test --workspace --release` passed,
including six CLI/coverage/relief tests. The existing optional real-pack flight
test remains ignored by the workspace suite.

Measured with the unchanged version-3 codec and default 8 km tiles / levels
2 and 3. Decimal MB; times are the builder's reported elapsed times. Other
agents ran CPU-heavy jobs during some runs, so these are not isolated timing
benchmarks.

| Coverage | Pack bytes | Build seconds |
|---|---:|---:|
| BP24 | 9,910,605 | 16.1 |
| BP25 | 5,774,363 | 10.2 |
| BQ24 | 11,580,644 | 31.0 |
| BQ25 | 9,409,690 | 18.8 |
| Four singles summed | 36,675,302 | 76.1 |
| BP24,BP25,BQ24,BQ25 together (initial run) | 29,042,704 | 90.8 |
| Same block, final tile-selection implementation | 29,042,704 | 52.9 |
| BP25,BP26,BQ25,BQ26 (irregular part-sheet union) | 21,828,318 | 92.6 |

The final build was byte-for-byte identical to the initial block.
The adjacent block saves 20.81% overall, covering 3,456.74 km2 of land and
sea at 8.4 kB/km2. Its 70 base tiles and 16 overviews replace 88 base tiles
and 29 overviews across the singles. Overview payload falls from 10,443,734
to 8,249,333 bytes; its share of total pack size falls only slightly, from
28.48% to 28.40%.

Visual seam check passed for `gpu --sheet BP25 --window 1000,8150,900,700
--pack out/region.tpk --out out/seam`. Both `gpu.png` and `cpu.png` were
inspected; relief and linework continue through the BP25/BQ25 boundary
roughly 355 pixels down the image without a visible step. The CPU reference
now uses the same spatial relief source. Measured GPU-vs-CPU MAE was 2.12,
with 0.81% of pixels differing by more than 32 levels. The same window was
rendered again from `out/block-final.tpk` into `out/seam-final`; both images
were byte-for-byte identical to the inspected originals.

Estimate only: 445 sheets at the measured single-sheet mean of 19.025 s
would take about 2 h 21 min. Scaling this four-sheet pack by 445/4 gives
about 3.23 GB. These are rough sample extrapolations, not national build
measurements or capacity guarantees: terrain density, overlaps, contention,
and the existing whole-build memory retention can change both results.
