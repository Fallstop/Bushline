# Topo50 raster codec comparison

Measured 2026-11-02 to inform the national Topo50 encoding. It answers the open item in
[nationwide-sources.md](nationwide-sources.md): compare the proposed AVIF q75 with 4:4:4 chroma
and lossless WebP on dense sheets. It shows trade-offs only and makes no choice.

Scripts: `tooling/topo50-codec/`. Data and outputs (outside the repo): `~/.local/share/bushline/topo50-codec/`.
Comparison page: `compare/index.html`. Contact sheets: `compare/contact-{BQ31,BX15,BH34}.png`.

## Sources, licence and attribution

Three official LINZ Topo50 GeoTIFF sheets (bulk channel `static.topo.linz.govt.nz`, [layer 50767](https://data.linz.govt.nz/layer/50767-nz-topo50-maps/)),
the highest edition the server returned for each on 2026-11-02 (acquired 08:10 UTC). Each sheet is
5671 × 8505 px RGB, 4.2333 m pixels (300 dpi at 1:50,000), NZTM, uncompressed.

| Sheet | Edition | Chosen to stress | Last-Modified (HTTP) | Bytes | SHA-256 |
|---|---|---|---|--:|---|
| [BQ31](https://static.topo.linz.govt.nz/maps/topo50/geotiff/BQ31_GeoTifv2-04.tif) | v2-04 | Wellington: urban, many small labels, harbour | 2022-07-11 | 144,699,046 | `4926dbd96efe188c86f6d7503cb3bc497adcf1ccc893925213195930e12ef6f2` |
| [BX15](https://static.topo.linz.govt.nz/maps/topo50/geotiff/BX15_GeoTifv1-09.tif) | v1-09 | Aoraki / Mount Cook: blue ice contours, rock, scree stipple | 2023-08-30 | 144,699,048 | `4f7c0a27b8acf36ebd8cc40670706e333534d66d35ed764efdd4afeb5fd421a3` |
| [BH34](https://static.topo.linz.govt.nz/maps/topo50/geotiff/BH34_GeoTifv1-06.tif) | v1-06 | Tongariro west: National Park, Mangatepopo, Ngauruhoe, tracks, forest | 2025-01-16 | 144,699,048 | `2dc4728b18238f73d0c177959eac5adc3ff552b33097c2ab8a21c4783ba4ee79` |

The HTTP date is the file's modification time, not the survey date. BQ31 matches its S3 multipart
ETag. BX15 and BH34 were checked by a second independent download with matching SHA-256 (see Integrity).

Licence: CC BY 4.0. Credit: *Sourced from the LINZ Data Service; licensed by Toitū Te Whenua Land
Information New Zealand for reuse under CC BY 4.0*. The tiles here are modified (reprojected,
area-averaged, cropped and re-encoded). No tile service was used.

## Method

- **Zoom.** The source pixel spacing is 4.233 m. Zoom z refers to Bushline's 512 px Web Mercator pyramid (`tooling/coverage/base.py`).
  At these sheets z13 is 6.91–7.44 m ground per pixel, a 1.63–1.76× downsample, so z13 is the finest zoom that never upsamples.
  Across NZ (34.4–47.3° S), z14 would be 0.93×–0.77× the source spacing, an upsample everywhere.
  z12 (13.8–14.9 m) is reported as the next zoom down.
- **Reference tiles.** GDAL warp (3.9.3, rasterio 1.4.3) with `average` resampling, which area-weights source pixels.
  The source CRS is explicitly EPSG:2193, and the float output is rounded half up.
  Only tiles lying wholly inside a sheet (inset by one source pixel) are kept, so no tile mixes sheets or collar.
  Each z12 tile is warped directly from the source, not from z13.
  The set is 152 z13 tiles (2,041 km²) and 28 z12 tiles (1,496 km²). Areas are measured in NZTM.
  Every mode encodes the same RGB arrays.
- **Modes.** Pillow 12.0.0 with libavif 1.3.0 (AOM) and libwebp 1.6.0.
  - AVIF: speed 8, `max_threads=1`, full range, no autotiling, 8-bit; q75 4:2:0, q75 4:4:4, q85 4:4:4, q90 4:4:4.
    The tiles are opaque, so there is no alpha plane. Each file's `av1C` box was checked: 4:2:0 is profile 0 with subsampling 1/1; 4:4:4 is profile 1 with 0/0.
  - WebP: lossless, `method=6`, `quality=100`, `exact`.
  - PNG: Pillow `optimize=True`; this is the reference.
- **Checks.** Every decode is 512 × 512 RGB. PNG and WebP decodes are bit-identical to the reference.
- **Metrics.** RGB RMSE and MAE are in 0–255 units against the reference. They measure error magnitude, not perceptual quality.
  The maximum absolute error is also reported, as is the share of pixels where any channel differs by more than 8.
- **Timing.** Encode and decode are sums of per-tile elapsed time (encode: array → in-memory file; decode: open + `load()`).
  These are task sums, not CPU time or parallel wall time.
  The run used 4 worker processes at `nice 19`/`ionice idle`, with 199 s wall for all 1,080 encodes.
  The workstation was shared, with load average 0.58 at the start.
  These are desktop numbers, not phone decode or battery.
- **Crops.** 128 px windows at 1:1 and 2× nearest neighbour, from identical tile positions in every mode.
  Twelve are at z13; three z12 crops cover the same places.
  `hotspots.py` ranked windows by AVIF q75 4:4:4 error; the final choice (`crops.json`) was made by eye to cover small labels, thin coloured contours, track/road symbology and hatching or stipple.

## Results (z13, 152 tiles; per-sheet values in brackets: BQ31 / BX15 / BH34)

| Mode | KB/tile | KB/km² | Bytes vs q75 4:2:0 | Encode Σ s | Decode Σ s | RMSE | MAE | Max | % px > 8 |
|---|--:|--:|--:|--:|--:|--:|--:|--:|--:|
| PNG (reference) | 383.4 | 28.5 (16.4 / 42.8 / 27.3) | 4.43 | 17.5 | 0.60 | 0 | 0 | 0 | 0 |
| AVIF q75 4:2:0 | 86.6 | 6.4 (4.1 / 9.2 / 6.1) | 1.00 | 14.0 | 1.21 | 14.43 (10.60 / 18.17 / 13.26) | 8.15 | 134 | 47.9 |
| AVIF q75 4:4:4 | 122.9 | 9.2 (6.1 / 12.9 / 8.7) | 1.42 | 16.6 | 1.52 | 3.31 (2.57 / 3.79 / 3.46) | 2.06 | 121 | 8.99 |
| AVIF q85 4:4:4 | 158.1 | 11.8 (7.9 / 16.4 / 11.3) | 1.83 | 19.2 | 1.84 | 2.13 (1.64 / 2.43 / 2.27) | 1.35 | 82 | 1.13 |
| AVIF q90 4:4:4 | 184.8 | 13.8 (9.1 / 19.2 / 13.3) | 2.13 | 20.1 | 1.94 | 1.65 (1.25 / 1.86 / 1.78) | 1.06 | 51 | 0.12 |
| WebP lossless m6 | 269.1 | 20.0 (12.3 / 28.6 / 19.8) | 3.11 | 545.5 | 0.55 | 0 | 0 | 0 | 0 |

z12 (28 tiles):

| Mode | KB/tile | KB/km² | Bytes vs q75 4:2:0 | Encode Σ s | Decode Σ s | RMSE | MAE | % px > 8 |
|---|--:|--:|--:|--:|--:|--:|--:|--:|
| PNG (reference) | 524.1 | 9.8 (6.8 / 12.7 / 8.9) | 4.42 | 2.2 | 0.12 | 0 | 0 | 0 |
| AVIF q75 4:2:0 | 118.7 | 2.2 (1.7 / 2.7 / 2.1) | 1.00 | 2.8 | 0.27 | 15.41 | 9.63 | 60.7 |
| AVIF q75 4:4:4 | 188.9 | 3.5 (2.8 / 4.3 / 3.3) | 1.59 | 3.5 | 0.36 | 3.80 | 2.65 | 11.9 |
| AVIF q85 4:4:4 | 239.4 | 4.5 (3.5 / 5.4 / 4.2) | 2.02 | 4.2 | 0.45 | 2.40 | 1.68 | 1.15 |
| AVIF q90 4:4:4 | 276.0 | 5.2 (4.0 / 6.2 / 4.9) | 2.33 | 4.5 | 0.48 | 1.82 | 1.27 | 0.08 |
| WebP lossless m6 | 387.5 | 7.3 (5.4 / 8.9 / 6.8) | 3.27 | 117.4 | 0.12 | 0 | 0 | 0 |

Codec-free controls (`control.py`, Pillow full-range BT.601 YCbCr, so approximate):

| Control | RMSE at z13 | RMSE at z12 |
|---|--:|--:|
| 8-bit YCbCr round trip alone | 1.51 | 1.51 |
| Round trip plus 2×2 chroma averaging, no codec | 13.68 | 14.47 |

Nearly all of the 4:2:0 error (14.43 at z13) comes from chroma subsampling, not AV1 coding.
The q90 4:4:4 error (1.65) is close to the floor set by 8-bit YUV conversion.

## Observed artefacts (crops; described at the stated enlargement)

- **AVIF q75 4:2:0.** Thin coloured lines change colour.
  - 1–2 px brown and orange contours become paler, khaki or olive.
  - Blue ice contours on BX15 get dark grey-teal cores with a cyan halo spreading into white ice.
  - Orange roads bleed yellow into adjacent grey and green.
  - Thin green vegetation edges blur into yellow smears.
  - Flat tints near dense linework shift, e.g. scree background turns beige.
  - Visible at 2× in the contact sheets and pronounced at 4–8×.
  - Black text keeps its shape; at 8× yellow fringes appear where it borders orange roads.
- **AVIF q75 4:4:4.** Hues are preserved. At 4–8× there is slight softening and ringing on black text edges, thin dashed tracks and stipple dots.
  The maximum error (121) is one isolated pixel on a thin contour in BX15. At 1:1 and 2× the crops are hard to tell from the reference.
- **AVIF q85 and q90 4:4:4.** Same character as q75 4:4:4 but smaller; no difference was evident on inspection at 4×.
- **WebP lossless and PNG.** Identical to the reference by construction.
- **z12.** Small labels are already hard to read in the lossless reference because of the 3.3–3.5× downsample.
  The codec differences follow the z13 pattern.

## National size estimates (labelled estimates, not measurements)

Basis: the pooled sampled bytes per ground km² × **268,000 km²**, a hypothetical figure matching NZ's land area as in `docs/imagery-lab.md`.
The range uses the lowest and highest per-sheet rate.
The three sheets were chosen for density, and BX15 is the densest, so they are not a representative national sample.
Actual Topo50 sheet extents also include sea and offshore islands.
Coarser zooms (≤ z11), indexes and container overhead are not included.

| Mode | z13 GB | z12 GB | z13 + z12 GB |
|---|--:|--:|--:|
| PNG (reference) | 7.65 (4.40–11.46) | 2.63 (1.82–3.39) | 10.28 |
| AVIF q75 4:2:0 | 1.73 (1.11–2.47) | 0.60 (0.45–0.73) | 2.32 |
| AVIF q75 4:4:4 | 2.45 (1.64–3.45) | 0.95 (0.74–1.14) | 3.40 |
| AVIF q85 4:4:4 | 3.16 (2.11–4.41) | 1.20 (0.93–1.45) | 4.36 |
| AVIF q90 4:4:4 | 3.69 (2.45–5.14) | 1.38 (1.07–1.66) | 5.07 |
| WebP lossless m6 | 5.37 (3.30–7.65) | 1.94 (1.44–2.40) | 7.31 |

National encode time at z13 scales with the measured task sums. Lossless WebP m6 took about 3.6 s per tile; AVIF took about 0.09–0.13 s per tile.

## Integrity

- BQ31 matches the S3 multipart ETag (105 MiB parts).
- BX15 and BH34 have 12-part ETags whose part size could not be inferred. A second, independent full download of each matched the SHA-256 above.

## Reproduction

```sh
P="nice -n 19 ionice -c3 uv run --offline --no-sync --project tooling/maps python -I"
$P tooling/topo50-codec/render.py      # needs the three sheets in ~/.local/share/bushline/topo50-codec/raw
$P tooling/topo50-codec/encode.py --workers 4
$P tooling/topo50-codec/summarize.py
$P tooling/topo50-codec/control.py
$P tooling/topo50-codec/hotspots.py    # candidate windows; final crops are tooling/topo50-codec/crops.json
$P tooling/topo50-codec/compare.py     # compare/index.html and contact sheets
```

## Open questions

- **Viewing scale.** The app shows 512 px tiles at about 2× device pixel ratio. Whether the 4:2:0 hue shifts and the 4:4:4 softening are noticeable on a phone needs device viewing, not desktop crops.
- **Native zoom versus label size.** z13 already downsamples Topo50 1.63–1.76×. Small labels are legible at z13 but lose detail; z14 would need a 1.07–1.30× upsample, which current rules forbid.
- **Android decoding.** Android 16 and the pinned MapLibre build must decode AVIF 4:4:4 (AV1 profile 1). This is untested on device, as is decode cost there.
  On this desktop, AVIF decode task sums were 2.0–3.5× those of WebP or PNG.
- **Untested options.** AVIF with identity (RGB) matrix, 10-bit, lower speed or palette/lossless AVIF were not tested. Neither were lossy WebP or WebP near-lossless.
- **National area basis.** The national total depends on the actual Topo50 sheet footprint, and on sparse sheets such as farmland and sea that compress better than these three.

## Android decoding (2026-11-03)

Measured on the Android 16 emulator (`Bushline_DevServer`, API 36) by `Topo50AvifTest`:

- The platform AV1 decoder (`c2.android.av1-dav1d`) outputs only 4:2:0. AVIF 4:4:4 tiles are therefore shown with 4:2:0 colour, which is why Topo50 moved to q75 4:2:0 (`topo50-2`).
- Android upsamples 4:2:0 chroma nearest-neighbour; its output is bit-identical to `avifdec -u nearest`. The desktop decodes judged above use bilinear.
- Against the lossless reference, both are equally close: RMSE 17.70 / 11.96 on Android versus 18.21 / 11.48 on the desktop, for BX15 / BQ31.
- The publishing gate requires a faithful nearest-chroma decode, which passes with RMSE 0. It also requires the MapLibre render through the tile API path to match the decode, which it does within 6.
- Decode time on the emulator: median 26–29 ms per 512 px tile. Physical phones are not yet measured.
