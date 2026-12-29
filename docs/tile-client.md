# Unified tile client

Implementation handoff, 2026-11-01. The server contract was not edited. No server implementation, reviewer, push or PR was started by this agent.

## Architecture

`shared/tileapi` contains release, TileJSON, archive and cell models; bounded strict UTF-8 parsing; identities, hashes, URL, format/compression, zoom, bounds, cell ordering, source references and source date validation. Unknown TileJSON fields survive in `Layer.original`. Metadata integrity is checked against the exact received bytes, never a reserialized model.

`Tile`, `AreaPlanner` and `DownloadPlan` provide tile-to-cell addressing and simple polygon/zoom selection. Selection intersects the polygon with cells in projected Web Mercator, rather than selecting every cell in its bounding box. Edge contact conservatively includes the cell. Overview selection depends on the requested zooms. Object hashes deduplicate across layers; installed hashes remove transfer bytes; prior hashes provide the removed-object diff. The planner reports exact archive bytes, not viewport tile estimates. The store independently reuses existing verified objects and durable partials.

`MetadataClient` fetches the pointer, verifies each referenced layer, then verifies and validates each index. It publishes one fsynced, atomically replaced snapshot only after the whole graph verifies. Snapshot reopening repeats the layer/index integrity checks. Refresh failure retains the existing snapshot. Calls are synchronous IO APIs. Conditional pointer GET is not implemented; refresh requests the pointer normally.

`TileRuntime` owns the production transport, metadata state flow, area store and MapLibre HTTP client for the process. Metadata, installed areas and live response cache use distinct directories. No API origin is configured by default. The bundled Anchorage fixture and imagery continue to use their original local file path.

## Resolution and rendering

The pinned 13.7.1 AAR exposes `org.maplibre.android.module.http.HttpRequestUtil.setOkHttpClient(okhttp3.Call.Factory)`. This was verified from its compiled API and exercised on Android 16.

The application interceptor precedes OkHttp's response cache. For a validated tile request it:

1. Checks installed releases of that layer, requested release first, then publication date descending.
2. Looks up its overview or containing cell. Missing cells and zooms above an available cell's maximum yield an empty 204 response. An unavailable archive permits another installed release to answer.
3. Reads the PMTiles body using the existing `PmTilesIndex`, while the area store holds reader leases. Files and handles do not outlive this request. An absent tile within an installed archive yields 204.
4. Decompresses installed gzip MVT before returning it to MapLibre.
5. On a local miss, requires the runtime's connectivity policy, then uses OkHttp with a separate 128 MiB evictable disk cache. Network gzip is explicitly requested and decoded after the cache, so cached and fresh compressed responses have the same renderer-facing bytes.

Unknown origins are rejected. Redirects are disabled. Offline misses cannot reach DNS or a socket through this client. What they are answered with is in [offline-idle.md](offline-idle.md). Cached live responses are not installed coverage and are not used as an offline-area guarantee.

**Native reachability:** `TileHttpHookTest` observed zero interceptor calls with `MapLibre.setConnected(false)`, then calls after `setConnected(true)`. Consequently production overrides native reachability to true and enforces connectivity inside the interceptor. Setting MapLibre disconnected is not a valid way to enable local HTTP-backed tiles. The bundled fixture's file URLs remain independent of this distinction.

`LayerSources` builds TileSets and source JSON with absolute tile URLs, tile size, zooms, bounds and attribution. Existing style source IDs bind `osm`, `topo50` and `aerial`; the vector style accepts the tested Protomaps 4.15.2 schema. Glyphs, DOC overlays and paint remain local/current. No new screens or visual design were authored.

## Atomic areas and storage

`AreaStore.install(id, revision, plan, verifiedRelease, check, progress)` validates the plan's objects against the verified metadata snapshot. It creates an internal area receipt containing that snapshot and the selected object references. Internal receipts are not server manifests and are never fetched from the network.

The existing `DownloadStore` handles these receipts using the same transfer/journal/active-pointer code as before. `HostedManifest` remains the historical internal store type, now with an `areaVersion: 1` receipt variant. The area variant does not synthesize an Anchorage `PackManifest` or confer render readiness.

Layout under private `tile-api/`:

- `metadata/verified.json`: last fully verified metadata graph.
- `areas/objects/<sha256>`: immutable verified PMTiles, shared between areas and revisions.
- `areas/staging/`: durable partials and offset/validator journals.
- `areas/manifests/`, `revisions/`, `active/`, `jobs/`: exact internal receipts, immutable identity history, atomic active pointers and resumable intentions.
- The independent `cacheDir/live-tiles/` contains evictable HTTP responses.

Object routes use `/v1/o/<sha256>.pmtiles`. Existing SHA ETag, Range/If-Range, response-length checks, fsync-before-offset checkpoints, final verification, atomic pointer publication, failed-update retention, owner lock, space reserve, pending-job pinning, leases and GC are unchanged. Area metadata publishes in the same receipt as the object set. Delete removes an area's pointer; other areas, pending jobs and readers still pin their hashes.

All area/store calls must run off the main thread. `DownloadControl` can pause/cancel from another thread; call install again to explicitly retry/resume. Acquire/resolve rehashes objects through the existing store. This is conservative and potentially expensive; no rendering performance claim is made.

## Migration

`bushline.apiOrigin` replaces the old build property and BuildConfig field. Bare HTTPS is accepted. Only debug builds can additionally configure literal `http://127.0.0.1:8088`; use the documented adb reverse outside the app. Release task graphs reject that cleartext setting. No deployed origin is committed.

`HostedCatalogue`, `ManifestRef`, `HostedMetadataClient` and their catalogue HTTP route are absent from production sources. Historical metadata implementations live in test sources to preserve storage regression coverage. Existing fixture pack receipts and the bundled fixture stay readable in their separate `pack-store`; they are not imported as unified area coverage. No production catalogue requests occur.

The old repository retains fixture library/reader behavior and a manifest-injection test seam. Existing download UI regression tests inject historical fixture metadata rather than fetching a catalogue. Production metadata refresh is owned by `TileRuntime`.

## UI handoff

Opus owns the remaining UI binding. These are APIs/state, not a proposed screen design:

- Observe `graph.tiles.release: StateFlow<VerifiedRelease?>`; each index supplies source/licence/date/resolution metadata and available layer zooms. `origin == null` means no live server is configured. Call `refresh()` explicitly to refresh metadata.
- Area selection supplies `List<Point>` for one simple polygon, an `IntRange`, and selected `CellIndex` values to `AreaPlanner.plan`. Supply `areas.installedHashes()` and prior area hashes for exact transfer bytes and update differences.
- Confirmation calls `areas.install` on IO with a durable area ID and a new immutable revision ID. Bind `TransferProgress` to progress; use `DownloadControl.check` as its check callback. Bind pause/cancel/retry/discard to the existing store controls and pending receipts.
- `areas.store.installedIds()`, `installedManifest()`, `jobs()`, `durableBytes()` and `usage()` expose synchronous state; the UI owner must publish these through its serial IO/state flow. `areas.delete(id)` removes an area. `acquire(id)` supplies a lease where a long-lived reader needs one.
- Replace the historical Packs catalogue rows and downloaded-pack selection with area receipts. No fabricated available-area row is exposed by the old catalogue UI.
- The map's existing pack frame, coverage mask, crosshair trust labels and credits panel still describe the Anchorage fixture. They must bind to the selected unified source/area before presenting nationwide browsing as navigation coverage. TileJSON attribution is wired to source metadata, but the custom credits panel must display it (the app hides MapLibre's default attribution control).
- Do not equate an installed receipt with offline-render readiness: retain source/style/codec compatibility checks and local glyph/sprite requirements.

## Test evidence

JDK 21 and the existing Android SDK pins were used. Fixture objects were restored using `scripts/fetch-fixture.sh`; the ignored imagery object was restored locally. Neither was committed.

Required host tasks: `:shared:allTests :androidApp:testDebugUnitTest :androidApp:lintDebug :androidApp:assembleDebug --console=plain`.

The test suite includes shared parsing/address/bounds/overview tests; Android metadata hash/size/coordinate rejection and persisted reopening; polygon dedupe/update differences; area install/update/delete with leases; interrupted update retention; area receipt pause/reopen/Range resume/corruption; requested-release/newest fallback; known-empty and unavailable overview behavior; installed/network/cached gzip MVT; origin validation; and cache separation. Historical store transfer, recovery and crash-order tests remain enabled.

`FakeRelease` uses MockWebServer and generated PMTiles overview plus three cells per AVIF, PNG and gzip-MVT layer. The tiny raster payloads are valid encoded images. It serves metadata, hash objects and If-Range resume without Rust. `TileApiFixture` is a device-side loopback fixture with a generated single-cell PMTiles containing an actual bundled AVIF tile.

Device selection: Gradle `ANDROID_SERIAL=emulator-5554`; no device driving outside the test runner. Targeted classes: `TileAreaRenderTest`, `TileHttpHookTest`, `OfflineMapSmokeTest`, `AvifRenderProofTest`, and the preserved `PackDownloadEndToEndTest`.

Final combined Gradle run succeeded (46 s reported by Gradle): shared JVM **65/65**, shared Android-host **62/62**, Android JVM **127/127**; lint and debug assembly pass. Lint reports the two existing `UsableSpace` warnings and two version-catalog warnings for the added pinned OkHttp dependencies. All **6/6** targeted emulator tests pass: reopened-area AVIF/zero-network-policy plus exact live HTTP bytes; disconnected HTTP hook behavior; bundled offline smoke; both existing AVIF pixel/registration proofs; and historical fixture pause/resume/render/delete. The final instrumentation selection was passed with `-Pandroid.testInstrumentationRunnerArguments.class` listing the five classes above. No performance or battery result is asserted.

## Contract questions and local limits

- The contract does not specify maximum zoom. This client currently uses 0–26, matching the existing PMTiles Hilbert implementation's safe integer range. Higher zoom publications need a coordinated decision.
- Existing store objects are capped at 64 GiB. Individual network metadata caps are exactly 256 KiB and 8 MiB. An internal aggregate metadata/area snapshot has a 64 MiB local limit; very large multi-layer releases need lazy/per-layer persistence rather than this eager graph.
- Release publication dates currently accept UTC ISO timestamps ending in Z. Other RFC3339 offsets are not implemented.
- Gzip tile expansion has a 32 MiB local cap. Directory decoding retains the existing PMTiles index implementation; malicious archive hardening beyond its current checks has not been independently reviewed here.
- Overview metadata is allowed to cover a subset of the layer's zooms strictly below cellZoom, including overview-only layers whose maxzoom is below cellZoom. The contract gives no explicit requirement that archive zoom bounds be densely populated.

## Known gaps

- The UI handoff above is necessary before the old Packs UI can manage unified areas or honestly present nationwide coverage. No new design was authored.
- The device area proof reconstructs store/metadata owners, then renders the installed AVIF cell with zero network-policy calls and zero added server requests. It is not a process-kill/cold-Activity proof.
- Actual airplane-mode automation was attempted, but Android's UiAutomation shell bridge failed with `IllegalStateException: Not connected!`. That attempt is not counted as a passing airplane-mode test. Offline policy enforcement is separately asserted.
- The device live proof checks exact tile bytes through the real HTTP client. A native live-style swap test was attempted but its request was cancelled; native live rendering remains unproven by this test.
- Polygon holes, self-intersection normalization and antimeridian wrapping are not supported. Bounds are validated; selection accepts one nonzero-area ring.
- No background-transfer guarantee, production server test, physical storage fault test, broad hardware codec qualification, battery measurement or nationwide build exists in this evidence.
