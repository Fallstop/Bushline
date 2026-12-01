# Imagery comparison explorer contract

Two workstreams share this contract: the offline benchmark writes data and images; Opus owns every part of the viewer's design and UI. Existing AVIF experiment outputs remain immutable.

## Ownership and delivery

- Benchmark code: `tooling/imagery-lab/`; artifact root: `data/imagery-lab/`; report: `docs/imagery-lab.md`.
- Public benchmark bundle: `data/imagery-lab/public/benchmark.json` and `assets/` beneath that directory. Only this sanitized bundle is copied into the viewer build. Raw source files, receipts and private/local paths are never published.
- Viewer: removed on 2026-12-01 once the encoding settings were chosen; it is in git history under `experiments/imagery-explorer/`.
- Parent handles final integration review and temporary Cloudflare publication. Existing Android integration, backend, DNS and R2 configuration are outside this work.

## Measurement scope

Use the retained checksum-pinned Abel Tasman 0.25 m originals. Select three 1024 × 1024 m scenes (4096 × 4096 native pixels): Anchorage hut/path, forest/ridge, and coastal detail. Verify coverage and descriptive labels. All modes within a scene cover exactly the same bounds. Preserve nodata honestly; do not fill or silently count transparent pixels as measured imagery.

Core matrix: AVIF qualities 25, 35, 45, 55, 65, 75 at AOM speed 8; WebP qualities 40, 55, 70, 80, 90 at method 4. Both 0.25 m and 0.5 m pixels, each at tile widths 256, 512, 1024, 2048. This is 88 modes. Add bounded probes at 1024 px for AVIF speed 6 and 4:4:4 at quality 45, and WebP method 6 at quality 80, at both resolutions if supported. Do not imply quality numbers match between codecs.

Use at most four workers and bounded memory; no new imagery acquisition or national encode. Native pixels come directly from original COGs; 0.5 m comes from the original using documented alpha-aware area averaging, never a lossy intermediate. Preserve alpha exactly and validate every output. Separate container overhead from codec efficiency. Retain checksummed checkpoints without replacing original timings with reuse durations.

Record real encoded bytes, actual file/container overhead, tile counts, encoding and decoding times, processing wall time, error against the same-resolution source, and source coverage. Distinguish pixel-spacing loss from codec loss. Compare browser-loaded real AVIF/WebP tiles; do not silently substitute recompressed previews.

Whole-park and country estimates must say whether they cover the base layer only. Show the formula, hardware, concurrency and observed scene variability. National scaling uses an explicitly hypothetical 268,000 km² target; this is not a national coverage measurement or representative sampling. The approximate area is supported by the [NZ Treasury overview](https://www.treasury.govt.nz/publications/economic-overview/new-zealand-economic-and-financial-overview-2016). No inference that all NZ has native 0.25 m coverage. Source downloads, preprocessing, overviews and hosting transfer are separate costs. Do not apply the earlier q35 overview ratio blindly to every codec.

## Public JSON, schemaVersion 1

Use camelCase. Required top-level fields:

- `schemaVersion: 1`, `generatedAt` (ISO string).
- `attribution`: readable string; `sources`: array of `{title, url}` public sources.
- `benchmark`: object with hardware, runtime, worker count, methodology, estimate assumptions and limitations. Additional descriptive fields allowed.
- `sections`: objects described below.
- `modes`: objects described below.
- `results`: one measured result per section/mode.
- `estimates`: aggregate per-mode estimates with explicit units and assumptions. Benchmark author documents the exact fields in the report; viewer tolerates absent optional measurements and never fabricates them.

Section fields:

```json
{
  "id": "anchorage", "label": "Anchorage hut and path", "description": "...",
  "boundsNztm": [1604000, 5465000, 1605024, 5466024],
  "widthM": 1024, "heightM": 1024, "nativeResolutionM": 0.25,
  "nativeWidth": 4096, "nativeHeight": 4096,
  "reference": {"tileSize": 512, "columns": 8, "rows": 8,
    "urlTemplate": "assets/reference/anchorage/{x}-{y}.png"},
  "hotspots": [{"id": "hut", "label": "Hut", "x": 0.5, "y": 0.5}]
}
```

Coordinates above are illustrative, not the chosen scene bounds. Hotspots use normalized image coordinates, x left to right, y top to bottom. Inspect actual imagery before naming features.

Mode fields:

```json
{
  "id": "avif-q35-r025-t1024-s8-420", "codec": "avif", "quality": 35,
  "resolutionM": 0.25, "tileSize": 1024, "extension": "avif",
  "encoder": {"speed": 8, "subsampling": "4:2:0"},
  "group": "core"
}
```

WebP encoder has `method: 4`; probes use `group: "probe"`. IDs are opaque to the viewer. Tile URLs use `assets/encoded/{sectionId}/{modeId}/{x}-{y}.{extension}`. Tile rows run top to bottom, columns left to right, with native scene origin preserved. Render at ground scale; resolution changes must not move or resize the ground footprint. Width/height in pixels are `widthM/resolutionM`, `heightM/resolutionM`; tile counts follow these dimensions. Publish all tiles, including transparent ones, or explicitly describe omitted tiles in JSON; avoid unexplained 404s.

Result minimum fields: `sectionId`, `modeId`, `bytes`, `tileCount`, `containerOverheadBytes`, `encodeSumS`, `decodeSumS`, `wallS`, `validPixels`, `rgbRmse`. Additional metrics are allowed if defined. Error uses valid imagery only. Null means unavailable, never zero by default. A per-mode estimate should expose park and national scenario size/time ranges, with derivation documented; the authors may agree a richer structure in this file before integration.

The bundle should fit Workers Free static assets: fewer than 20,000 files, each below 25 MiB. Check these before publication; do not enable paid services. [Cloudflare limits](https://developers.cloudflare.com/workers/static-assets/billing-and-limitations/). Prefer portable static files without a runtime API.

## Viewer requirements

Map/image-led comparison: synchronized pan and zoom, A/B wipe or split, original reference, quick feature jumps, codec/quality/resolution/tile-size controls, optional tile grid. Make size, measured time and estimated total time easy to compare across modes, including sortable/chart views. Clearly separate measurements from estimates and base layers from pyramids. Mobile and keyboard support, loading/error states and visible attribution are required. Preserve shareable selections in the URL if practical.

All UI/design belongs to Opus 5.5 High using the user-supplied frontend-design skill. Prototype 02's map-dominant Alidade is context, not a requirement to reproduce its phone frame. This is a working measurement tool, not a landing page. Test on real output before publication.

### Aggregate estimates (schemaVersion 1 additive detail)

Each `estimates[]` entry has `modeId`, `baseOnly: true`, `sampledValidAreaKm2`,
`sampledFootprintKm2`, `perValidKm2`, `park`, and `national`.
`perValidKm2` contains `bytes`, `containerOverheadBytes`, `mediaPayloadBytes`,
`processingSeconds`, `encodeTaskSeconds`, `decodeTaskSeconds`, and `tileCount`.
Each is `{central, min, max}`: pooled measured quantity divided by pooled valid
area, and minimum/maximum of the three per-scene rates. Units are quantity per
valid km². `park` and `national` each contain `areaKm2` and those same seven
quantity fields, each `{central, min, max}`, multiplied by target area.
`processingSeconds` scales actual measured four-worker batch wall time;
`encodeTaskSeconds` and `decodeTaskSeconds` are elapsed task sums, **not CPU time
or parallel completion time**. `tileCount` is an expected fractional count.
Ranges are observed scene variability, not confidence bounds. All include the
sample's transparent-tile costs per valid km², and exclude preprocessing,
source downloads, overviews, indexes/reference assets and network transfer.
