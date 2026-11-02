# Topo50 AVIF 4:4:4 test tiles

Used by `Topo50AvifTest`. Two dense 512 px z13 tiles (Web Mercator, `z-x-y`), each as:

- `.avif`: the tile exactly as the national pipeline built it (`tooling/coverage/topo50.py`: AVIF q75,
  4:4:4, AOM speed 8, 8-bit, full range, opaque so no alpha plane). The `av1C` box is `81 21 00 00`:
  profile 1, subsampling 0/0. Extracted byte-for-byte from the `topo50-trial-1` cells 10/995/650 and
  10/1009/641.
- `.png`: the lossless reference for the same tile from the codec comparison (`docs/topo50-codec.md`,
  GDAL `average` warp, Pillow PNG). Same pixels the AVIF was encoded from.

| Tile | Sheet | Edition | Content |
|---|---|---|---|
| 13-7967-5200 | BX15 Fox Glacier | v1-09 | Aoraki/Mt Cook: thin blue glacier contours, brown rock contours, small black labels |
| 13-8073-5129 | BQ31 Wellington | v2-04 | Mt Victoria/Oriental Bay: small black and blue italic labels, orange roads, thin contours |

On a desktop decode (Pillow 12.0.0, libavif 1.3.0) against the PNG: RMSE 3.57 (BX15) and 3.25 (BQ31);
the same tiles at q75 4:2:0 give 18.21 and 11.48.

Source: LINZ Topo50 GeoTIFF sheets, [layer 50767](https://data.linz.govt.nz/layer/50767-nz-topo50-maps/).
Sourced from the LINZ Data Service; licensed by Toitū Te Whenua Land Information New Zealand for reuse
under CC BY 4.0. Modified: reprojected, area-averaged, cropped and re-encoded by Bushline.
