# Hosted download and storage core

Implementation-only handoff, 2026-11-01. This adds domain/IO code under the four reserved download directories. It does not modify the fixture installer, existing pack types, Gradle files, Android manifest, renderer, UI, scheduler or server. Parent owns section-boundary sloop; no reviewers/subagents were started by this implementation task.

## Entry points and ownership

- Shared: `HostedCatalogue.parse`, `HostedManifest.parse`, validated `ObjectRef` and `ManifestRef`.
- Android/JVM: `OriginHttpTransport`, `HostedMetadataClient`, `DownloadStore`, `DownloadControl`, `PackLease`.
- Create one application/service-owned store in a **dedicated private directory**, not the existing fixture directory. The owner holds an OS file lock until `close()`; a second process or instance fails rather than racing. Recreate after closing the old owner or after process death. This is not an Activity-owned job or singleton tied to Compose.
- `install()` dispatches blocking work to `Dispatchers.IO` and checks coroutine cancellation. All other APIs, including constructors, metadata fetches, recovery, acquire, usage, deletion and `installBlocking()`, are **synchronous IO APIs**: call on an IO executor. Operations serialize through the store. Downloads are deliberately sequential; one writer per hash and one install transaction at a time.
- Progress callbacks run on the IO caller. They must be short, should enqueue immutable progress for observers, and must not mutate the store. Reentrant installs/deletes/GC/close are rejected. Pause/cancel controls are thread-safe and do not need the store monitor.
- Production HTTP accepts a configured trusted HTTPS origin only, disables redirects and requests identity encoding. It uses 15-second connect/read timeouts (configurable 1–60 seconds). Test HTTP requires an explicit constructor flag and literal loopback IP; there is no cleartext manifest change or global bypass. Cancellation is checked between bounded reads/hash chunks; a blocked network read may take the configured timeout to return.

Fetch a fresh catalogue through `HostedMetadataClient.catalogue()`, select a catalogue entry, then call `manifest(catalogue, entry)`. The client verifies exact hosted-manifest byte count/hash and catalogue object allowlisting before returning it. Do not accept a remotely supplied standalone manifest directly into the store without this step. The store also accepts already trusted local/test manifests. No catalogue cache is implemented, so no stale conditional-cache behavior is implied.

## Validation and readiness

Metadata is capped at 256 KiB before parsing, strict UTF-8, maximum nesting 64. Schema versions must be supported. Identities, object URLs/extensions, lower-case SHA-256, positive integer sizes, bounding boxes, unique component identities, catalogue identities, declared totals, source references and delivery mode are checked. Limits are 64 GiB per object, 1,024 components and 512 GiB of logical component bytes per pack.

Hosted component metadata must equal the corresponding fixture metadata, with only historical `localPath` replaced by `url`. Historical paths are never opened or resolved. The exact original hosted JSON is persisted, hash-addressed. The complete nested fixture JSON is also accessible as `sourceManifestJson`, including unknown provenance, coverage, licence caveats, compatibility and dependency fields. `fixtureManifestSha256` identifies the publisher's original fixture bytes; this core cannot recreate or verify that original byte hash by reserializing the nested fixture.

`fixtureProjection()` is a convenient existing `PackManifest` projection; **do not persist that projection as the canonical manifest** because its parser discards unknown fields.

A stored pack means all objects passed size/hash verification. `StoredPack.dataStored` is true, while `nativeRenderReady` is always false in this core. Known storage formats are not evidence of renderer codec/schema/style support. Publisher readiness and dependency completeness are reported separately. The current Anchorage fixture remains not renderer-ready here, regardless of having been hosted or downloaded. App-owned binding, glyph/sprite/style verification and a cold offline renderer test must establish readiness for its exact renderer/version and revision; preserve the original publisher declaration.

## Durability and resume

The private directory contains:

| Directory | Purpose |
| --- | --- |
| `objects/<sha256>` | Verified immutable content; hash alone deduplicates across packs and allowed suffixes. |
| `staging/<sha256>.part/.state` | Partial bytes and bounded binary identity/ETag/durable-offset/state journal. |
| `manifests/<hosted-sha256>.json` | Exact canonical hosted metadata. |
| `revisions/<packId>/<revision>` | Immutable revision-to-manifest identity receipts. |
| `active/<packId>` | Atomic current installed-manifest pointer. |
| `jobs/<packId>` | Pending manifest and running/paused/cancelled/failed intent. |

Writes use 64 KiB buffers. Every 1 MiB and at stopping/completion, the partial file is fsynced **before** atomically replacing its offset journal. Progress reports durable bytes, at most once per 200 ms after checkpoints plus a final event. A crash may discard an unjournalled tail; it cannot advertise that tail as durable. Recovery changes interrupted RUNNING jobs to PAUSED. Explicit pause and cancel survive reopening. Cancellation retains partial data; `discardJob()` is the explicit release/reclaim action. Calling install again is an explicit retry/resume, including cancelled jobs.

Resume sends Range from the durable offset and the exact strong SHA-based If-Range validator. A 206 must have the exact requested start, expected final byte/total, remaining Content-Length and ETag before append. Encoded, mismatched, overlapping, truncated and oversized responses fail. A 200 validates its full length/validator and durably resets the partial before writing. A 416 accepts only a complete, freshly hash-verified local file; otherwise it restarts from zero once, with a bounded repeated-416 failure. Final hash failures clear partial bytes to permit a safe explicit retry.

Verified data is atomically moved on the same filesystem, with file and directory fsync. There is no copy fallback if atomic moves or directory sync are unsupported. Only after **all** objects verify does the store atomically replace the active pack pointer. A failed update retains the old installed pointer. Newly downloaded objects remain pinned by the pending job for retry.

Recovery removes abandoned atomic-write temps, unreferenced object/partial files and unreachable manifest writes; it retains revision identity receipts and their small canonical metadata even after deletion, preventing a later reuse of the same revision with changed bytes. A completed pointer with a leftover job is reconciled as installed. A promoted object with leftover partial metadata is reconciled by rehashing. Corrupt referenced journals/manifests/installed objects fail closed without deleting the reference graph; automatic media-corruption repair is not implemented.

These are host-tested file/crash ordering guarantees. Actual Android filesystem/power-loss behavior still needs device fault testing. Injected exceptions and reconstructed objects do not simulate physical storage controller failure.

## Leases, deletion and accounting

Use `acquire(packId)` before giving files to any renderer, parser retaining file handles, or memory mapper. Keep the returned `PackLease` until those readers have fully stopped and released their handles. Lease counts span packs and revisions within the owner. Deletion/update cannot unlink leased objects; references from every installed pack and pending job also pin them. Close is rejected with outstanding leases. Lease close releases its references; call `collectGarbage()` afterward to reclaim newly unreferenced bytes.

The bare `StoredPack` returned by install is an installation result, **not a lifetime lease**. Always acquire a lease for long-lived consumption. The owner lock prevents another process from opening an independent store while readers are leased. Reader leases do not survive process death because those readers no longer exist.

`usage()` reports logical installed component bytes, unique object file lengths, actual partial file lengths, retained old/leased object bytes, reclaimable object bytes, metadata bytes, usable filesystem bytes and the configured safety reserve. Retained-old and reclaimable values are subsets of unique bytes, not additional totals. Logical bytes may count a shared object more than once; unique bytes never do. These are actual file lengths, **not block-allocation measurements** (`st_blocks`) or a promise about flash usage.

Preflight checks new unique remaining bytes against current filesystem usable space minus reserve; current used space already includes old revisions, other jobs and partials. Metadata writes have additional headroom checks, and streaming rechecks available space. Same-filesystem rename avoids a second object-sized copy. The default reserve is 16 MiB. A different application consuming space concurrently or a real ENOSPC can still interrupt a write; the atomic/offset ordering preserves the last durable state. No hard quota or eviction policy is implemented.

## Existing InstalledPack seam

Within an IO operation:

1. Acquire a lease and retain it for the consuming map's lifetime.
2. Read `lease.pack.manifest.fixtureProjection()` for the existing `PackManifest` constructor argument.
3. Supply `lease.pack.files` directly as the component-id → private File map. Never construct paths from the historical fixture `localPath`.
4. Parse DOC tracks/huts through the existing `DocFeatures` helpers when those components exist. Their input size/memory policy and absent-feature UI remain app integration concerns.
5. Construct the existing `InstalledPack` with that projection, file map and parsed records. Keep `lease.pack.manifest.originalJson` / `sourceManifestJson` available for coverage, provenance and compatibility details omitted by the projection.
6. Bind the app's local style/dependencies separately. Do not convert storage completion directly into a renderer-ready claim.
7. Release the lease after renderer teardown, then collect garbage on IO.

The fixture importer is unchanged. An eventual repository adapter should choose between bundled and hosted installed packs explicitly and own both scheduling and reader lifetimes. Do not point this store at the fixture importer's directories.

## Verification and remaining integration

Executed with JDK 21 at `$HOME/.local/share/bushline/jdk21` and SDK `$HOME/Android/Sdk`:

```sh
JAVA_HOME=$HOME/.local/share/bushline/jdk21 \
ANDROID_HOME=$HOME/Android/Sdk \
./gradlew :shared:jvmTest :androidApp:testDebugUnitTest \
  -Pkotlin.incremental=false -Pkotlin.compiler.execution.strategy=in-process --console=plain
```

The first concurrent build encountered Kotlin's already-registered incremental cache error. Running compilation in-process with incremental compilation disabled avoided that shared-cache collision; no build file was changed.

New tests: 5 shared validation tests and 26 Android plain-JVM tests. Existing tests also run: totals 22 shared and 39 Android, no failures in the successful run.

Covered: real loopback HttpURLConnection transfer and pause/resume across store recreation; injected fresh transfer; ignored Range 200; bad 206 offset/total/length/ETag/encoding; wrong full hash; premature EOF; complete and corrupt/incomplete 416; repeated-416 bound; changed partial identity; explicit cancel/pause persistence; coroutine cancellation; bounded durable progress; unjournalled-tail recovery; failure before checkpoint replacement; death after object promotion; failure before/after active pointer replacement; shared-object dedupe/deletion and active leases; old revision survival when a second new component fails; immutable revision rejection; space denial without network; exclusive owner enforcement; orphan cleanup; URL/origin/redirect denial; metadata caps and manifest hash verification. Tests use deterministic injected transports and one local HTTP server; none accesses Cloudflare or external networks.

Remaining app work: scheduler/retry/backoff and service lifecycle, durable job presentation, connectivity/power policy, catalogue selection, optional-component selection, renderer adapter and leases, explicit readiness validation, Android/device offline cold-start and physical crash/ENOSPC testing, platform storage-allocation measurement and performance profiling. No renderer, GPS, 3D, battery, APK-size or production-hosting claims are made by these JVM tests.

Review ledger for parent sloop: fixed independent latitude/range validation after a failing shared test; reserved an impossible-in-identity atomic temp suffix so legitimate IDs ending in ".tmp" survive recovery; prevented reentrant callback mutations; reconciled promoted objects/completed job pointers; removed Java InputStream.readNBytes to avoid an unnecessary Android API-level dependency. Section review remains for the parent as requested.
