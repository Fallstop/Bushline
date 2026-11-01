# Map serving backend

## Status

2026-11-01: the user retired the Cloudflare Worker + R2 backend. Bushline will be served from a self-hosted Docker host with multi-terabyte storage, for both live map viewing and offline pack downloads. The empty `bushline-maps` R2 bucket was deleted; the Worker was never deployed. The TypeScript Worker, publishers and their tests were removed from the repository (last present in commit `cc0b3e3`).

The replacement server is not built yet. Until it is, `bushline.packOrigin` stays empty and in-app downloads remain unavailable.

The Android download core (`docs/download-core.md`) implements the contract below and the Worker's 27 HTTP tests validated it. Any replacement server must keep it, or the client must change in the same section. Origin hostnames, server addresses and credentials belong in ignored local configuration, not in this repository.

## HTTP contract for Android

Only `GET` and `HEAD` are accepted; other methods return `405` with `Allow: GET, HEAD`. Responses use UTF-8 JSON for metadata. URLs are case-sensitive; query strings, percent-encoded paths, unsupported suffixes and unknown routes return `404`. There is no URL proxy, upload endpoint or arbitrary storage listing. Native clients need no CORS; browser cross-origin access is not configured.

| Route | Meaning |
| --- | --- |
| `/v1/catalogue` | The published snapshot of pack revisions and object allowlist. Mutable, revalidate before reuse. |
| `/v1/packs/<packId>/<revision>/manifest.json` | An immutable prepared hosted manifest, only if referenced by the current catalogue. |
| `/objects/<64-lowercase-hex-sha256>.<extension>` | An immutable artifact, only if referenced by the current catalogue. |

IDs and revisions match `[a-z0-9][a-z0-9._-]{0,95}`. Allowed object extensions: `pmtiles`, `geojson`, `json`, `txt`, `png`, `webp`, `pbf`. Fixture format `text` maps to extension `txt`. Object filenames, SHA-256 and lengths come from the verified publication record. Storage-layer ETags are **not** SHA-256 identifiers.

Every successful artifact response includes:

- `ETag: "sha256-<64 hex digits>"` (strong validator).
- `Accept-Ranges: bytes` and exact `Content-Length` of the response representation.
- The format's Content-Type, `X-Content-Type-Options: nosniff`, and `Cache-Control: public, max-age=31536000, immutable, no-transform`.
- No HTTP Content-Encoding. Compression internal to PMTiles is part of its unchanged bytes.

Single-range behavior:

| Request | Result |
| --- | --- |
| GET without Range | `200`, full bytes, no Content-Range. |
| `Range: bytes=start-end` | `206`, inclusive endpoints; end is clamped to EOF. |
| `Range: bytes=start-` | `206`, from start through EOF. |
| `Range: bytes=-length` | `206`, last length bytes, clamped to full length. |
| Start at/beyond EOF, suffix zero, or any range on empty file | `416`, `Content-Range: bytes */total`, `Content-Length: 0`, empty body, no-store. |
| Malformed, inverted, multiple, unsupported-unit, or >128-character Range | Range ignored: `200` full body. No multipart/byteranges support. |
| HEAD with or without Range | `200`, full-object headers/length, no body. Range and If-Range ignored. |

A `206` also has `Content-Range: bytes start-end/total` and `Content-Length: end-start+1`. `If-Range` applies only with Range on GET. An exact strong ETag match permits the range. A different ETag, weak ETag, date validator or malformed value causes full `200` (even if the range would otherwise be unsatisfiable). Date validators are not supported because the API advertises no Last-Modified; do not use R2 upload time as a content-version date.

`If-Match` uses strong comparison (including `*`); failure returns `412`. It is evaluated before `If-None-Match`. `If-None-Match` accepts `*` or a comma-separated tag list, uses weak comparison for GET/HEAD, and returns bodyless `304` on a match. Preconditions precede ranges. `304` retains ETag/cache policy and omits Content-Length. `412` and all other errors are bodyless and `no-store`. If-Modified-Since and If-Unmodified-Since are ignored. Metadata endpoints support the same ETag conditions but ignore Range; their HEAD returns the GET length without a body.

Missing/unpublished object or pack: `404`. Missing, malformed, oversized or inconsistent catalogue/manifest, size mismatch, or storage failure: `503`. A manifest's missing storage record is an inconsistent publication (`503`). A listed artifact that has disappeared returns `404`. Client failures must retain the prior installed pack. No error indicates that an incomplete pack became usable.

Downloader requirements:

1. Resolve root-relative `url` against the catalogue's trusted HTTPS origin. Reject redirects to a different origin and any manifest object reference that does not match the hash/length/allowed URL contract.
2. Persist expected SHA-256, total size, ETag and durable byte count alongside the partial file. Request identity encoding; resume with `Range: bytes=<durableOffset>-` and `If-Range: "sha256-<hash>"`.
3. Append **only on 206** after checking Content-Range starts exactly at the local offset, total equals the manifest length, and Content-Length/ETag agree. Reject gaps, overlap, mismatched totals and premature EOF.
4. On `200` after a resume request, truncate/restart. Never append a full response. On `416`, verify the existing file against the complete expected size/hash; otherwise restart. A `304` validates a cached representation, not a partial download.
5. Verify the completed length and SHA-256, then atomically rename into durable app storage. Install pack state only after all required dependencies pass. Interrupted/cancelled writes must not advance the saved offset beyond flushed bytes.

## Hosted schema versus local fixture

`data/anchorage/manifest.json` remains unchanged. Its `manifestVersion: 1`, `components[].localPath` and `delivery.mode: local-files` describe repository files, not hosted resources. Merely reading it never synthesizes hosted URLs.

The explicit preparation command emits a **separate** hosted envelope:

```json
{
  "schemaVersion": 1,
  "packId": "nz-abel-anchorage-v1",
  "revision": "2026-11-01-fixture-1",
  "fixtureManifestSha256": "<SHA256 of original fixture JSON bytes>",
  "fixture": { "manifestVersion": 1, "integrationReady": false },
  "components": [{
    "id": "vector",
    "format": "pmtiles",
    "sha256": "<verified full SHA256>",
    "bytes": 825559,
    "url": "/objects/<verified full SHA256>.pmtiles"
  }],
  "delivery": { "mode": "same-origin-objects", "hosted": true }
}
```

This is abbreviated documentation, not a valid upload payload. `fixture` actually contains the **entire parsed fixture**, preserving source hashes, attribution, licence caveats, coverage, readiness, dependency statements and provenance paths. `fixtureManifestSha256` identifies the original bytes; reserializing the nested object need not reproduce that hash. Retain the original source manifest privately as the publication input.

Top-level hosted `components` preserve component metadata except `localPath`, replaced with the root-relative `url`. Paths within nested `fixture`, inventory metadata or source records are historical repository references, not downloadable URLs. Only top-level component URLs are installed. The provenance and attribution components contain the explicitly approved offline source records/notices; raw inputs and arbitrary repository files are not uploaded.

The current fixture remains `fixture.integrationReady: false`, with missing style/glyph/sprite dependencies. Hosting data does not prove native rendering, full-route coverage or 3D terrain. Preparation refuses a fixture marked ready while its dependency status is not `complete`; it does not perform native/style validation or confer readiness.

Catalogue schema:

```json
{
  "schemaVersion": 1,
  "packs": [{
    "packId": "<id>", "revision": "<revision>",
    "url": "/v1/packs/<id>/<revision>/manifest.json",
    "sha256": "<hosted manifest SHA256>", "bytes": 13060
  }],
  "objects": [{
    "url": "/objects/<SHA256>.pmtiles", "sha256": "<SHA256>", "bytes": 825559
  }]
}
```

The catalogue ETag is SHA-256 of its actual serialized bytes and its cache policy is `public, max-age=0, must-revalidate, no-transform`. Pack manifests are immutable and verified against catalogue length/hash on each read. The Worker checks their component references against the catalogue. Storage keys were `objects/<hash>.<extension>`, `manifests/<hosted-manifest-hash>.json`, and the final mutable pointer `catalogue/v1.json`; publish the pointer last.

## Limits carried by the client

Each manifest and catalogue is capped at **256 KiB**; a catalogue holds at most 256 pack revisions and 1,024 object references, and each manifest has 1–128 components. A nationwide catalogue needs versioned pagination or sharding before it exceeds these bounds. The client also caps objects at 64 GiB, 1,024 components and 512 GiB of logical bytes per pack.
