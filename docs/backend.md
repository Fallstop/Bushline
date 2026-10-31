# Map serving backend

Implemented under `server/`: a Cloudflare Worker with a private R2 binding, explicit publication preparation, and local R2 tests. The existing Docker geospatial pipeline remains responsible for preprocessing. No UI, native code, cloud resource, account, key or deployment was changed by this work.

**Not publicly released.** The repository and Anchorage artifacts currently have private distribution. This API is deliberately a **public licensed map catalogue once approved and deployed**; it has no user authentication. Do not enable a public route, workers.dev, preview URL, R2 public access or r2.dev for these artifacts yet. Source notices, redistribution review and the DOC licence-badge ambiguity remain public-release gates. Keep the underlying bucket private even after the Worker is released.

## Local setup and verification

Run from `server/`, with Node 24+ and pnpm (tested Node 24.13.1, pnpm 11.28.4):

```sh
cd /home/fallstop/Documents/projects/Bushline/server
pnpm install --frozen-lockfile
pnpm typecheck
pnpm test
WRANGLER_SEND_METRICS=false pnpm bundle
```

`bundle` runs **Wrangler deploy --dry-run**, producing ignored `.build/` files without deployment. Tests run the serving Worker in Cloudflare's workerd runtime and use real local R2 storage, not a mocked bucket. Separate Node tests exercise the disk verifier and publisher against Miniflare R2, including persistence across runtime restarts. No Cloudflare login is required for these commands.

Restore the six private artifacts using the process in [map-fixture.md](map-fixture.md), if absent. Preparation fails if any are missing or corrupted; it never downloads replacements. Then:

```sh
# Verify only: no output files, R2 writes or network acquisition.
pnpm prepare-publish --input anchorage.publication.json --dry-run

# Create a NEW stage directory and import into local R2 only.
pnpm prepare-publish --input anchorage.publication.json \
  --stage .staging/anchorage-1 --local

# Serve the same persisted local bucket on loopback.
WRANGLER_SEND_METRICS=false pnpm dev
# In another terminal:
curl -i http://127.0.0.1:8787/v1/catalogue
curl -I http://127.0.0.1:8787/objects/bd81057e7754c7dfbe4863e2836f24b5234cb32c6f0e9c9618c61b80b3b1ff49.pmtiles
curl -i -H 'Range: bytes=100-199' \
  http://127.0.0.1:8787/objects/bd81057e7754c7dfbe4863e2836f24b5234cb32c6f0e9c9618c61b80b3b1ff49.pmtiles
```

Stop dev before further local imports. Local state is ignored under `server/.wrangler/state/v3/`. To use another state directory, pass the same `--persist-to DIRECTORY` to preparation and `pnpm dev --persist-to DIRECTORY`. The local importer uses the pinned Miniflare `resourcePersistencePath` API and the same bucket identity as Wrangler; the legacy `r2Persist` option is not used. Its temporary loopback-only PUT handler exists only inside the importer process and is not part of the serving Worker.

Stages are never reused or overwritten: choose a new directory for each preparation. `--stage` alone creates files without importing. With neither `--stage` nor `--local`, preparation is a dry run. `--local` requires a stage and cannot combine with `--dry-run`. There is deliberately **no remote-upload switch**.

## HTTP contract for Android

Only `GET` and `HEAD` are accepted; other methods return `405` with `Allow: GET, HEAD`. Responses use UTF-8 JSON for metadata. URLs are case-sensitive; query strings, percent-encoded paths, unsupported suffixes and unknown routes return `404`. There is no URL proxy, upload endpoint, arbitrary bucket listing or public access to internal R2 keys. Native clients need no CORS; browser cross-origin access is not configured.

| Route | Meaning |
| --- | --- |
| `/v1/catalogue` | The published snapshot of pack revisions and object allowlist. Mutable, revalidate before reuse. |
| `/v1/packs/<packId>/<revision>/manifest.json` | An immutable prepared hosted manifest, only if referenced by the current catalogue. |
| `/objects/<64-lowercase-hex-sha256>.<extension>` | An immutable artifact, only if referenced by the current catalogue. |

IDs and revisions match `[a-z0-9][a-z0-9._-]{0,95}`. Allowed object extensions: `pmtiles`, `geojson`, `json`, `txt`, `png`, `webp`, `pbf`. Fixture format `text` maps to extension `txt`. Object filenames, SHA-256 and lengths come from the verified publication record. R2 multipart ETags are **not** SHA-256 identifiers.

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

The catalogue ETag is SHA-256 of its actual serialized bytes and its cache policy is `public, max-age=0, must-revalidate, no-transform`. Pack manifests are immutable and verified against catalogue length/hash on each read. The Worker checks their component references against the catalogue. Storage keys are `objects/<hash>.<extension>`, `manifests/<hosted-manifest-hash>.json`, and the final mutable pointer `catalogue/v1.json`.

## Restricted publication workflow

`server/anchorage.publication.json` explicitly names the one fixture and all six approved artifacts. `repositoryRoot` resolves relative to the command's working directory; fixture/artifact paths resolve under that root. For additional revisions supply additional `fixtures` entries. No directory scanning, globs, network fetches, implicit raw inputs or bucket discovery occurs.

Preparation verifies every supplied component filename, extension, declared size and streaming SHA-256; rejects missing/extra artifacts and duplicate identities; preserves the fixture; then copies artifacts and writes prepared manifests. It verifies staged copies again. `plan.json` records exact storage keys, hashes, lengths and local paths for operator review. It is a staging receipt, not a remotely executable manifest. The CLI does not accept arbitrary plan files for publication.

Local publication re-verifies the whole stage before any bucket write. Uploads stream with known Content-Length and R2's SHA-256 checksum validation. Existing immutable objects must have matching size and stored SHA-256 checksum; otherwise publication fails. New writes are create-if-absent. It writes every artifact and manifest before replacing the catalogue with a conditional write against the prior pointer ETag (or create-if-absent). Concurrent conflicts fail; rerun with a fresh stage. A failed run may leave unreachable immutable objects, but must not advertise incomplete data.

A new catalogue snapshot must retain all previously published pack revisions and objects. Changing provenance or any hosted-manifest bytes under an existing pack/revision is rejected. Publish a new revision and include older fixture inputs in the snapshot. Garbage collection, emergency takedown/purge and revision retirement require a separate reviewed operator procedure; immutable cached files cannot be recalled by deleting a pointer.

## Production configuration and deployment (not executed)

`server/wrangler.jsonc` contains a deliberately non-production bucket placeholder, no account ID, no routes, `workers_dev: false`, and `preview_urls: false`. The binding name **MAPS** is real code configuration; `replace-with-approved-private-map-bucket` is explicitly a placeholder, not an existing resource. Local R2 uses that literal identifier only for local storage.

After publication approval and account/bucket provisioning by the owner:

1. Copy `wrangler.jsonc` to `wrangler.production.jsonc` inside `server/`. Set `account_id` to the actual Cloudflare account ID and `r2_buckets[0].bucket_name` to the actual private bucket. Keep `binding: MAPS`. Configure the approved domain with `routes: [{"pattern":"<actual-map-hostname>","custom_domain":true}]` only at the public-release gate. Do not put placeholders into a deployment. Use an owner-provided least-privilege API token or Wrangler login outside the repository; no runtime secret is required for the R2 binding.
2. Prepare the complete intended snapshot locally using `--stage` without `--local`; review the plan, source notices and rights. **Remote artifact publication is not implemented in this change.** A reviewed operator/uploader must implement the same size/hash/checksum, immutable create-if-absent, old-revision retention and catalogue-last conditional-write contract before this can become a populated production service. Do not bulk-copy a directory or upload the catalogue first. Large multipart upload support is also outstanding.
3. Verify configuration and build locally, then deploy only when explicitly authorized:

```sh
# From server/, once a REAL production config has been completed:
WRANGLER_SEND_METRICS=false pnpm exec wrangler deploy \
  --config wrangler.production.jsonc --dry-run --outdir .build/production

# Future authorized deployment; NOT run during implementation:
pnpm exec wrangler deploy --config wrangler.production.jsonc
```

4. Verify the approved origin's catalogue, manifests, exact ranges and end-to-end hashes before configuring Android to use it. Repeat a resume test through the actual CDN and ensure no transformation/compression changes the byte representation. Keep R2 direct/public access disabled so the allowlist cannot be bypassed.

Unresolved: actual Cloudflare account/bucket/domain, provisioning and scoped credentials, production quota/budget decisions, remote uploader, monitoring/alerting and public redistribution clearance. No resources or credentials were created and no remote upload/deployment was attempted. The service will return `503` until a valid catalogue exists.

## Limits, streaming and measured verification

Each input/hosted manifest and catalogue is capped at **256 KiB**. A catalogue holds at most 256 pack revisions and 1,024 object references; each manifest has 1–128 components. This is a deliberately small first deployment; a nationwide catalogue needs versioned pagination/sharding before exceeding these bounds. Sizes must be non-negative safe integers. Binary map bodies do not have that metadata-size cap.

The Worker reads bounded metadata, uses R2 `head`, and returns the R2 `get` body stream directly. It never buffers or hashes whole map archives per request. R2's internal ETag and version guard the head/get race; the published SHA-256 remains the client identity. Serving trusts the restricted publisher and bucket writer permissions for binary integrity. Clients still verify the final full-file hash. Failed conditions/HEAD avoid fetching map bodies. There is no in-process whole-pack cache, Cache API copy or upstream fetch.

The importer hashes through file streams and uploads file-backed streams with known length, without loading whole archives into JavaScript memory. Only metadata JSON is buffered. Local import uses single-object puts; production multipart transfer, very large archives and high concurrency have not been validated. Disk staging requires an additional copy of the selected artifacts. Streaming is a design property here, **not a measured peak-memory or throughput claim**.

Verification on 2026-11-01:

- TypeScript checks for both Worker and Node tooling; Worker bundle dry run.
- 27 workerd/R2 HTTP tests: full/partial bytes, inclusive offsets, suffix/open-ended/clamped ranges, unsatisfiable and malformed/multiple ranges, strong/weak/date If-Range behavior, HEAD, missing/private objects, conditions, bounded/corrupt metadata, manifest references, and resumed SHA-256 reconstruction.
- 7 publisher tests against local R2/disk: dry-run, correct import/idempotence, corrupted size/hash, missing/extra explicit artifacts, false readiness, changed staged bytes, immutable conflict, pointer-last failure and persistence after reopening the runtime.
- Actual Anchorage import plus Wrangler loopback HTTP smoke: all **6 objects / 8,736,681 bytes** reconstructed from two ranges per object, all six SHA-256 values matched. Hosted manifest remained not integration-ready. The dev process was stopped afterward.

The local smoke caught and fixed a Miniflare persistence-option change that in-memory tests alone did not detect; the regression now has a restart test. Self-review also corrected conditional-error cache headers and verified that no published SHA identity comes from R2's ETag. The workerd oversize-body cancellation test may print a `reader canceled` diagnostic; Node dependencies may print a `punycode` deprecation warning. Neither is reported as a production benchmark.

No global latency, bandwidth cost, memory, battery, device-rendering or production-availability claim is made. Parent-owned sloop review and publication remain outstanding; no subagents, commits, pushes or PRs were created for this implementation.

## Verified upstream references

Current documentation and package metadata were checked on 2026-11-01. Exact direct dependency pins and transitive integrity records live in `server/package.json` and `server/pnpm-lock.yaml`. The current Cloudflare guide uses `@cloudflare/vitest-plugin`, not the superseded pool package. Pinned versions: plugin 1.4.11, Wrangler 4.156.0, Miniflare 5.20261023.3-beta (the Wrangler/plugin version), Vitest 5.0.5, TypeScript 7.0.2, Workers types 5.20261031.1, tsx 4.23.15 and Node types 26.6.6. pnpm allows only the required esbuild/workerd install scripts; the dated Workers types package has an explicit release-age exception.

- [Cloudflare Workers Vitest setup](https://developers.cloudflare.com/workers/testing/vitest-integration/write-your-first-test/): current plugin configuration and real Worker entrypoint tests.
- [R2 Workers API](https://developers.cloudflare.com/r2/api/workers/workers-api-reference/): streaming bodies, ranges, checksums and conditional writes.
- [Wrangler configuration](https://developers.cloudflare.com/workers/wrangler/configuration/): R2 binding and route configuration.
- [Cloudflare workers-sdk](https://github.com/cloudflare/workers-sdk): installed Wrangler/Miniflare source verified for shared local persistence and known-length uploads.
