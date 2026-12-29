# Bushline tile API v1

The contract between the self-hosted tile server (`tileserver/`) and the Android and web clients. The same tiles serve live browsing and offline areas. Changing this contract needs a matching change on both sides in one reviewed section.

## Model

- A **release** (for example `2026.11-dev1`) is an immutable, complete set of layers. One release is current; older releases may be retained for one or two quarters.
- A **layer** (`osm`, `aerial`, `topo50`, …) is one tile source in Web Mercator XYZ tile coordinates. All its tiles share one format and tile size.
- Each layer is stored as an **overview** archive (all tiles with `z < cellZoom`) plus **cells**: one archive per Web Mercator tile at `cellZoom` that has data, holding every tile with `z ≥ cellZoom` inside it. A tile `(z, x, y)` with `z ≥ cellZoom` lives in cell `(x >> (z − cellZoom), y >> (z − cellZoom))`.
- Archives are PMTiles v3 files, addressed by the lowercase hex SHA-256 of their bytes. Identical bytes in different releases are the same object, so clients never re-download unchanged cells.
- A cell's `maxzoom` may be below the layer's: tiles are never upsampled to fill zooms the source cannot support.

## Endpoints

All paths are under one origin. Only `GET` and `HEAD`; anything else returns `405` with `Allow: GET, HEAD`. Unknown paths, query strings and percent-encoded paths return `404`. JSON is UTF-8, `Content-Type: application/json`. Every JSON URL inside a response is root-relative.

| Route | Body | Caching |
| --- | --- | --- |
| `/v1/release` | Current release pointer | `no-cache`, strong ETag; `304` on `If-None-Match` |
| `/v1/r/{release}/layers/{layer}.json` | Layer TileJSON | immutable |
| `/v1/r/{release}/layers/{layer}/cells.json` | Cell index | immutable |
| `/v1/r/{release}/t/{layer}/{z}/{x}/{y}` | One tile | immutable |
| `/v1/o/{sha256}.pmtiles` | One overview or cell archive | immutable |
| `/v1/i/{sha256}/{page}` | Addresses, lengths and digests for up to 64 tiles of that archive | immutable |
| `/v1/r/{release}/datasets/{dataset}.json` | Dataset descriptor | immutable |
| `/v1/o/{sha256}.geojson.gz` | One dataset file | immutable |
| `/v1/o/{content sha256}.geojson.zst` | The same file as zstd, if the server has it | immutable |
| `/v1/live/doc-alerts.json` | DOC's current alerts, outside releases ([Live data](#live-data)) | `no-cache`, strong ETag; `304` on `If-None-Match` |

Immutable means `Cache-Control: public, max-age=31536000, immutable, no-transform` and a strong ETag. Release and layer IDs match `[a-z0-9][a-z0-9._-]{0,63}`. Releases that are neither current nor retained return `404`.

### JSON content coding

Added 2026-11-24. The JSON routes (`/v1/release`, layer JSON, cell index, dataset descriptor, and since 2026-11-26 live data) answer a request whose `Accept-Encoding` lists `gzip` (or `x-gzip`) with a non-zero weight with `Content-Encoding: gzip`. Any other request, including one with no `Accept-Encoding` or with `identity`, gets the stored bytes exactly as before, so clients built before this are unaffected. Both forms carry `Vary: Accept-Encoding`. Each has its own strong ETag, the SHA-256 of the bytes sent, and `Content-Length` is the length sent. Another version of the server may pack the same JSON into other gzip bytes, with another ETag. Every `sha256` and `bytes` in the API describes the decoded JSON: a client that asks for gzip decodes first, then verifies. Tiles, archives and dataset objects are never negotiated: tile `Content-Encoding` follows the layer's `tileCompression` alone.

This describes the origin. A proxy in front of it may ask the origin for gzip whatever its own client sent and decode for that client, as Cloudflare does; the client then sees the decoded JSON, possibly without `Content-Length` and with a weakened or absent ETag. The `sha256` and `bytes` checks hold either way.

### `/v1/release`

```json
{
  "schemaVersion": 1,
  "release": "2026.11-dev1",
  "published": "2026-11-01T00:00:00Z",
  "retained": ["2026.08"],
  "layers": [
    { "id": "aerial", "url": "/v1/r/2026.11-dev1/layers/aerial.json", "sha256": "<64 hex>", "bytes": 4210 }
  ]
}
```

At most 256 KiB. `published` is a UTC RFC 3339 timestamp ending in `Z`. `sha256` and `bytes` describe the exact layer JSON bytes; clients verify them.

A release may also list `datasets` (see [Datasets](#datasets)), with the same record shape: `{ "id": "doc", "url": "/v1/r/2026.11-nz8/datasets/doc.json", "sha256": "<64 hex>", "bytes": 3120 }`. The key is omitted when a release has none, so such releases keep their earlier bytes.

### Layer JSON

Examples are illustrative. [TileJSON 3.0.0](https://github.com/mapbox/tilejson-spec/tree/master/3.0.0) with a `bushline` extension:

```json
{
  "tilejson": "3.0.0",
  "name": "Aerial imagery",
  "tiles": ["/v1/r/2026.11-dev1/t/aerial/{z}/{x}/{y}"],
  "minzoom": 0, "maxzoom": 18,
  "bounds": [166.0, -47.5, 179.0, -34.0],
  "attribution": "© Tasman District Council; Aerial Surveys; Toitū Te Whenua LINZ, CC BY 4.0",
  "bushline": {
    "kind": "raster",
    "format": "avif",
    "tileCompression": "none",
    "tileSize": 512,
    "encoding": { "codec": "aom", "quality": 35, "subsampling": "4:2:0", "alpha": "lossless" },
    "cellZoom": 12,
    "overview": { "sha256": "<64 hex>", "bytes": 120034, "minzoom": 0, "maxzoom": 11 },
    "cells": { "url": "/v1/r/2026.11-dev1/layers/aerial/cells.json", "sha256": "<64 hex>", "bytes": 1803, "count": 4 },
    "sources": [{
      "id": "tasman_2024-2025_0.25m",
      "title": "Tasman 0.25 m aerial imagery (2024–2025)",
      "licensors": ["Tasman District Council"],
      "producers": ["Aerial Surveys"],
      "licence": "CC-BY-4.0",
      "licenceUrl": "https://creativecommons.org/licenses/by/4.0/",
      "captureStart": "2024-12-06", "captureEnd": "2025-03-27",
      "resolutionMetres": 0.25
    }]
  }
}
```

- `kind`: `raster` or `vector`. `format`: `avif`, `webp`, `png` or `mvt`. `tileCompression`: `none` or `gzip` (MVT only).
- Vector layers also carry TileJSON `vector_layers` and a `bushline.schema` such as `{ "name": "protomaps-basemap", "version": "4.15.2" }`.
- `overview` is absent when the layer has no tiles below `cellZoom` (including `cellZoom == minzoom`). Its `minzoom`/`maxzoom` describe the zooms it holds, which may be a subset of `[minzoom, cellZoom)`. Its URL is always `/v1/o/{sha256}.pmtiles`.
- `tileSize` for raster layers is the tile's pixel size. For MVT it is the renderer convention the style must use (512 for Protomaps tiles).
- Each `sources[]` entry requires `id` (unique within the layer), non-blank `title` and `licence`, an `https://` `licenceUrl`, and `licensors[]` and `producers[]` arrays of strings (possibly empty). `captureStart`/`captureEnd` (`YYYY-MM-DD`, start ≤ end) and `resolutionMetres` (> 0) are optional. Other fields are allowed and carried as provenance.
- `encoding` is free-form provenance that clients do not interpret. Raster layers whose quality varies by zoom record it as `qualityByZoom` (zoom → quality), for example the aerial schedule z18 35, z17 50, z16 65, z12–z15 80.
- `minzoom`/`maxzoom` are within 0–26.
- At most 256 KiB.

#### Elevation (`bushline.dem`)

A raster layer whose tiles are heights, not pictures, carries an optional `dem` object; imagery layers omit the key. The first such layer has ID `elevation`:

```json
"dem": { "encoding": "mapbox", "baseShift": -10000.0, "interval": 0.1, "nodata": "alpha0", "unit": "metre",
         "verticalDatum": "per source (sources[].verticalDatum)" }
```

- `encoding` names the RGB packing, matching MapLibre `raster-dem`: `mapbox` means height = `baseShift + (R × 65536 + G × 256 + B) × interval` metres. `baseShift` and `interval` are given explicitly so a client never has to assume them.
- `format` is `webp` (lossless) or `png`; `assemble` refuses a `dem` on AVIF or vector layers. Tiles are 512 px.
- `nodata: "alpha0"`: pixels with no height (sea, gaps between surveys) have alpha 0 over the RGB of 0 m. Readers that keep the colour under alpha 0 (the lossless WebP bytes do) and check alpha get exact heights and gaps; elevation profiles must do this. Decoders that premultiply alpha zero that colour, which the `mapbox` encoding reads as −10,000 m. MapLibre Native 13.7.1 on Android does this: it decodes `raster-dem` tiles with `BitmapFactory`'s premultiplied default, and its hillshade drew a cliff along every edge between heights and no data (review finding #29, seen on Android 16 and proven by `DemFillDeviceTest`). A client must therefore rewrite alpha-0 pixels to opaque 0 m before MapLibre `raster-dem`. The Android app does this in `DemFillInterceptor`, on MapLibre's HTTP client only, so profiles still see the gaps. Its DEM tile URLs carry a `#fill` fragment, which the app strips before the request leaves, so MapLibre's own cache never serves a copy it stored unfilled.
- Heights are quantised to `interval` (0.1 m). Each `sources[]` entry records `verticalDatum` (`NZVD2016` or `unverified`), `verticalDatumScope` and `verticalDatumEvidence` (what LINZ states and where). Profiles should show the datum of the source under the line, and say when it is unverified.
- Clients that predate `dem` see an ordinary raster layer with an unknown ID, which they ignore.

### Cell index

```json
{
  "schemaVersion": 1,
  "layer": "aerial",
  "release": "2026.11-dev1",
  "cellZoom": 12,
  "cells": [
    { "x": 4016, "y": 2559, "sha256": "<64 hex>", "bytes": 1520331, "minzoom": 12, "maxzoom": 18, "sourceIds": ["tasman_2024-2025_0.25m"] }
  ]
}
```

Sorted by `x`, then `y`; unique. Absent cells have no data. `sourceIds` lists sources that may contribute to the cell. Cells assembled by the national pipeline list exactly the surveys that drew pixels in them; single-input layers may conservatively list every layer source. At most 8 MiB. Each cell's archive is `/v1/o/{sha256}.pmtiles`.

### Tiles

- `200` with the exact tile bytes stored in the archive. `Content-Type`: `image/avif`, `image/webp`, `image/png` or `application/vnd.mapbox-vector-tile`. For `tileCompression: gzip` the stored gzip bytes are sent with `Content-Encoding: gzip`; the server never re-encodes or re-compresses.
- `204` with no body for a tile inside the layer's zoom range that has no data: no cell, no tile in the cell, or above the cell's `maxzoom`. Renderers draw nothing and lower layers show through. Its ETag is the strong validator of the empty body (`"sha256-e3b0c442…b855"`, the SHA-256 of zero bytes).
- `404` for an unknown release or layer, `z` outside `[minzoom, maxzoom]`, or `x`/`y` outside `[0, 2^z)`.
- `Range` is ignored on tile routes.

### Archives

`/v1/o/{sha256}.pmtiles` serves the whole object or a single range: strong ETag `"sha256-<hash>"`, `Accept-Ranges: bytes`, `206`/`416` semantics, `If-Range`, `If-Match`/`If-None-Match`, no `Content-Encoding`, `Content-Type: application/vnd.pmtiles`. Only objects referenced by the current or a retained release are served; others return `404`.

| Request | Result |
| --- | --- |
| GET without Range | `200`, full bytes, no Content-Range. |
| `Range: bytes=start-end` | `206`, inclusive endpoints; end is clamped to EOF. |
| `Range: bytes=start-` | `206`, from start through EOF. |
| `Range: bytes=-length` | `206`, last length bytes, clamped to full length. |
| Start at or beyond EOF, suffix zero, or any range on an empty file | `416`, `Content-Range: bytes */total`, `Content-Length: 0`, empty body, no-store. |
| Malformed, inverted, multiple, unsupported-unit, or over-128-character Range | Range ignored: `200` full body. No multipart/byteranges support. |
| HEAD with or without Range | `200`, full-object headers and length, no body. Range and If-Range ignored. |

A `206` also has `Content-Range: bytes start-end/total` and `Content-Length: end-start+1`. `If-Range` applies only with Range on GET. An exact strong ETag match permits the range. A different ETag, weak ETag, date validator or malformed value causes a full `200`, even if the range would otherwise be unsatisfiable. Date validators are not supported because the API advertises no Last-Modified.

`If-Match` uses strong comparison (including `*`); failure returns `412`. It is evaluated before `If-None-Match`. `If-None-Match` accepts `*` or a comma-separated tag list, uses weak comparison for GET and HEAD, and returns a bodyless `304` on a match. Preconditions precede ranges. `304` retains ETag and cache policy and omits Content-Length. `412` and all other errors are bodyless and `no-store`. If-Modified-Since and If-Unmodified-Since are ignored.

A client resuming a download sends `Range: bytes=<offset>-` with `If-Range: "sha256-<hash>"`, appends only on a `206` whose Content-Range starts at its offset, restarts on a `200`, and checks the finished length and SHA-256 before using the file.

### Tile address pages

`GET /v1/i/{sha256}/{page}` returns `application/vnd.bushline.tile-info`. A client can price a small offline area and verify an exact selection without fetching the entire parent archive or issuing one HEAD per tile. The URL contains the lowercase archive digest and an unsigned decimal page number in canonical form, from 0 to 2⁴⁸ − 1. It carries no selection geometry.

Use PMTiles v3’s **global** Hilbert tile ID, including the offset for all lower zooms. Divide by 64 to find the page. The remainder is the bit number, starting at bit zero. A cleared bit is an absent tile. A run contains an entry for each set bit, even when several tile IDs refer to the same bytes.

| Start in bytes | Type | Meaning |
| --- | --- | --- |
| 0 | 4 ASCII bytes | `BTI1` |
| 4 | 64 ASCII bytes | Parent archive SHA-256 in lowercase hex |
| 68 | u64 | Page number |
| 76 | u64 | Occupancy mask |
| 84 | Zero to 64 rows of 44 bytes | One per occupied position, in increasing bit order |

Integers are little endian. A row consists of the absolute byte offset from the beginning of the PMTiles file (u64), stored length (u32) and SHA-256 of the exact stored bytes (32 binary bytes). The object is 84–2,900 bytes. Its strong ETag covers the entire page. HEAD and conditional requests work as for immutable metadata.

Reject an unexpected digest or page number, any size other than `84 + 44 × popcount(mask)`, or a row outside the archive. When fetching adjacent rows together, request one closed byte range with `If-Match` for the parent. Require the matching 206, length and inclusive Content-Range, then verify each tile before publishing it. Keep the distinction between a verified hole and an unanswered request.

Only archives in the current or retained releases qualify. Unknown archives and invalid paths return 404. A page with a tile over 4 MiB or a sum of lengths over 12 MiB returns 413. Each worker process of the server builds up to eight pages at a time, returns 503 when more are asked for and keeps up to 512. Errors do not enter the immutable cache. Android falls back to the archive estimate if the origin lacks this optional endpoint or a page cannot be verified. The browser can read PMTiles directories with range requests directly.

## Datasets

Added 2026-11-03. A dataset is reference data that a client downloads whole and keeps offline, such as the national DOC tracks, huts and campsites. It is not tiled. The extension is additive: the release pointer gains an optional `datasets` array, and clients built before it ignore that key and keep verifying layers as before (`DatasetCompatibilityTest` runs the pre-extension parser on a release that carries datasets).

### Dataset descriptor

```json
{
  "schemaVersion": 1,
  "id": "doc",
  "name": "DOC tracks, huts and campsites",
  "snapshotDate": "2026-11-03",
  "attribution": "DOC tracks, huts and campsites: © Crown copyright, …",
  "files": [{
    "id": "tracks", "format": "geojson", "compression": "gzip",
    "url": "/v1/o/<64 hex>.geojson.gz", "sha256": "<64 hex>", "bytes": 1396619,
    "content": { "sha256": "<64 hex>", "bytes": 9495243 },
    "features": 3257
  }],
  "sources": [{
    "id": "doc-tracks", "title": "DOC Tracks", "licensors": ["Department of Conservation Te Papa Atawhai"],
    "producers": [], "licence": "CC-BY-4.0", "licenceUrl": "https://creativecommons.org/licenses/by/4.0/",
    "url": "https://services1.arcgis.com/…/DOC_Tracks_Open_Data/FeatureServer/0", "acquiredAt": "2026-11-03T06:11:03Z"
  }]
}
```

- The descriptor names no release, so a dataset that did not change between releases keeps the same bytes and hash. Clients may use that hash as the data's revision.
- `id` and each file `id` match the identity rule and are unique. `snapshotDate` is `YYYY-MM-DD`, the date the data was taken from its source. `name` and `attribution` are non-blank; clients show `attribution` wherever the data is shown.
- `files` has 1–16 entries. `format` is `geojson` and `compression` is `gzip`. `sha256`/`bytes` describe the stored gzip object and `url` is always `/v1/o/{sha256}.geojson.gz`. `content` describes the decompressed bytes, at most 64 MiB. `features` is the feature count.
- Each GeoJSON file is a FeatureCollection whose features each carry a unique string `id` and a `properties` object.
- `sources` is non-empty and follows the layer `sources[]` rules; other fields are carried as provenance.
- At most 256 KiB, immutable caching and a strong ETag, like layer JSON.

### Dataset objects

`/v1/o/{sha256}.geojson.gz` follows the archive contract (strong ETag, `Accept-Ranges`, `206`/`416`, `If-Range`, `If-Match`/`If-None-Match`, no `Content-Encoding`), with `Content-Type: application/gzip`. The gzip bytes are the object; the server never decodes them, so proxies cannot transparently decompress them and ranges stay byte-exact. Only objects referenced by a dataset of the current or a retained release are served; others return `404`.

#### The same file as zstd

Added 2026-12-29. `/v1/o/{content sha256}.geojson.zst` is a file of a dataset in zstd, a third smaller than the gzip form. The extension is additive: no descriptor or release names it, and the gzip form stays.

- The hash in the address is that of the **unpacked** bytes, `files[].content.sha256`. The strong ETag is `"sha256-<hash of the bytes sent>"` and so another hash: the same content may be packed again into other bytes.
- `Content-Type: application/zstd`. For the rest it follows the contract of the gzip form: immutable caching, `Accept-Ranges`, `206`/`416`, `If-Range`, `If-Match`/`If-None-Match`, and no `Content-Encoding`, so no proxy unpacks it.
- `404` when no dataset of the current or a retained release has that content, and also when the server has no such file, which is a normal state. A client asks for this form first and takes `files[].url` after a `404`. Any other failure is a failure, and no reason to download both.
- The body is one zstd frame that states its content size, without a dictionary or skippable frames, and needs a window of at most 8 MiB ([RFC 9659](https://www.rfc-editor.org/rfc/rfc9659)).
- A client unpacks no more than `content.bytes` and uses the result only if its size and SHA-256 are those of `content`. It has nothing else to check the packed bytes against.

### Dataset media

Added 2026-11-24. A dataset may carry media: small immutable images that its features link to, such as the hut photos of the `doc-guide` dataset. The extension is additive. The descriptor gains an optional `media` value, which clients built before it ignore.

```json
"media": { "format": "avif", "objects": 1234, "bytes": 23456789,
           "index": { "sha256": "<64 hex>", "bytes": 98765 } }
```

- Each object is served at `/v1/o/{sha256}.avif` under the archive contract (strong ETag, `Accept-Ranges`, `206`/`416`, immutable caching), with `Content-Type: image/avif`. The name is the SHA-256 of the bytes, so a client can verify what it fetched.
- Features link objects by that URL, anywhere in their properties. A client needs nothing else: the dataset says where each photo is, and how large.
- `objects` and `bytes` are the count and total size. At most 65,536 objects, each at most 4 MiB.
- `index` is the hash and size of `datasets/{id}.media.json` in the release directory: a JSON array of `[sha256, bytes]` pairs in hash order. It tells the server which objects are live and is not served. A server whose index does not match the descriptor serves nothing (`503`), like any other tampered metadata. Because of this file, `assemble` refuses dataset IDs ending in `.media`.
- `assemble` takes the objects from the config's `"media": {"dir": "…"}`, a directory of `<sha256>.avif` files. It refuses a file whose name is not the hash of its bytes or that is not AVIF, a link to an object the directory lacks, and an object that no dataset file links.
- Only objects in the index of a dataset of the current or a retained release are served; `gc` removes the rest from `media-objects/`.

## Live data

Added 2026-11-26. A few small files change more often than releases should: today only DOC's alerts. They sit outside releases, so a change to them mints no release and leaves every tile URL and cache alone. The extension is additive: clients built before it never ask for these routes.

`GET`/`HEAD /v1/live/doc-alerts.json`, with no query string: as everywhere in this API a query string is a `404`, so a client revalidates with `If-None-Match` and never adds a cache-buster.

- `Cache-Control: no-cache`, a strong ETag (`"sha256-<hex>"` of the bytes sent), `304` on `If-None-Match`, `Vary: Accept-Encoding` and gzip negotiation as for the other JSON routes ([JSON content coding](#json-content-coding)).
- `404` when there is no live file (for instance before the first refresh); clients then use the release's `doc-guide` alerts. A symlink or anything else that is not a regular file is a `503`.
- `503` when the file is larger than 4 MiB, is not JSON, or its top level is not an object with `schemaVersion: 1` and `dataset: "doc-guide"`. The server checks only that shape; the features are the refresh job's. Live data does not depend on a current release and is served without one.
- The server reads `<store>/live/doc-alerts.json` and keeps the bytes for that file version (inode, size and times). The refresh job replaces it by writing a temporary file, fsyncing it and renaming it over the old one, so the next request sees the new file and never a partial one.

Body:

```json
{
  "schemaVersion": 1,
  "dataset": "doc-guide",
  "checkedAt": "2026-11-27T16:05:12Z",
  "fetchedAt": { "huts": "2026-11-27T16:05:03Z", "campsites": "2026-11-27T16:05:07Z", "tracks": "2026-11-27T16:05:11Z" },
  "base": "2026-11-26",
  "attribution": "DOC alerts: © Crown copyright, Department of Conservation Te Papa Atawhai, licensed for reuse under CC BY 4.0 …",
  "features": [{ "type": "Feature", "id": "doc-walk:<guid>", "geometry": null,
                 "properties": { "kind": "walk", "name": "…", "alerts": [
                   { "date": "11 November 2026", "heading": "…", "blocks": [["p", "…"]],
                     "links": [{ "text": "Pesticide summaries", "url": "https://…" }] }] } }]
}
```

- `checkedAt` is the last successful check of DOC, updated by every run even when nothing changed. It is the freshness signal, kept quiet: each alert shows how long DOC has had it up ("since Mar 2019", from "First published on" in its text, else `date`). With the alerts closed, a client shows "Checked with DOC on <date>" only when `checkedAt` is over 3 days old and an alert was first published under 30 days before it (recent alerts are the ones that change), or when `checkedAt` is over 14 days old. A place with no alerts says "No DOC alerts as of <date>" only past 14 days. DOC's text is always shown.
- `fetchedAt` is when each of DOC's three alert lists was fetched, by the check that first saw these features; a check that finds nothing new keeps it and moves only `checkedAt`. `base` is the `snapshotDate` of the `doc-guide` build the features were joined to.
- `features` has exactly the shape of the release's `alerts` file ([doc-guide.md](doc-guide.md#schema)) and replaces it wholesale: an ID absent here has no current alert. Each alert's optional `links` are the links in DOC's text to `*.govt.nz` sites or ArcGIS, always `https`.
- Clients keep the last good body for offline use, ask again with `If-None-Match` on start, on returning to the foreground and on regaining the network (at most every 15 minutes), and never clear what they show because a request failed. Between the live copy and the release's alerts they use the newer, comparing `checkedAt` with the descriptor's `doc-alerts` source `acquiredAt` (or its `snapshotDate`).

## Errors

Error responses have no body and `Cache-Control: no-store`. A server whose store is missing or inconsistent returns `503` for metadata and tiles. Clients treat any failure as "keep using what is installed".

## Client obligations

- Verify layer JSON and cell index bytes against the advertised `sha256`/`bytes` before use. Verify every whole archive's SHA-256 before installing it. A partial install has a receipt for the individual stored tiles. Never mark its parent archive as installed.
- Resolve tiles offline-first: an installed cell or overview for the same layer and tile wins over the network, preferring the requested release, then the newest installed release. Live tiles go through a bounded, evictable HTTP cache that is separate from installed offline areas.
- MapLibre must receive decompressed MVT bytes on both the network and the installed path.
- Persist the last verified release and layer metadata so a cold offline start can build the map.
- Verify each dataset descriptor against the pointer's record with the rest of the release metadata. A dataset that fails to fetch, verify or parse is skipped rather than failing the release, so layers keep updating. Verify a dataset object's SHA-256 and size, then its decompressed `content` SHA-256 and size, before using it; of the zstd form there is only the latter to verify. Keep the last fully installed dataset so a cold offline start has it; a newer release's dataset replaces it only once all its files verify.

## Origins

- Release builds: one bare HTTPS origin from the Gradle property `bushline.apiOrigin`. Empty means online features are unavailable; installed areas still work.
- Local development: the server listens on `127.0.0.1:8088`. Emulators reach it through `adb reverse tcp:8088 tcp:8088`. Debug builds may use cleartext only for the literal loopback origin `http://127.0.0.1:8088`.
- Hostnames, addresses and credentials of any deployed server never go in the repository.
