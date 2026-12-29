# Vector Topo250

A vector NZ Topo250 for the zoomed-out end of the web map, drawn by the same
renderer, pack format and inks as Topo50 (`README.md`). It is meant for
about 20 to 2,560 ground metres per device pixel; Topo50 serves closer in.

## Data (not in the repo)

Under `~/.local/share/bushline/sources/`; provenance, export ids, hashes and
licence in `topo250-vector/PROVENANCE.md`.

| Directory | Contents |
|---|---|
| `topo250-vector/main`, `chatham` | LDS exports: 55 mainland layers (NZTM) and 31 Chatham Islands layers (NZGD2000), one GeoPackage each. LINZ's GitHub repos have no Topo250, so this needs an LDS API key (`LINZ_LDS_API_KEY` in the main checkout's ignored `.env`). |
| `topo250-vector/work/topo250.gpkg` | The mainland layers merged by `tools/topo250-merge.py`, with the Chatham Islands layers reprojected to NZTM and appended to the tables of the same name, and two derived tables: `sea` (a box round the land with every land outline as a hole, so the sea can knock out the relief) and `river_chains` (river centrelines joined through each junction along the straightest branch, for laying names along). |
| `topo250-relief/` | LDS layers 50766 (NZ Terrain Relief, Topo250, 50 m) and 50792 (the Chatham Islands', on their own projection, resampled to NZTM), converted by `tools/topo250-relief.py` to single-band GeoTIFFs. Every piece of land carries relief ink, which the web map relies on: bare paper there shows the page's sea colour. |
| `topo250/` | The 31 published Topo250 GeoTIFFs (300 dpi, 21.17 m per pixel; the same layout as Topo50 sheets), for calibration. |

## Running

```sh
python3 -I tools/topo250-merge.py $SRC/topo250-vector/main $SRC/topo250-vector/work/topo250.gpkg $SRC/topo250-vector/chatham
python3 -I tools/topo250-relief.py $SRC/topo250-vector/relief $SRC/topo250-relief \
  $SRC/topo250-vector/chatham-relief/nz-chatham-is-terrain-relief-topo250.tif
# Score a sheet window against LINZ's raster (--product picks the style, data, rasters and relief).
out/bin/topo --product topo250 compare --sheet 250-09 --window 2700,3000,900,700 --out out/c250
# Build and publish the national pack (/topo/topo250.json).
tools/national-pack.sh --product topo250
```

## Style

`style/topo250/*.yaml`, in paper mm at 1:250,000 (`scale: 250000`). The
rasters are printed in the Topo50 inks; tints and widths were measured from
them (colour probes and run lengths across lines) and contour widths were
swept against the calibration windows. Names come from
`geographic_names`, which holds each feature's position and a `size` (about
0.45 mm of em per unit), not the printed label's placement: place names sit
to the right of their point (towns above their dot), stream names are laid
along the nearest stretch of river with their words spread (a layer's
`snap:`, see `style/README.md`).

## Scores

Print mode against the rasters, 12 land windows of 900 x 700 pixels on
sheets 05, 08, 09, 10, 16, 17, 19, 21, 23, 26 (two) and 28, plus one on 13
that is all sea:

| Step | MAE | bad>32 |
|---|---|---|
| First pass | 18.62 | 14.40% |
| Sea above the relief, measured contour and river widths, exotic tint | 15.73 | 13.02% |
| Contours swept (0.12 / 0.25 mm), sealed roads, pylons, town dots | 15.42 | 12.31% |
| Stream names along rivers, towns above their dot | 15.33 | 12.24% |
| Labels fetched from 30 to 40 mm out (no longer cut at tile edges) | 15.36 | 12.26% |

Open sea scores about 0.2. Of what remains, a third of the badly
mismatched pixels are where LINZ printed something and we drew nothing,
mostly labels placed differently; then exotic and native forest edges,
contours (the generalised data and LINZ's differ in places), rivers and
stream names.

## Pack

`tools/national-pack.sh --product topo250`: sheets 250-01 to 250-30 and the
Chatham Islands by their NZTM extent (`--extents`; sheet 31 is on the
Chatham Islands projection), 32 km tiles (level 0 serves to 40 m per
pixel), overview levels 2 to 6. Levels above 3 are built from the blocks'
level-3 tiles once every block is done. `--whole-top-tiles` builds every
tile under the four level-6 tiles round the country (mostly open sea, a
few dozen bytes each), so no overview tile has paper where the sheets stop;
the `sea` polygon reaches past them all, and overview fills are widened past
their tile's edge so tiles meet without a seam. Measured 2026-11-17:
97.1 MB, 16,384 + 1,024 + 256 + 64 + 16 + 4 tiles, header 183 kB. Built in
7 s (2026-12-29, 14 workers). Published as `nz-topo250-<date>-<sha12>.tpk` with `/topo/topo250.json`
(the `current.json` schema plus `"minUpp":20,"maxUpp":2560`).

## Known gaps

- Labels: no placement data. Names are near, not on, LINZ's positions;
  river names follow the river but not LINZ's exact stretch. Contour numbers
  are not in the data and are not drawn.
- The Chatham Islands are not scored: their sheet is on the Chatham Islands projection,
  which the harness does not read. Islands within Te Whanga Lagoon print as
  lagoon.
- Point symbols are first drafts or missing: huts, airports, mines, masts,
  lighthouses, cliffs, tunnels, bridges and the like.
- Relief registration is unmeasured (it may be half a 50 m pixel out).
- Patterns (exotic forest, swamp, shingle) match in density, not mark for
  mark, as on Topo50.
- The packs carry Nimbus Sans glyph outlines under the Open Font License, as
  Topo50's do (`README.md`, "Type licence").

## Refreshing

Topo250 changes slowly (most sheets republished in 2024; relief 2022). Check
the LDS layer versions yearly, re-run the three exports (55 mainland layers
in EPSG:2193 as GeoPackage, the 31 Chatham layers in EPSG:4167, layer 50766
as GeoTIFF; ids in `topo250-vector/layers.tsv`), merge, convert and run
`tools/national-pack.sh --product topo250 --fresh`.
