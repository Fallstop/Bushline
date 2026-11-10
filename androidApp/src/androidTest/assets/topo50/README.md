# Topo50 AVIF 4:2:0 test tiles

Used by `Topo50AvifTest`. Two dense 512 px z13 tiles (Web Mercator, `z-x-y`), each as:

- `.png`: the lossless reference from the codec comparison (`docs/topo50-codec.md`, GDAL `average` warp,
  Pillow PNG). The AVIF is encoded from these pixels.
- `.avif`: encoded by the national pipeline's own `topo50.encode` (`tooling/coverage/topo50.py`, `topo50-2`):
  AVIF q75, 4:2:0, AOM speed 8, one thread, 8-bit, full range, BT.601 matrix, opaque so no alpha plane. The
  `av1C` box gives profile 0, subsampling 1/1. Byte-identical to the codec study's q75 4:2:0 files.
- `-desktop.png`: the desktop decode (Pillow 12.0.0, libavif 1.3.0, dav1d 1.5.1; libavif's default bilinear
  chroma upsampling) at a 1/16 sample of texels, 128 × 128. Sample pixel (i, j) is texel (4i + j % 4, 4j + i % 4),
  so every position in a 4 × 4 block, and both texels of each chroma pair, count equally.
- `-nearest.png`: the same sample of `avifdec -u nearest` (libavif 1.4.2, dav1d 1.5.4), nearest-neighbour chroma.
- `expected.json`: AVIF sizes, desktop and nearest errors against the reference, and each probe's colour in the
  desktop decode, the nearest decode and the reference.

Regenerate all but the PNG references with `tooling/topo50-codec/android_tiles.py` (it needs `avifdec`).

| Tile | Sheet | Edition | Content | AVIF bytes | Desktop vs PNG (RMSE) | Nearest vs PNG |
|---|---|---|---|--:|--:|--:|
| 13-7967-5200 | BX15 Fox Glacier | v1-09 | Aoraki/Mt Cook: thin blue glacier contours, brown rock contours, small black labels | 136,312 | 18.21 | 17.70 |
| 13-8073-5129 | BQ31 Wellington | v2-04 | Mt Victoria/Oriental Bay: small black and blue italic labels, orange roads, thin contours | 109,676 | 11.48 | 11.96 |

The nearest and desktop decodes differ by RMSE 9.02 and 7.55 (max 85 and 69), on thin coloured lines.

Source: LINZ Topo50 GeoTIFF sheets, [layer 50767](https://data.linz.govt.nz/layer/50767-nz-topo50-maps/).
Sourced from the LINZ Data Service; licensed by Toitū Te Whenua Land Information New Zealand for reuse
under CC BY 4.0. Modified: reprojected, area-averaged, cropped and re-encoded by Bushline.

## Full desktop oracle for the bundled native decoder

`-desktop-full.png` contains the **full 512 × 512** bilinear AVIF decode. It is not the sparse
128 × 128 `-desktop.png` sample. `Topo50AvifTest` uses these full PNG pixels for its rendering probes
and block means only when `BuildConfig.NATIVE_AVIF` is true. Platform decoder tests still use their
existing nearest-chroma expectations; render tolerances remain unchanged.

Generated on 2026-11-07 with avifdec 1.4.2, dav1d 1.5.4 and libyuv 1864:

```sh
avifdec -c dav1d -d 8 -u bilinear INPUT.avif OUTPUT-desktop-full.png
```

`desktop-full-reference.json` pins each input AVIF and full output PNG by SHA-256; the test checks
both before using the oracle. Sampling either full PNG at the existing phase-distributed positions
matches every channel of its older sparse desktop PNG exactly (maximum difference 0).
