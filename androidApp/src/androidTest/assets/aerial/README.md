# Aerial AVIF test tiles

Used by `AvifRenderProofTest`, `ImageryMemoryTest` and `ImageryDecodeCostTest`. Six z18 tiles of the
`aerial` layer, exactly as Bushline's tile server published them in release `2026.11-nz10` (fetched
2026-11-04 from `/v1/r/2026.11-nz10/t/aerial/{z}/{x}/{y}`). They replace the bundled aerial pack those
tests used before it was retired. The tests serve them as a one-layer release, install them as an
offline area, and draw them through the app's tile client and wired `imagery` source, the path
production uses.

Encoding, from the layer's metadata: 512 px Web Mercator tiles, AVIF (AOM speed 8, 8-bit, 4:2:0, full
range) at quality 35 for z18, and a lossless binary alpha plane where the survey does not cover the tile.

| Tile `z-x-y` | Bytes | SHA-256 | Survey | Content |
|---|--:|---|---|---|
| 18-254467-169510 | 426 | `a0fa9076…` | Otago 0.2 m (2025) | Open sea, fully covered |
| 18-254468-169510 | 383 | `210a978b…` | Otago 0.2 m (2025) | Open sea, fully covered |
| 18-254467-169511 | 379 | `47cb6ee4…` | Otago 0.2 m (2025) | Open sea, fully covered |
| 18-254468-169511 | 1,223 | `7763faa3…` | Otago 0.2 m (2025) | Open sea with the survey's corner: transparent where x ≥ 222–229 and y ≥ 359–371 (each edge slants about 1 px in 20) |
| 18-257082-163778 | 5,329 | `df1f6fc0…` | Tasman 0.25 m (2024–2025) | Bark Bay Hut, bush and beach, Abel Tasman |
| 18-257083-163778 | 2,928 | `842e9de1…` | Tasman 0.25 m (2024–2025) | Bark Bay sand flats and estuary |

The four Otago tiles are a 2 × 2 block around the corner, so the edge can be registered across tile
seams. The two Tasman tiles carry detail for colour and decode checks.

## Sources and licence

- **Otago 0.2m Rural Aerial Photos (2025)**: captured 2025-01-16 to 2025-04-25; true source resolution
  0.2 m. Producer Landpro. Sourced from the LINZ Data Service and licensed by Otago Regional Council for
  reuse under CC BY 4.0. Collection:
  `https://nz-imagery.s3.ap-southeast-2.amazonaws.com/otago/otago_2025_0.2m/rgb/2193/collection.json`.
- **Tasman 0.25m Rural Aerial Photos (2024-2025)**: captured 2024-12-06 to 2025-03-27; true source
  resolution 0.25 m. Producer Aerial Surveys. Sourced from the LINZ Data Service and licensed by Tasman
  District Council for reuse under CC BY 4.0. Collection:
  `https://nz-imagery.s3.ap-southeast-2.amazonaws.com/tasman/tasman_2024-2025_0.25m/rgb/2193/collection.json`.

Licence: [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Changes, as the release records them:
reprojected from NZTM to Web Mercator 512 px tiles, lossy AVIF RGB graded by zoom, lossless binary alpha.

A z18 texel is about 0.205 m on the ground at the Otago tiles (46.6° S) and 0.226 m at the Tasman ones
(40.9° S). So the Otago 0.2 m survey is at about its own resolution, while the Tasman 0.25 m survey is
resampled about 11% finer than captured: these tiles carry no more detail than 0.25 m.

## Independent native-render reference

`desktop-reference.json` is used by `NativeAvifRenderTest`, which deliberately never decodes its
expected AVIF pixels through Android BitmapFactory. Android 13 on the OnePlus test phone discards
this fixture's alpha plane through that platform path.

The reference was generated on 2026-11-07 with desktop `avifdec` 1.4.2 (dav1d 1.5.4, libyuv 1864):
`avifdec <tile>.avif <tile>.png`. Pillow read the resulting RGBA PNGs. Each entry includes the source
AVIF's SHA-256, count of alpha-zero pixels, and opaque 24 × 24 RGB block means (integer floor) around
texels (128,128), (256,256), (384,384). The corner's edges are the first zero-alpha texel in rows
400/450/490 and columns 300/400/480. Pixel centres on the other axis use the +0.5 convention.
The native test verifies fixture hashes before comparing rendered colours and coverage geometry.
These are decoder references for the existing licensed test tiles, not new imagery or demo coverage.
