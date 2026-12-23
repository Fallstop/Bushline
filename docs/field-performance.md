# Bushline field performance

December 2026 development measurements. The [field guide](field-guide.md) explains the features and storage compatibility. This page records what ran, which counters changed, and where the measurements stop.

- **Phone** — OnePlus 6T, Snapdragon 845, Adreno 630, Android 13, 60 Hz. The benchmark APK uses R8 and the native MapLibre build. Paired runs use the same ART compilation settings. Thermal status was 0 at the start and end of the reported comparisons.
- **Emulator** — x86_64, API 36. Used for correctness, process interruption, damaged files and network controls. Its GPU timing does not predict phone performance.
- **Browser** — Chromium on Linux. Functional checks cover desktop and phone layouts. GPU measurements use an RTX 3090 and Vulkan. A phone viewport on this desktop is still a desktop GPU.
- **Data** — release `2026.11-nz17`, national Topo50, Topo250 and walking packs. File sizes use decimal MB unless marked MiB. Measurements use local data or a local origin except where stated.

Each comparison has its own control. In particular, the starting point for the renderer is different from the starting point for DOC loading. The percentages cannot be added. The tests here do not measure a full day outdoors, battery life, GPS error or network performance in the hills.

## Starting and moving the map

Two batches per Android build. Discard one launch per batch and take the median of 14 force-stopped launches, keeping the saved camera, disk cache and release data. Memory comes from Android's `dumpsys meminfo` three seconds after the activity starts. The app's first fully rendered map callback can precede later overlays and network updates.

| OnePlus 6T | Earlier DOC and map path | Updated path |
| --- | ---: | ---: |
| Android activity TotalTime | 368.5 ms | 372 ms |
| First fully rendered map from process start | 924.5 ms | 736.5 ms |
| DOC parse | 218.37 ms | 46.73 ms |
| Guide parse | 99.81 ms | 15.42 ms |
| Native heap PSS | 106,646 KiB | 43,940 KiB |
| Total process PSS | 278.6 MiB | 215.9 MiB |

Map readiness improved 20.3% and median process memory fell 22.5%. Activity startup was 3.5 ms slower. This comparison spans several changes to reference data and map loading. It predates the last preview lifecycle and connection recovery edits.

`MapScrollProbe` moved the map two screens per second for six seconds in each direction, then repeated the same route. Across four cached Topo passes at zoom 14, median intervals were 16.49–16.59 ms, p99 was 22.65–23.33 ms and 0 of 3,125 intervals exceeded 33.4 ms. At zoom 10, 3 of 3,134 exceeded that threshold. The probe times MapLibre's finished-frame callbacks on the main thread. These include scheduling delays and do not measure display presentation.

A separate Layers stress test exposed a driver stall. Three native snapshot threads could outlive their sheets. Layer cards and area thumbnails now share one renderer. An interrupted frame finishes before the next request starts. Five seconds of inactivity, memory pressure or leaving the map releases the native renderer. The bitmap cache for layer cards is capped at 2 MiB. The device test alternates sizes, camera modes and colours while cancelling the preceding card.

Moving the panel used to shift the padded camera target and invalidate two images. The previews now use the physical screen centre, rounded to a quarter of a preview pixel. Across four open/close cycles on the phone the number of bitmap writes fell from four to two, with 509,040 bytes cached. After letting the renderer expire, reopening the same view used zero new snapshot threads. One sampling run measured 254,090 KiB process PSS with Layers first open and 235,760 KiB on reopening. These samples include the entire process.

### December build check

The arm64 APK for the OnePlus excluded the instrumentation host. A second cold-start check used two cached coastal views, seven measured launches per view and one discarded launch before each batch. Median time to the map callback was 663 ms over the bay and 662 ms on the coastline. Across the 14 launches, median activity time was 348 ms, first fully rendered map 662.5 ms, DOC parse 45.01 ms and total process PSS 210.7 MiB. A further seven launches of the final standalone APK after the offline map changes were 659–688 ms to the first rendered map, with medians of 667 ms to the map, 355 ms to the activity and 212.3 MiB total PSS. These were unpaired release checks. Use the paired results above for comparisons.

The matching instrumented build ran the fast pans again. Both zoom 14 passes made zero network requests. Each zoom 10 pass made one. The Layers test recorded the same two writes and 509,040 cached bytes across all four open and close cycles.

| Topo zoom | Median intervals on first and repeat pass | p99 on first and repeat pass | Intervals over 33.4 ms |
| --- | --- | --- | --- |
| 14 | 16.51 and 16.52 ms | 22.98 and 23.13 ms | 1 of 1,573 |
| 10 | 16.61 and 16.49 ms | 24.77 and 24.90 ms | 0 of 1,545 |

The arm64 benchmark APK was 22.25 MB, 45.3% smaller than the 40.70 MB dual-architecture APK. Both exclude national data. Bundletool estimated a 10.32 MB compressed download from the unsigned release bundle with locally signed test splits for Android 13, arm64, 450 dpi and en-NZ. That estimate excludes storage after installation and later map downloads.

## Vector Topo

The [renderer log](../toporender/PERFORMANCE.md) covers the changes from `e89c405` through the merge in `5cf4886`. On the OnePlus, [bench-phone.py](../toporender/tools/bench-phone.py) copied 16 MiB of a sparse pack to replay 12 detail and eight overview tiles. The table compares sums of per-tile medians. The 40 full and cropped cell images matched by SHA-256. All of this is the Rust renderer. Phones and the web have since moved to [the one in Blood](../toporender/blood/PERFORMANCE.md).

| Phone replay, change from the earlier core | Detail | Overview |
| --- | ---: | ---: |
| CPU preparation | −22.2% | −30.5% |
| Mesh construction | −42.0% | −43.8% |
| GPU upload bytes | −22.6% | −17.2% |
| Cached draw, quarter width | −9.7% | −32.7% |
| Cached draw, full width | −3.6% | −1.4% |

The phone stayed close to the 60 Hz limit during full map pans with either core. The isolated replay shows where the work was saved. The earlier desktop comparison includes full-width cases that cost more.

The next pass restricts drawing to mesh sections touching the viewport. Against the merged core the replay agreed on 6,870 Topo50 tiles, 17,748 Topo250 tiles, 1,120 stress frames and 29 worker transfers. The browser test used six 1180 × 790 views, four runs per build in alternating order, 36 pan steps per view and a pixel read to wait for the GPU. The sum of the six median elapsed times fell from 19.75 to 14.15 ms and submitted vertices from 26.38 million to 14.21 million. Draw calls rose from 639 to 888 and CPU submission time from 2.2 to 2.4 ms. Each full image was compared separately.

At a missing level the renderer can use another saved level of the same pack. On reconnect, a queued error from the previous connection cannot block a fresh request. Successful late replies stay usable. The browser test switches packs, withholds overview replies, drops the connection and restores it before returning to the overview.

## Search and reference data

The 45,646-place Gazetteer takes 1,067,381 bytes compressed, down from 11,922,066 bytes decoded. On Android the DOC and guide store uses independently readable 64 KiB zlib blocks (BSZ1), with the original data hashes checked on import. Existing plain files remain readable. The fixture fell from 23,660,115 to 5,938,490 bytes. Separate phone replays of 4,537 DOC records and 1,466 guide entries took 40.55 and 15.75 ms, respectively, against 192.60 and 95.05 ms for the earlier readers.

The Android map now requests local DOC vector tiles as needed. The cross-platform check decoded 19,391 tiles through the browser's vector tile decoder and compared 985,786 source vertices and 97,893 feature tags. A repeated offline style test replaced the DOC sources 80 times. Each source cancels its work before the old style is removed.

In Chromium, 16 loads per build alternated in groups of four. The Luxmore Hut and Fiordland test visited 24 views. Median time until a DOC line was visible fell from 459.5 to 305.5 ms. Retained JS heaps and backing stores across the measured page and workers fell from 71.84 to 37.64 MB. This excludes GPU memory and browser overhead. A separate 12-load search run took 261 ms from input to result against 331.5 ms.

## Routes and recordings

Android keeps short routes in the Library index. Larger routes move their exact vertices, heights and times to BRG1 files in blocks of 1,024. The index can be read and edited without decoding the line. A timed 90,000-vertex route with two parts took 6,100,847 bytes in JSON and 616,375 bytes for the new index and geometry together. Across four phone iterations, median index read fell from 329 to 0.63 ms and a metadata edit from 252 to 6.31 ms. Opening the full line then took another 26.8 ms. The GPX round trip checked every vertex and the break.

For following, a conservative bound rejects distant groups of 64 segments before exact projection. Over 55,200 comparisons the selected results matched the exhaustive search. The phone comparison used six runs per build with five samples in each. On a 20,000-point line the median update fell from 19.19 ms to 0.039 ms and p95 from 34.50 ms to 0.044 ms. Preparing the index cost 27.8 ms against 24.2 ms before. A separate 100,000-point run needed about 52 ms to prepare and 0.054 ms per update.

A synthetic eight-hour recording with 7,200 fixes at four-second intervals and four breaks took 5,248,414 bytes as JSON. Binary fix frames and the rebuildable walk index took 932,470 bytes together. Loading the Library summary took 26.52 ms on the first scan and 0.35 ms with a valid index, against a 202.13 ms eager read. This is a storage replay. It makes no estimate of the energy cost of receiving fixes.

## Terrain

Nine national 512 × 512 tiles supplied 2,359,296 pixel checks and 2,531 independent height samples spanning cell joins, datum changes and missing posts. The browser matched all relief pixels and the largest absolute difference in the available height samples was 0.000123 m or less. This is agreement between implementations. Terrain survey error is much larger.

| OnePlus replay | Earlier | Updated |
| --- | ---: | ---: |
| Decode nine tiles | 86.60 ms | 73.32 ms |
| Java allocation during decode | 21.05 MB | 7.49 MB |
| 25,310 height samples | 45.76 ms | 21.78 ms |
| Profile calculation | 6.42 ms | 3.38 ms |
| Render six 384 × 384 shaded views | 1,577 ms | 1,137 ms |

The [native MapLibre build](../tooling/maplibre/README.md) fills missing relief pixels for display. Profile sampling still honours the validity mask. The shaded views matched the Java control. The control allocated 15.16 MB on the Java heap against 3.60 MB with native filling.

## Offline maps

For a 2.7 × 3.0 km central Wellington selection, the Android emulator used the Rust server and national packs. The [address pages](tile-api.md#tile-address-pages) let the client select exact slices of large imagery archives. These figures are payload bytes, excluding headers, metadata, filesystem overhead, other app data and shared walking data.

| Layer | Intersecting archives or Topo ranges | Selected bytes | Tile addresses or blocks |
| --- | ---: | ---: | ---: |
| Aerial | 93,448,882 | 17,549,785 | 961 |
| Terrain | 41,147,387 | 1,375,094 | 12 |
| OSM | 10,471,706 | 1,922,335 | 44 |
| Satellite | 9,955,447 | 368,405 | 16 |
| Topo | 4,020,729 | 4,020,729 | 7 |
| **Total** | **160,293,932** | **25,236,348** | |

This area retained 84.3% fewer payload bytes. Aerial needed 40 metadata pages (98,180 bytes) and 96 payload requests. A larger area or an older server can still use whole archives. The size of a saved area can exceed the transfer when a previous visit already fetched part of it.

- With the network disabled, a cold launch and map browsing issued no origin requests. Restoring connectivity refreshed the release, alerts and pack pointers.
- After a same-length bit flip the check found one damaged part. Repair survived a forced stop and fetched one 76,447-byte range. An independent reader checked all 1,033 tile objects and seven Topo blocks.
- A nested 1.4 × 1.6 km area reused all 12,348,545 bytes. Its 363 tiles and seven Topo blocks verified after deletion of the larger area. A deliberately corrupted Topo pin list was rebuilt locally.
- The browser tests clear the HTTP cache and open a fresh tab offline. Both layouts reopened a 9.22 km routed line and its profile. Separate saved basemap checks covered imagery, OSM, attribution, overlapping areas and replacing a single corrupt tile. With the HTTP cache empty and the network disabled, both layouts opened the local aerial thumbnail and map key.
- A saved web build included 69 files totalling 7,742,607 bytes in the offline inventory, excluding map and search data. Scripts, styles and WebAssembly modules compressed from 6.14 to 1.55 MB with Brotli. Source maps are opt-in for profiling.
- An emulator export with one route and 44 test recordings omitted 28 empty walks. All 17 GPX files passed ZIP and XML checks. The browser recovered three lines and 23 isolated timed positions from that set without skipping any point.

The phone write test held 960 synthetic compressed payloads (17,550,720 bytes) in memory, removing radio time. It alternated layouts in ABBA, BAAB, ABBA order after warmup. Each iteration reopened the store and checked hashes in shuffled order. One sync per page reduced median install time from 6.93 to 1.14 seconds, Java allocations from 101.15 to 47.86 MB and files from 960 to 96. Allocated disk space fell from 19.66 to 17.69 MB. Median shuffled read time fell from 77.81 to 68.26 ms.

### Progress while downloading

The OnePlus measured one update of the map overlay and layer totals at 75% completion. Two synthetic square grids covered the same area with Topo and aerial pieces. The baseline scanned each layer for every completed piece. The new code sums each layer and level once, reuses the layer colours and reserves a bounded buffer for GeoJSON. The two builds produced identical SHA-256 digests at both sizes.

| Map pieces | Previous median | New median | Previous allocated bytes | New allocated bytes |
| ---: | ---: | ---: | ---: | ---: |
| 512 | 24.32 ms | 3.15 ms | 4,132,864 | 266,240 |
| 2,048 | 204.99 ms | 6.16 ms | 56,213,504 | 1,015,808 |

The run order was baseline, updated, updated, baseline. Each arm64 build used ART speed compilation. Each run allowed three seconds for startup and discarded the first two of nine updates per size, giving 14 samples per build and size. Allocation counts cover the whole process. Timings exclude transfer, GPU work and drawing the sheet.

## Reproducing the checks

Run from the checkout root with the [native prerequisites](../README.md#build-and-run) installed. Private datasets, signing credentials, HTTP logs and device identifiers stay out of source control. Ordinary tests use small fixtures. National replays use the same snapshot in both builds.

### Hosts and fixtures

```sh
(cd tooling/maps && uv sync --frozen && uv run --frozen python -m unittest discover)
(cd tileserver && cargo test --locked && cargo clippy --locked --all-targets -- -D warnings)
(cd toporender && cargo test --locked --workspace --release)
(cd web && pnpm install --frozen-lockfile && pnpm check && pnpm test)
./gradlew :shared:allTests :androidApp:testDebugUnitTest :androidApp:lintDebug
```

Set `BUSHLINE_MAP_DATA` to the parent of a published `tiles/` store and `topo-packs/` directory. The defaults below match the local builder. For the full GPU replay also set `TOPO_TEST_PACK` to the absolute path of a local Topo50 pack.

```sh
export BUSHLINE_MAP_DATA="${BUSHLINE_MAP_DATA:-$HOME/.local/share/bushline}"
export BUSHLINE_TILES="$BUSHLINE_MAP_DATA/tiles"
export BUSHLINE_TEST_PYTHON="$PWD/tooling/maps/.venv/bin/python"
"$BUSHLINE_TEST_PYTHON" tooling/maps/reference_fixture.py "$BUSHLINE_TILES"
"$BUSHLINE_TEST_PYTHON" tooling/maps/dem_fixture.py "$BUSHLINE_TILES" build/reference-fixture/assets
export TEST_DOC_MVT_DIR="$PWD/build/reference-fixture/geometry"
export BUSHLINE_DOC_NATIONAL_OUT="$TEST_DOC_MVT_DIR"
export BUSHLINE_DOC_GUIDE_OUT="$PWD/build/reference-fixture/guide"
./gradlew :androidApp:testDebugUnitTest --rerun
(cd web && node scripts/check-doc-tiles.mjs && pnpm test:terrain ../build/reference-fixture/assets/national-dem)
(cd toporender && cargo test --locked --workspace --release -- --include-ignored)
```

See [web integration tests](../web/README.md#integration-tests) for the two layouts and the offline, recovery, trip and layer tests. To check the server as well, set `BUSHLINE_TEST_ORIGIN` to the local tile server before `pnpm test:map-tiles`. Use `pnpm test:map-tiles receipt.json record.json` to compare a saved Android selection. The record supplies the boundary. The receipt supplies hashes, lengths and any archive offsets. The checker lists all source archives needed for tiles near the edge, including neighbouring cells used to draw labels. The whole-archive comparison above uses the original selection without this extra border. Use the [core replay instructions](../toporender/PERFORMANCE.md) for baseline builds. The Android [tile benchmark](../toporender/tools/bench-phone.py) takes a pack, baseline and candidate Android executables, an output directory and `--serial`. Build the host `tile_bench` example as well so the script can read the pack directory.

The separate server assembly test needs the original `data/` fixture paths listed in `tileserver/fixtures/`. Where those files are present, run `BUSHLINE_FIXTURE_ROOT="$PWD" cargo test --manifest-path tileserver/Cargo.toml --locked --release --test assembly -- --include-ignored`.

### OnePlus or another test phone

Use a dedicated test device, an HTTPS origin and a current release. The commands replace only the separate benchmark install. Open the map once, choose a view and allow the data to load. Keep the device awake. Close any active recording in the benchmark app before running tests. The [measurement script](../tooling/bench/android.py) force-stops that package for the cold runs and keeps the data and cache. It restores the previous logging level on exit.

```sh
./gradlew -Pbushline.apiOrigin="$BUSHLINE_API_ORIGIN" -Pbushline.testBuildType=benchmark \
  -Pbushline.benchmarkAbi=arm64-v8a -Pbushline.testAssets=build/reference-fixture/assets \
  :androidApp:assembleBenchmark :androidApp:assembleBenchmarkAndroidTest
adb -s "$ANDROID_SERIAL" install -r androidApp/build/outputs/apk/benchmark/androidApp-benchmark.apk
adb -s "$ANDROID_SERIAL" install -r androidApp/build/outputs/apk/androidTest/benchmark/androidApp-benchmark-androidTest.apk
adb -s "$ANDROID_SERIAL" shell cmd package compile -f -m speed nz.bushline.app.bench
adb -s "$ANDROID_SERIAL" shell cmd package compile -f -m speed nz.bushline.app.bench.test
python3 tooling/bench/android.py --serial "$ANDROID_SERIAL" start --runs 7
python3 tooling/bench/android.py --serial "$ANDROID_SERIAL" pan --zoom 14
python3 tooling/bench/android.py --serial "$ANDROID_SERIAL" pan --zoom 10
```

The instrumentation build keeps the Compose test activity, loopback fixture configuration and host methods called by the test APK. Install the matching pair before running instrumented checks. To measure standalone startup, build and install the benchmark again without `bushline.testBuildType`. That APK omits the test activity and requires HTTPS. National fixtures go in the test APK only. Run individual tests with the following pattern, replacing both the class and the flag.

```sh
adb -s "$ANDROID_SERIAL" shell am instrument -w \
  -e class nz.bushline.app.TilePagePerformanceTest -e bushlinePagePerformance true \
  nz.bushline.app.bench.test/nz.bushline.app.BushlineTestRunner
adb -s "$ANDROID_SERIAL" logcat -d -s BushlinePages:I
```

| Class | Instrumentation argument | Work |
| --- | --- | --- |
| MapInteractionPerformanceTest | bushlineMapPerformance | Layers, zoom and pan, real release |
| AreaOverlayPerformanceTest | bushlineAreaPerformance | Download map overlay and layer totals |
| ProgressPerformanceTest | bushlineProgressPerformance | Matching and long follow header |
| LibraryPerformanceTest | bushlineLibraryPerformance | Timed route, edit and GPX |
| RecordingPerformanceTest | bushlineRecordingPerformance | Eight-hour journal replay |
| ReferencePerformanceTest | bushlineReferencePerformance | DOC, guide and search, requires reference assets |
| TerrainPerformanceTest | bushlineTerrainPerformance | National DEM and profiles |
| ReliefPerformanceTest | bushlineReliefPerformance | Native relief, requires national DEM |
| MetadataPerformanceTest | bushlineMetadataPerformance | Read a previously loaded release |
| TilePagePerformanceTest | bushlinePagePerformance | Packed storage |
| TilePerformanceTest | bushlineTilePerformance | Transfer scheduling |

The ordinary Android suite uses the debug and debug test APKs. Use `./gradlew :androidApp:connectedDebugAndroidTest` with only the intended test device attached. For the opt-in tests, check the runner log for assumption failures. The two DOC scale tests read the national reference assets supplied with `-Pbushline.testAssets` and verify the uncompressed files against the dataset manifest. Without test assets they look for `doc-tracks.geojson`, `doc-huts.geojson` and `doc-campsites.geojson` in the app's `files/doc-national` directory. The optional native image checks use `-e nativeAvifValidation true`. The memory probe takes `-e mapMemory Topo`.

For an independent offline check, use [check_area.py](../tooling/maps/check_area.py) with the tile store, the area's record and its active receipt. Pass `--files` with a tar of the test install's `no_backup/tile-api/areas/objects` and `no_backup/topo-pins`, plus `--topo-packs` with the original pack directory. Use disposable test data for corruption checks.
