# toporender

Renders LINZ's vector Topo50 data so that it matches the published NZ Topo50
raster maps, at any resolution. `TOPO250.md` covers the vector Topo250 built
the same way for the zoomed-out map. `NETWORK.md` covers the walking network
built from the same data. Phase 1 (this directory today) is a CPU
reference renderer and a harness that scores it against the LINZ rasters.
Phase 2 is a compact tile format and a GPU core for phones and browsers.

## Layout

| Path | What |
|---|---|
| `crates/topo-core` | Geometry, NZTM projection, filter expressions, the style model, the ink model and the scene (display list) builder. No I/O. |
| `crates/topo-gpkg` | GeoPackage reader (R-tree bbox queries, reprojection to NZTM). |
| `crates/topo-raster` | CPU reference rasteriser (tiny-skia) and SVG symbol import. The ground truth. |
| `crates/topo-pack` | The pack: scenes cut into tiles, quantised, delta-coded and zstd-compressed. Reading is pure Rust. |
| `crates/topo-gpu` | The GPU renderer (wgpu): scene to buffers, plates pass, composition pass. |
| `crates/topo-view` | A map view over a pack: camera and tile cache, no windowing. |
| `crates/topo-app` | Interactive viewer (winit) for desktop and, as WebAssembly, the browser. |
| `crates/topo-web` | The Rust version of the vector Topo layer of Bushline's web app, which `BUSHLINE_TOPO=rust` builds the site with (`../web`): draws a pack under a MapLibre map, placing each NZTM tile into Web Mercator by a second-order fit, with tiles streamed by range request and prepared in Web Workers. |
| `crates/topo-layer` | A pack as a layer of another map: drawn into cached cells that the host places with its own camera, so a moving map redraws almost nothing. No platform code. |
| `crates/topo-android` | The Rust version of `blood/app`. The app's build does not use it. |
| `blood/` | The pack reader, mesher, cell cache and renderer written in Blood, which draws Topo on phones and on the web. `topo` has no platform code. `vulkan` draws, and `app` is the Android app's library: the Topo basemap as a custom layer on MapLibre Native's own Vulkan device, and what else Kotlin asks (see `../docs/vector-topo.md`). `net` finds the way over the walking network. `web` draws with WebGL2: `web/build.sh` makes the browser module, and `web/js` stands between it and the page. `watch` draws the Pebble watch's tiles without a GPU, for `app`. `bench` measures. See `blood/PERFORMANCE.md`. |
| `crates/topo-net` | The walking network: every road and track as one routable graph in tiles, and the router over it. Pure Rust, no I/O. See `NETWORK.md`. |
| `crates/topo-netbuild` | Builds the network from LINZ roads and tracks and DOC's track records. |
| `crates/topo-cli` | `topo compare`, `report`, `render`, `find`, `pack`, `pack-info`, `gpu`, `network`, `net-info`, `route`. |
| `style/topo50/*.yaml` | The style, merged in file-name order. Sizes are paper mm at 1:50,000. See `style/README.md`. |
| `web/` | Browser demo page and build script. |
| `android/` | Minimal Android host (NativeActivity) for the viewer, with a pack bundled as an asset. Not part of the Bushline app build. |
| `tools/qml_dump.py` | Summarises LINZ's QGIS styles as text, for reference only. |

## Data (not in the repo)

Everything lives under `~/.local/share/bushline/sources/`:

| Directory | Contents | Licence |
|---|---|---|
| `topo-vector/work/*/*.gpkg` | LINZ Kart repos as GeoPackage: `topographic-data`, `-contour-data`, `-product-data` (placed labels and symbols, sheet index, grid), `-source-data` (legacy tables, sea polygons). See `topo-vector/PROVENANCE.md`. | CC BY 4.0 |
| `topo-vector/qgis/topographic-qgis` | LINZ's QGIS project and SVG symbols. Its `fonts/` are not used (see "Type licence"). | MIT; fonts AGPL-3.0 |
| `topo-fonts/urw-core35-2.00` | Nimbus Sans and Nimbus Sans Narrow, eight faces, fetched and checked by `tools/fetch-fonts.sh`. | OFL 1.1 |
| `topo50/*.tif` | The 445 published raster sheets, 300 dpi, 4.2333 m per pixel. | CC BY 4.0 |
| `topo-relief/*_reliefshade.tiff` | LINZ's original per-sheet relief shade, 10 m, from `https://d1jzh93b1t1cv.cloudfront.net/data/nztopo50_relief_shade/latest/`. | CC BY 4.0 |
| `topo-tdd/reprspecs/*.gif` | Dimensioned drawing spec for each feature class, from the Topo Data Dictionary (`https://docs.topo.linz.govt.nz/data-dictionary/`). `classes/*.html` are the class pages. | LINZ documentation |

Override the locations with `--data`, `--rasters`, `--relief`, `--symbols`,
`--fonts` or the matching `TOPO_*` environment variables.

## Running

```sh
cargo build --release
# Render a window of a sheet (x,y,width,height in sheet pixels) and score it against LINZ.
./target/release/topo compare --sheet BP25 --window 2600,3300,900,700 --out out/smoke
# Find examples of a feature class, newest sheet editions first.
./target/release/topo find --source topo.structure_line --where "type = 'ski_lift'"
# Build a pack for a sheet (about 10 s on 24 cores), then draw from it on the GPU and score against the CPU reference.
./target/release/topo pack --sheet BP25 -o out/bp25.tpk
# Build the union of several sheets, sharing tiles and overview levels.
./target/release/topo pack --sheets BP24,BP25,BQ24,BQ25 -o out/region.tpk
# The whole country, built and published for the web app (see "National pack").
tools/national-pack.sh
./target/release/topo gpu --sheet BP25 --window 2600,3300,900,700 --pack out/bp25.tpk --out out/gpu
# Explore a pack: drag to pan, wheel or pinch to zoom.
./target/release/topo-app out/bp25.tpk
# Browser build (WebGPU, falling back to WebGL2): serve web/ with a pack beside it.
web/build.sh && cp out/bp25.tpk web/map.tpk && python3 -m http.server -d web
# Android demo APK (arm64 and x86_64), with the pack bundled.
android/build.sh out/bp25.tpk && adb install -r android/build/outputs/apk/debug/toporender-demo-debug.apk
# Score sample windows across the ten newest sheets and write an HTML report.
./target/release/topo report --windows 6 --out out/report
```

`pack --sheets` accepts comma-separated sheet codes and excludes tiles outside
all named extents; `--all-sheets` takes every sheet in the raster directory.
`--sheet` still accepts `--window`; `--sheets` uses whole
sheets and cannot be combined with either option. A code such as BP26 falls
back to its combined part sheet (BP26ptBP27) when no exact raster exists;
that sheet's published extent is used, so neighbouring codes need not form
a rectangle. Size per km2 uses the union of the requested extents, including
sea, without double-counting overlaps. Relief is mosaicked by TIFF extent
(including neighbouring sheets), with at most four decoded sheets cached per
worker; missing coverage is unshaded.

`compare` writes `ours.png`, `theirs.png`, `heat.png`, `panel.png`
(theirs | ours | heat), `ids.png` (topmost style class per pixel),
`classes.json` and `metrics.json`. The printed list attributes badly
mismatched pixels to the style class drawn on top there; `(nothing drawn)`
means something is missing altogether. `--magnify N` enlarges the panel and
`--probe TEXT` prints the dominant raster colours under matching classes.

`compare` and `report` render in **print mode**: bilevel artwork at 600 dpi
averaged down 2x2, which is how the rasters were made (see below). A correct
rule then matches pixel for pixel; a window of sea and grid lines scores a
mean error of exactly 0. `--smooth` anti-aliases instead, which is closer to
what the GPU draws.

## How it renders

**Scene.** The builder applies the style to features and emits a flat,
z-ordered list of marks: fills, strokes, symbol instances, positioned glyphs
and the relief raster. Geometry stays in ground metres, sizes in paper mm, so
one scene draws at any scale. Both renderers and the pack consume this list.

**Ink plates.** The printed map is six inks: black, blue, orange, green, red
and the grey relief. Each style colour is assigned to the ink it is a tint of,
and each ink's coverage-to-colour ramp passes exactly through the style's
colours. Drawing writes coverage onto the ink's plate. Overprinting keeps the
heavier coverage on that plate; a knock-out replaces every plate; an erase
clears one plate (labels and some symbols clear the black beneath them and
nothing else). Coloured inks add reciprocal-reflectance densities: for each
normalised RGB channel `c`, density is `1/c - 1`, and the combined channel is
`1/(1 + sum(density))`; a zero channel remains zero. Black and relief still
multiply the result. This empirical approximation preserves every single-ink
ramp colour and ink-times-relief, while reducing the dark bias at blue/green
and orange/green crossings. It needs the same six plates and no new pack
fields: raster plates have no colour assignments, and the GPU ramp's alpha
channel identifies the coloured inks. A blue coastline over the blue sea
tint still comes out as plain blue. Overprinted marks commute, so they batch
freely.

Calibrated on BP25, BM35 and BW17 windows. The 30-window `report --windows 3`
improved from MAE 3.53 to 3.48; bad>32 stayed 3.39%, and bad>64 fell from
1.10% to 1.09%. BP25's packed GPU check measured MAE 1.85, bad>32 1.02% and
bad>64 0.09% against the CPU reference.

Half of those 30 windows are open sea and grid, which match almost exactly.
The 15 land windows alone average MAE 6.8, with 6.6% of pixels more than 32
levels out (2.9% to 12.3% by window) and 2.0% more than 64.

**GPU.** Fills, symbols and glyphs are triangles (tessellated when a tile
loads); strokes are instanced segments with analytic anti-aliasing, round
joins and dashes computed in the fragment shader; area patterns are baked
once into a mip-mapped array texture. The plates are two RGBA8 targets with
MAX blending, followed by one full-screen composition pass. Each fragment is
tested against its tile's box, so every pixel belongs to exactly one tile and
tiles cannot disturb each other's stacking. That also leaves the order
between tiles free, so the plates pass gathers draws that share a pipeline
across tiles; consecutive label halos share one erase draw. The plates are
4x multisampled; `Renderer::prepare_samples` adds single-sampled pipelines,
which the web layer uses for close views on screens of 2.5 device pixels per
CSS pixel or more (lines are anti-aliased in the shader either way).
Nothing needs more than WebGL2 /
GLES 3; the same code has been run on Vulkan (desktop and the Android
emulator) and WebGL2 (headless Chrome). `tests/glsl_es.rs` translates every
shader entry point to GLSL ES 3.00 as wgpu's WebGL2 backend does and rejects
what strict ES compilers do (local arrays), compiling with
`glslangValidator` when it is installed.

**Preparing and uploading tiles.** Workers keep strokes as paths until the
tile grid is known, reuse glyph geometry and rebase triangle indices into
16-bit ranges where possible. Cached cells can skip runs outside the view
without changing draw order. [Renderer performance](PERFORMANCE.md) has
measurements on both national packs and commands to repeat the timings,
check worker transfers and compare rendered pixels.

**Projected views.** `Renderer::render_placed` draws each tile through a
`Placement`: an affine map from ground to output pixels plus second-order
terms, evaluated at the tile's centre. A flat NZTM view is the exact affine
case. The web app passes NZTM-to-Web-Mercator placements fitted from the
projection (`topo-web/src/camera.rs`, `blood/topo/view`). Across a 64 km level-3 tile they are
under 0.05 px out, so packs stay in NZTM. With `Renderer::transparent` set,
each tile first marks its own box on the plates, and the output is
premultiplied and transparent where no tile draws. That lets a pack sit
between another map's layers.

**Pack.** One style block (symbols, patterns, inks, and the outlines of the
glyphs its tiles use) and one block per
tile, on a square NZTM grid. Tiles hold the scene's marks already styled,
clipped with a small overlap, merged by style, quantised to 0.5 m and
zstd-compressed. Pack version 4 losslessly predicts relief samples with the
JPEG-LS median-edge predictor before compression; older packs must be rebuilt.

**Levels.** Level 0 tiles are full detail. A pack can also hold overview
levels (2 and 3 by default): a level-n tile is 2^n times as wide and is built
from the tiles below it with everything too fine to see at that scale left
out (lines under 0.3 px wide, shapes under a pixel, type under 6 px, vertices
within 0.35 px of the simplified line) and the relief resampled. The view
draws level 0 down to 20 m per pixel, level 2 to 40 and level 3 beyond. Level
1 is skipped: LINZ's linework is already generalised to about 3.5 m, so it
would double the pack and remove nothing. For BP25 the two overview levels
add about half again to the pack (less in proportion on a larger area, where
edge tiles stop dominating); the whole sheet at 21 m per pixel is 4 tiles and
346,000 line segments (692,000 at full detail), at 42 m per pixel 2 tiles and
59,000.

These BP25 measurements on an RTX 3090 predate the
[renderer optimisations](PERFORMANCE.md).

| | |
|---|---|
| Pack size | BP25 (864 km2, half of it sea): 3.45 MB at full detail and 5.10 MB with overview levels 2 and 3, against 145 MB for the raster. Denser sheets are larger: BW17 (alpine) is about 10 MB, and BP24, BP25, BQ24 and BQ25 as one pack are 29 MB (8 to 13 kB per km2 of land). Relief is stored through a lossless median-edge predictor, which took 7 to 10% off a pack |
| Tile load | 4 tiles decoded and meshed in 140 to 175 ms, in parallel |
| Frame | 0.3 to 0.6 ms at 900x700 and about 1.4 ms at 3120x1440, 4 tiles, about 10 draw calls per tile, GPU work complete |
| GPU against CPU reference | about 1% of pixels differ by more than 32 levels at 300 dpi, almost none by more than 64; the difference is edge anti-aliasing and pattern softness |

These are desktop numbers. On a phone, with the viewer's benchmark mode (the
camera flies a 3 km circle while zooming between 2 and 10 m per pixel,
drawing every frame, vsync off):

| OnePlus 6T (2018, Snapdragon 845 / Adreno 630, 1080x2340, Vulkan) | Frames per second |
|---|---|
| Plates at full resolution | 40 to 77 (worst frame while tiles load: 19 to 47 ms, was 100 to 110 before tiles loaded on worker threads) |
| Plates at 70% while moving (what the viewer does) | 51 to 122 |
| Plates at 50% | 65 to 162 |
| Nothing drawn (targets, composition and present only) | about 180 |
| Held at 15 m per pixel (level 0, 16 tiles; the heaviest band) | 34 to 42 |
| Held at 30 m per pixel (level 2, 4 tiles) | 43 to 47 |
| Held at 60 m per pixel (level 3, 2 tiles) | about 157 |

The low end of each range is the zoomed-out part of the loop, where a dozen
tiles and their line segments are on screen; that is geometry-bound, and is
what an overview level would remove. A still map costs nothing: the viewer
only draws on input. Run it with
`adb shell setprop debug.toporender.bench 1` (and `debug.toporender.scale`
as a percentage, `debug.toporender.upp` to hold a fixed number of metres per
pixel, `debug.toporender.skip` as a bit mask of lines, triangles,
relief, composition to leave out), or `TOPO_BENCH=1` on the desktop.

## What the rasters are

Measured on BP25, edition 1.05 (2024):

- **Bilevel artwork.** Each sheet was rasterised at 600 dpi with hard edges
  and averaged down 2x2 to 300 dpi, so edge pixels take exact quarter steps
  and line weights are whole numbers of 1/600 inch (0.0423 mm). Rules
  measured this way run about 0.05 mm heavier than the Data Dictionary's
  nominal weights.
- **Registration.** The GeoTIFF tags put the sheet corner at the centre of
  pixel (0, 0). The artwork actually has it at that pixel's top-left corner,
  so every sheet is shifted by half a pixel. `--registration 0.5,0.5` (the
  default) corrects it; it cut mean error by a quarter.
- **Vector alignment.** With that correction the vectors land on the raster
  linework to well under a pixel.
- **Relief.** The shading is LINZ's relief raster printed as a light
  grey-green ink over the land tints: a sample `v` becomes the colour
  `1 - (1 - v/255) * (0.76, 0.65, 0.79)`, multiplied into what is below.
  Flat ground is 230, giving the familiar off-white (237, 240, 236).
- **Overprint and knock-out.** Land tints, contours and blue linework
  overprint: the original appears to use a CMYK composite. The renderer
  approximates coloured-ink crossings with reciprocal-reflectance densities,
  and a full-strength ink hides a tint of the same ink. Road fills and black knock out everything beneath, relief
  included. Sea is not relief shaded.
- **Colours** (on white paper, before relief): orange ink (241, 145, 0) for
  both contours and road fill; blue ink (0, 139, 202); sea tint
  (209, 231, 245); native forest (225, 235, 195); scrub (236, 242, 218).
- **Labels.** `nztopo50_carto_text` holds every printed label. Its geometry
  is a line along the text: the baseline, the middle of the capitals or
  their tops, by `placement` (AL, OL, BL). Multi-line labels zig-zag (line 1
  start, line 1 end, line 2 start, line 2 end). `charplace` says whether the
  text is spaced to fill the line; where it is NULL the text is at natural
  width, anchored by the units digit of `text_placement`. `text_bend` 7 lines
  have one segment per character (curved and letter-spaced names).
  `text_height` is the capital height or the em, by `text_size_type`. `nztopo50_carto_symbol` holds contour numbers (point, value,
  rotation), highway shields and a few placed symbols. Contour lines are
  broken under their numbers. Black labels clear black linework and symbols
  in a margin round each letter; colour beneath carries through.
- **Type.** The original face was AT Triumvirate; Nimbus Sans matches its
  widths to 1% but its stems are 5 to 13% lighter. Grid numbers and the
  graticule labels on sheet edges are not in the data and are not drawn.
- **Area patterns** (orchard marks, stipples, cemetery crosses) are coherent
  across a sheet but anchored, and even pitched, per sheet. Ours are anchored
  to the ground once for the whole country, so they match in shape and
  density, not dot for dot.

The vector data is release 67 (October 2026), newer than many sheets, so some
mismatch is real change on the ground rather than a styling error. Prefer
recently published sheets when calibrating; `compare` prints each sheet's
edition.

## Reading packs safely

A pack is meant to come from Bushline's own server, but the reader does not
rely on that. Every decoded block is validated (indices, sizes, numbers);
decompression is capped, and so is the memory a block may decode to, charged
list by list before anything is allocated; glyphs arrive as checked outlines,
never as font files; and the mesh builder enforces hard limits where geometry
is made (per shape, per tile, and a byte budget across cached tiles). The
time limit (5 s for a tile, and 5 s for all pattern cells together) is read
inside tessellation, so it holds whatever a shape is doing. A tile that
breaks a limit is left blank. The desktop viewer prepares tiles on two
workers with at most two outstanding requests. It and the CLI read the
header and requested tile ranges from an open file. The view stages GPU
uploads in slices under a time budget. Its default cache budget is 512 MiB,
including partial uploads. Bushline's web layer prepares streamed blocks
in Web Workers. The standalone browser demo prepares one tile per frame
synchronously from its in-memory pack. Pattern setup runs on the render thread.

## National pack

`tools/national-pack.sh` builds every raster sheet into one pack and
publishes it for the web app. Run it from anywhere; it builds the CLI first.

```sh
tools/national-pack.sh                 # build (or resume) and publish; --product topo250 for Topo250
tools/national-pack.sh --no-publish    # build only
tools/national-pack.sh --publish-only  # publish the last build
tools/national-pack.sh --fresh         # discard a half-finished build first
# Long runs: as a user service, so it outlives the terminal.
systemd-run --user --unit=bushline-topo-national --collect \
  --setenv=PATH="$PATH" --setenv=HOME="$HOME" "$PWD/tools/national-pack.sh"
```

**Building.** `topo pack` cuts the area into blocks one level-3 tile wide
(64 km, up to 64 full-detail tiles). Worker threads build full-detail tiles
block by block; when a block's last tile is in, its overview tiles are built
from its tiles and the whole block goes to `nz.work/<x>_<y>.blk`. A parent
tile depends only on tiles inside its block, so the pack is exactly what an
in-memory build would make (checked byte for byte on four sheets). At the
end the blocks are assembled into the pack, tiles in level, row, column
order, and the work directory is deleted. A killed or failed build keeps its
finished blocks, and the same command resumes from them. The work directory
records the tile list, levels and the style files' sizes and times, and
refuses to resume a build with different ones; after a data or code change,
use `--fresh`. The build runs at `nice 10` in a cgroup capped at 30 GB
(`TOPO_MEMORY_MAX`) with 20 workers (`TOPO_JOBS`), next to the aerial
coverage builder. Before publishing, `topo pack-info` decodes every tile.

**Publishing.** Packs go to `~/.local/share/bushline/topo-packs/`
(`TOPO_PACKS`), which the dev server serves at `/topo/<file>` with range
requests. A pack is immutable and named by build date and content:
`nz-topo50-<YYYYMMDD>-<first 12 hex of its sha256>.tpk`. `current.json` is
replaced by a rename and reads
`{"schemaVersion":1,"url":"/topo/<file>","bytes":N,"sha256":"<hex>","built":"<RFC3339>","sheets":N,"extentNztm":[minx,miny,maxx,maxy],"levels":[0,2,3]}`.
The previous pack stays for 24 hours for clients still reading it; a
one-shot user timer (`topo-pack-retire-*`) then deletes it unless it has
become current again.

**Measured** (2026-12-29, 445 sheets, release 67 data, 14 workers on 24
threads that other work kept busy; the first pack that tells the watch what
print hides):

| | |
|---|---|
| Pack | 1,528 MB, 0.5% more than the pack of 2026-11-24: 4.1 kB per km2 of the 373,796 km2 the sheets cover, sea included; header (style, glyph outlines, index) 122 kB |
| Level 0 (8 km) | 6,252 tiles, 1,069 MB |
| Level 2 (32 km) | 475 tiles, 355 MB |
| Level 3 (64 km) | 143 tiles, 103 MB |
| Build | 28 min 56 s wall, 5 h 56 min CPU, at `nice 10` |
| Peak memory | 12.7 GB for the build's cgroup, page cache included |

Before it was published, 64 tiles were drawn at two sizes from it and from
the pack before: in 75 million pixels over white paper, 5 differ by more
than 8 of 255. Specks of ice that the old pack left half clear are now
paper. The watch's tiles at 4, 8 and 16 m were drawn from it for the whole
country without an error.

The earlier estimate (2 to 3 GB, two hours) was high on size: much of the
country is sea or sparse land. The first full build did take two hours:
masking cut every contour, some hundreds of kilometres long, against every
contour number in view. Cutting stroked lines to the tile's reach before
masking (dashes keep their phase) made it five times faster; checked on 48
windows across eight sheets, 29 render identically and the rest differ by
anti-aliasing (3,204 pixels in 376 million, none more than 47 levels).

The 62 densest overview tiles (Auckland, Hamilton, the Bay of Plenty:
buildings and tree dots) failed the reader's symbol-vertex pre-check, which
charges every path segment as a curve. Built for real, the worst meshes to
1.04 million vertices, a third of the mesh builder's cap, so the pre-check's
ceiling was raised; viewers built before that change leave those tiles
blank.

**What is left out.** The Chatham Islands. LINZ publishes six Topo50
sheets for them (CI01 to CI06, on the Chatham Islands projection), but they
were not downloaded with the other 445, and the vector data here has only
their roads and names, without coastline, contours or placed labels.
No level beyond 3: level 3 already serves everything coarser than 40 m per
pixel, and the web client switches to the raster Topo50 at 60 to 80 m per
pixel, so a level-4 tile would never be drawn. Showing the whole country in
vectors would need level 7 or so (1,500 m per pixel) and blocks 16 times
larger.

**Refreshing the data.** The pack is only as current as the GeoPackages in
`topo-vector/work/` (release 67, see `topo-vector/PROVENANCE.md`). LINZ
publishes Topo50 releases to its public Kart repositories on GitHub
(`linz/topographic-data`, `-contour-data`, `-product-data`,
`-source-data`); the copies here were committed between August and October
2026. Check monthly, and rebuild when a release lands. To refresh:

1. Check the latest release on each repository's GitHub page.
2. In each `work/<repo>/`, run Kart 0.17.1's `kart pull`, then
   `kart diff --exit-code` to confirm a clean working copy (`kart status`
   crashes on this machine). Record the new commits and GeoPackage hashes in
   `PROVENANCE.md`.
3. The raster sheets (`topo50/`) and relief (`topo-relief/`) change only
   with new sheet editions; refresh them when LINZ republishes sheets.
4. Run `tools/national-pack.sh --fresh`.

The pack carries outlines of the Nimbus Sans glyphs it uses, under the Open
Font License (see "Type licence"). The Topo50 data is CC BY 4.0;
`PROVENANCE.md` asks that LINZ confirm redistribution of builds from the
GitHub copies before anything leaves Bushline's own servers.

## Type licence

A pack carries the outlines of the glyphs its labels use, so the type's
licence travels with every pack. LINZ's QGIS project ships Nimbus Sans as
"Nimbus Sans LINZ", copied from Artifex's `urw-base35-fonts`: AGPL-3.0, with
an exception that covers embedding in PostScript and PDF files only. A pack
is neither, so those files are not used.

The same typeface is the URW++ Core 35 fonts, Version 2.00 (June 2016). In
September 2017 URW++'s own repository (`URWPP/Core_35`, since closed) added
the LaTeX Project Public License and the SIL Open Font License 1.1, with no
reserved font names, as alternatives to AGPL, for "the original Version 2.0
fonts, as released by URW++". Its history survives in
`twardoch/urw-core35-fonts`, whose maintainer made those commits with
URW++'s permission; the permission itself is his account of unpublished
correspondence. `tools/fetch-fonts.sh` fetches the files at the last commit
of that URW++ branch and checks each by hash; packs are built from them
under the OFL.

- **Do not move to a later revision.** The corrections Artifex published in
  2017 and 2020 (which LINZ's copy has) are offered under AGPL only at their
  source. Against the 2016 files they draw the digits of Regular and Italic
  2% taller (723 against 709 units) and redraw the curves of the two italic
  faces without moving them (no letter's area changes by 0.1%). Bold and
  the four Narrow faces are identical, and so is the advance width of every
  character the maps print. The 30-window score is unchanged by the swap
  (3.48, 3.39%, 1.09%; two windows moved by 0.01).
- **Notices.** The OFL asks that its text and the copyright line ("Copyright
  (c) 2014,2015 by (URW)++ Design & Development") go with the fonts. The
  app's notices page and the web map's About page carry both, and
  `tools/national-pack.sh` puts the licence beside the packs it publishes
  (`/topo/NIMBUS-SANS-OFL.txt`). The pack format has no field for it.

## Known gaps

- Cross-ink overprint is still an RGB approximation of the original CMYK
  composite. Reciprocal densities reduce the common blue/green and
  orange/green errors but do not eliminate them. Orange/blue crossings can
  have a nonzero blue channel in the raster even though orange's RGB ramp
  reaches zero; this model cannot recover it. Red/green, pale-sand crossings
  and unshaded green tints lack clean calibration samples.
- GPU pattern fills are softer than the reference at 300 dpi (mip filtering).
- Packs are NZTM. Web Mercator maps draw them through projected placements
  (see "Projected views"), so no reprojection step is needed when tiles are built.
- Relief is a third to a half of a pack (stored at its full 10 m); on dense
  sheets the linework is the larger part.
- Stipples and area patterns (mud, scrub, orchard) have the right density and
  marks, but their dots do not land where LINZ's do, so they count as
  mismatch without looking different: the mud stipple is three quarters of
  the error in the worst sample window.
- Overview levels are new and tuned by eye on one sheet only. Between 10 and
  20 m per pixel the full-detail tiles are still drawn (nothing can be
  dropped there without changing the look), so that band is the heaviest to
  draw. The CPU reference draws sub-pixel lines a full pixel wide, so it is
  no yardstick for zoomed-out views; they have no score yet.
- Browser tiles are still decoded and meshed on the render thread (one per
  frame), which can hitch when new tiles come into view. Native viewers use
  workers; GPU uploads remain on the render thread.
- Type: a constant outward growth of the glyphs was tried and measured on
  four sheets; the best value was zero, so the remaining label mismatch is
  font and placement, not weight.
- A smaller national pack means fewer vertices, not tighter coding: vectors
  are about 1.3 bytes per vertex already, and a 1 m coordinate step instead
  of 0.5 m saves only 5%.
- Overview levels are still heavy on dense land: a whole sheet of hill
  country at 42 m per pixel is four level-3 tiles and 506,000 line segments.
  Raising the thin-line cut-off from 0.3 to 0.45 px drops intermediate
  contours and the 1 km grid from level 2 (346,000 segments to 93,000 on
  BP25, pack 12% smaller) at the cost of the fine contour texture; that is a
  choice about the look and has not been made.
- The Chatham Islands are not in any pack (see National pack).
- The GPU draws every stroke with round joins, and round caps unless butt;
  the CPU reference honours `cap: square` and `join: miter|bevel`. The style
  uses those only inside symbols, which are tessellated and so correct.
