# Elevation test tile

Used by `DemFillDeviceTest`. `12-4038-2558.webp` is the `elevation` tile z12/4038/2558 (Web Mercator, `z-x-y`)
of release `2026.11-nz14`, byte for byte as the tile server serves it: 512 px Terrain-RGB lossless WebP
(`dem-1`, `mapbox` packing, `nodata: alpha0`). SHA-256 `b4e1bf58fcf22ff02bca8dced598519b2258bd5e3296182bdc942458dca7e9ee`.

It covers the coast at Paraparaumu and Kāpiti Island. 78% of it is no-data (sea). Next to the stepped edge of
the Kāpiti Coast LiDAR, the heights are LiDAR sea surface at about −0.6 m. MapLibre drew that edge as a cliff
before `DemFillInterceptor` (review finding #29).

Contains data sourced from the LINZ Data Service, licensed by Kāpiti Coast District Council, Greater Wellington
Regional Council and Toitū Te Whenua Land Information New Zealand for reuse under CC BY 4.0; reprojected and
re-encoded by Bushline.
