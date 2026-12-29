# National DOC tracks, huts and campsites (W1)

Workstream W1 of [production-plan.md](production-plan.md), 2026-11-03. The national DOC data now travels with a tile API release as a dataset, is kept offline on the device, and reaches the app through `AppGraph.doc`. The 23-track Anchorage demo stays only as the fallback for a device that has never fetched a release with DOC data. *Superseded 2026-11-03: the demo and its fallback were retired; a device without a release has no DOC data (see [offline-areas.md](offline-areas.md#demo-pack-retirement-2026-11-03-branch-t3retire-pack-from-main-3a9c39f)).* Nothing was published to the live store; the [publish recipe](#publish-recipe) is for the data steward.

## Snapshot `doc-2026-11-03`

`tooling/maps/doc_national.py snapshot` fetched the three public ArcGIS FeatureServers in one sequential pass with a 1 s pause between requests: 22 requests between 06:10:19Z and 06:11:03Z. Each layer pass requests the layer and item metadata, the count, the IDs, the GeoJSON pages (`outSR=4326`, `outFields=*`, `geometryPrecision=6`, ordered by `OBJECTID`, page size = `maxRecordCount` 2000), then the IDs and layer metadata again. The snapshot fails if the pages do not return exactly the listed IDs or the source changed in the meantime. `tooling/maps/lock/doc-2026-11-03.json` pins every response's URL, fetch time, bytes and SHA-256, along with the item licence evidence, counts and output hashes. Raw pages (8.0 MB) and outputs are in the ignored `data/doc-national/`.

| Layer | Source features | Pages | Published | GeoJSON | gzip object |
| --- | --- | --- | --- | --- | --- |
| Tracks | 3,264 | 2 (4,356,808 + 2,738,501 B) | 3,257 (139,571 vertices) | 9,495,243 B | 1,405,591 B |
| Huts | 963 | 1 (685,408 B) | 953 | 1,106,107 B | 85,247 B |
| Campsites | 328 | 1 (370,172 B) | 327 | 596,567 B | 37,772 B |

- Both track pages are byte-identical to the lead's earlier probe in `/tmp/bl-doc/` (same SHA-256), so the source did not change between the probe and the snapshot.
- Six decimals is about 0.1 m, much finer than DOC's stated capture accuracy. Full precision made the tracks file 11.3 MB rather than 9.5 MB.
- **Duplicates.** DOC lists 18 assets twice (7 tracks, 10 huts, 1 campsite): the same FlocID with identical geometry, a different GlobalID, and sometimes a few more filled-in characteristics. The normaliser keeps the record with the most non-null fields, then the lowest OBJECTID, and lists the dropped GlobalIDs in the lock. A FlocID whose copies have different geometry still fails the snapshot.
- **Schema.** Features follow the fixture schema in `tooling/maps/doc.py`: `id` `doc:<FlocID>`, and properties `assetId`, `globalId`, `name`, `kind`, `characteristics` (grouped by the same function), `quality`, `rawProperties`, `clipped: false`. Campsites take the hut shape. Output is canonical JSON (sorted keys, compact) with features sorted by `id`.
- **Determinism.** `doc_national.py build tooling/maps/lock/doc-2026-11-03.json` re-verifies the raw pages against the lock and rebuilds the outputs. The rebuilt outputs match the lock's hashes byte for byte. `assemble` gzips at the best level with a zero timestamp. Two separate assemblies (`fixture.sh` and `publish.py`, into different scratch stores and releases) produced the same descriptor SHA-256, `293aa0d2…`.

## Licence and attribution

The three ArcGIS items (`8de802e1…`, `9a10bbf7…`, `c3a9b585…`, owner `DOC_admin`, modified 2026-10-19) carry the same licence text (SHA-256 `b846444b…`, recorded in the lock):

- It links "Creative Commons Attribution 4.0 International" (`https://data.linz.govt.nz/license/attribution-4-0-international/`) and states "You may use this work for commercial purposes. You must attribute the creator in your own works."
- It requires derived maps and reports to "acknowledge the Crown copyright". It asks users to "state when the data or information was acquired and that it may now be out-of-date". Attribution to DOC must be "in written form and not by reproduction of the Department of Conservation emblem or New Zealand Government logo".
- `accessInformation` is "DOC, © Crown".
- The badge image is still `i.creativecommons.org/l/by/3.0/88x31.png`.

**Release gate decision.** The licence statement names and links CC BY 4.0; the 3.0 badge is a stale image beside it. Bushline uses CC BY 4.0. The chosen attribution also meets CC BY 3.0's conditions (credit, licence link, changes indicated), so it holds under either reading. The snapshot tool refuses to run if the text loses the CC BY 4.0 statement or the Crown copyright clause. It records whether the 3.0 badge is still shown.

Attribution string, carried in the descriptor and published as `DocSnapshot.attribution`:

> DOC tracks, huts and campsites: © Crown copyright, Department of Conservation Te Papa Atawhai, licensed for reuse under CC BY 4.0 (https://creativecommons.org/licenses/by/4.0/). Taken from DOC open data on 2026-11-03 and may now be out of date; reformatted by Bushline.

The descriptor's `sources` name the licensor, licence, service and item URLs, acquisition time, DOC's `dataLastEditDate` and the lock. No DOC emblem may be used.

## Transport and client

- **Contract.** Datasets are an additive extension, described in [tile-api.md](tile-api.md#datasets). The pointer gains an optional `datasets` list of verified descriptors. Descriptors name no release, so unchanged data keeps its hash and `DocSnapshot.revision` across releases. Objects are gzip GeoJSON at `/v1/o/<sha256>.geojson.gz`.
- **Compatibility.** `DatasetCompatibilityTest` runs frozen copies of the `a587781` parser and `MetadataClient` (`androidApp/src/test/.../legacy/`) against a release that carries datasets. The old client verifies it without requesting any dataset route. A metadata snapshot can move between old and new builds in either direction. The same test passed against the scratch server.
- **Server.** `assemble --dataset <config>` (and `publish.py --dataset`) validates each GeoJSON file, gzips it, writes it to `dataset-objects/` with the zstd form its builder left beside it ([tile-server.md](tile-server.md#assemble-configuration)), and checks the descriptor against the client rules. The routes reuse the archive validator, Range and cache code. `gc` now sweeps `dataset-objects/` as well.
- **Client.**
  - `MetadataClient` verifies descriptors with the rest of the release and keeps them in `verified.json`. A descriptor it cannot fetch, verify or read is skipped, so a dataset never holds back layer updates.
  - `DatasetStore` (`tile-api/datasets/`) downloads each file as a zstd frame or, where the server answers 404 for that, as the gzip object, whose SHA-256 and size it checks. It unpacks either and checks the content SHA-256 and size. It records the dataset as installed only after every file verifies, re-verifies the files on a cold start, and prunes unreferenced files at startup.
  - `DocRepository` parses on `Dispatchers.IO` and publishes, in order of preference: the current release's snapshot; the last installed one (`demo = false`); the pack demo (`demo = true`). The demo appears only after a stored snapshot has been ruled out. *Superseded: the demo step and the `demo` flag are gone.* A failed download keeps what is shown and is retried on the next metadata refresh.

## Measurements

Host only (Ryzen 9 5900X, JDK 21.0.13, with the nice-19 coverage worker running); no device numbers.

- **JVM parse** (`NationalDocTest`): tracks, huts and campsites together, from strings. Across three Gradle runs, the first parse took 259 ms and 357 ms in the two runs that timed it. Ten warm runs had a median of 195–261 ms (min 123 ms, max 505 ms).
- **Reload from disk** in the app's unit-test JVM: `DocRepository.snapshot` took 196 ms, including reading the 11.2 MB of verified files.
- **Install over loopback** from the scratch server: download, verify, unpack and verify all three files (1.53 MB transferred) took 163 ms.
- **Assembly**: `publish.py` with national OSM and the dataset took 3.5 s in total. Adding the dataset adds 1.53 MB to the store.

Android parse time and memory for the full set are not measured. The national tracks hold 139,571 vertices in `kotlinx.serialization` JSON trees during parsing, so a device check belongs with W2's first device run.

## Publish recipe

For the data steward, the single writer of the live store. Run from a checkout of `main` that includes this branch. `publish.py` and `assemble` come from that checkout, so the coverage worktree needs rebasing before it can pass `--dataset`.

1. **Deploy the server first.** Rebuild and restart the dev server's `tiles` service from this checkout, in its external Compose project. A server built before datasets ignores the new key but 404s the descriptor route. New app builds then skip the dataset and keep their stored DOC data (older builds are unaffected).
2. **Get the outputs.** Either rebuild the pinned snapshot from its raw pages (copy them from this worktree's `data/doc-national/raw/2026-11-03/`, 8.0 MB):

   ```sh
   mkdir -p data/doc-national/raw
   cp -r <W1 worktree>/data/doc-national/raw/2026-11-03 data/doc-national/raw/
   uv run --project tooling/maps --locked python tooling/maps/doc_national.py build tooling/maps/lock/doc-2026-11-03.json
   ```

   Or take a fresh snapshot, which writes a new lock under today's NZ date to commit:

   ```sh
   uv run --project tooling/maps --locked python tooling/maps/doc_national.py snapshot
   ```

   Either way, `data/doc-national/out/<date>/dataset.json` is the assemble config.
3. **Publish the next release** as usual, adding the dataset (`--retain` is the complete retained set):

   ```sh
   tooling/coverage/run.sh publish 2026.11-nz8 --retain 2026.11-nz7 \
     --dataset "$PWD/data/doc-national/out/2026-11-03/dataset.json"
   ```

4. **Verify** with the client rules and over HTTP:

   ```sh
   BUSHLINE_RELEASE_STORE="$HOME/.local/share/bushline/tiles" ./gradlew :shared:jvmTest --tests '*ReleaseStoreTest' --rerun -i
   BUSHLINE_TEST_ORIGIN=http://127.0.0.1:8088 ./gradlew :androidApp:testDebugUnitTest \
     --tests '*DatasetCompatibilityTest' --tests '*DatasetStoreTest' --tests '*DocRepositoryTest' --rerun -i
   ```

   Expect `doc 2026-11-03: tracks 3257, huts 953, campsites 327` and `1 datasets verified`.

**Proof on scratch stores** (loopback port 18093; the live server and store were not touched):

- `fixture.sh` built `2026.11-w1a` without datasets, then `2026.11-w1b` with `--dataset` and `--retain 2026.11-w1a`.
- Served over HTTP: `200`/`206`/`304` on the tracks object, `application/gzip`, no `Content-Encoding`, and an unpacked SHA-256 equal to the lock's. The retained `w1a` has no dataset route (404).
- `ReleaseStoreTest` passed on that store.
- The opt-in client tests passed against the server: the legacy client verified `w1b`, `DatasetStore` installed the national files, and `DocRepository` published 3,257 tracks, 953 huts and 327 campsites with `demo = false`.
- Step 3 ran against a scratch coverage directory with an empty plan queue (`BUSHLINE_COVERAGE_DIR`, `BUSHLINE_DATA_DIR`) and produced `2026.11-w1c`, which `ReleaseStoreTest` verified.

## Open questions

- **Update cadence.** A new DOC snapshot means a new lock and a new release. Nothing schedules it yet.
- **Device cost.** Android parse time and peak memory for the full national set are unmeasured (see Measurements). A streaming parser or a compact binary form is the fallback if the device check is slow.
- **Downloads.** Dataset objects download whole and are held in memory before verification: 1.4 MB today, capped at 64 MiB per file. There is no Range resume for them yet.
- **Revision changes.** `DocSnapshot.revision` changes whenever any DOC file changes, including the huts file. Followed track sections keyed on it will see a new revision then.
