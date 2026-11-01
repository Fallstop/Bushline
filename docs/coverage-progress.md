# National coverage progress

Measured numbers only, with dates. Method: [coverage-pipeline.md](coverage-pipeline.md). Estimates are labelled as such.

## Current state (2026-11-01)

| Layer | Published | Coverage | Notes |
| --- | --- | --- | --- |
| `osm` | `2026.11-nz2` | NZ mainland + Stewart Island, z0–14 | Protomaps 20261031 (Chathams excluded until antimeridian support) |
| `topo50` | `2026.11-nz2` | Anchorage fixture only | National build waits on the q75 4:4:4 vs lossless WebP comparison |
| `aerial` | `2026.11-nz2` | Anchorage fixture only | National pipeline: measurement region in progress |
| `satellite` | — | — | 10 m 2025–2026 national base: next |

## Download throughput (S3 `nz-imagery`, ap-southeast-2, IPv4)

| When (NZDT) | Streams | Aggregate | Reference (Cloudflare-fronted Protomaps) |
| --- | ---: | ---: | ---: |
| 2026-11-01 19:55 | 1 | 1.49 MB/s (30 s) | — |
| 2026-11-01 19:55 | 16 (one object) | 2.72 MB/s | — |
| 2026-11-01 20:00 | 12 (8 IPs) | 3.85 MB/s | 4.3 MB/s |
| 2026-11-01 20:09 | 16 (4 objects) | 4.89 MB/s | 0.13 MB/s (one sample) |
| 2026-11-01 20:17 | 16 | 2.18 MB/s; 1 stream 0.07 MB/s | 33.1 MB/s |
| 2026-11-01 20:41 | 16 / 48 (48 objects) | 2.82 / 7.05 MB/s | — |

The interface received about 0.32 MB/s from other traffic during the 20:41 test, so the link was not saturated. Cloudflare reached 33 MB/s at 20:17. The per-connection limit on the Sydney route is therefore the constraint, and throughput scales roughly with connection count, so the pipeline uses 48 parallel 8 MiB ranges. An hourly sampler (`bushline-throughput.timer`, about 70 MB/hour) appends to `STATE/throughput.tsv` to find better hours.

At 3–7 MB/s, the estimated ~9.2 TB of source reads would take 15–35 days of continuous download. This is an estimate pending measured hidden-survey pruning.

## Lock `aerial-2026.11`

- `linz/basemaps-config` commit `581b44a87dfbd946ced1027c610b586ffa71c838`.
- 130 surveys pinned. 7 basemaps layers have no RGB EPSG:2193 collection in `nz-imagery` (Chatham, Auckland, Antipodes, Bounty, Campbell, Kermadec and Snares islands satellite imagery). Three were matched by alias: Waitaki 0.3 m, Mackenzie 0.3 m and nearshore islands 0.5 m.
- Planning fetched about 3,400 item JSONs at roughly 4 items/s. National planning needs item footprints derived from LINZ sheet codes instead, so that item JSON is fetched only for items actually used.

## Measurement region `tasman-measure`

Eight z12 cells, two each of forest/coast, farmland, alpine and urban. Results are recorded here as cells complete.
