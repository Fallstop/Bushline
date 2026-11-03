# Native foundation (section 1)

Status as of 2026-11-01. This section delivers:

- a compiled native Android app (Kotlin, Jetpack Compose, MapLibre Native) that renders the real offline Anchorage fixture;
- a shared Kotlin Multiplatform module for domain data and geometry;
- the refined Alidade prototype.

No WebView, simulated geography, simulated GPS or fake downloads exist in the native app.

## Toolchain decisions

Versions were checked against official sources on 2026-11-01:

- **Kotlin 2.4.21**: kotlinlang.org Gradle compatibility table. It is fully tested with Gradle 7.6.3–9.7.0 and AGP 8.5.2–9.3.1.
- **AGP 9.3.1**: developer.android.com AGP 9.3 notes. It needs Gradle ≥ 9.5.0, JDK 17+ and build-tools 36.0.0, and supports up to API 37. AGP 9.5.0 exists, but it is outside Kotlin 2.4.21's tested range.
- **Gradle 9.7.0**: wrapper pinned with `distributionSha256Sum` from services.gradle.org. This is the highest Gradle in Kotlin's tested range.
- **JDK 21** (Temurin, `$HOME/.local/share/bushline/jdk21`, set as `JAVA_HOME`). The shared module uses `jvmToolchain(21)`; the app compiles to Java 21 bytecode.
- **SDK**: compileSdk/targetSdk 37 (`platforms;android-37.0`), minSdk 26 at the time (raised to 36, Android 16, on 2026-11-01), build-tools 36.0.0. All were already installed; no SDK packages were added.
- **Libraries** (Google Maven and Maven Central metadata):
  - Compose BOM 2026.09.00, activity-compose 1.13.0, lifecycle 2.11.0, core-ktx 1.19.1;
  - MapLibre Android SDK 13.7.1 (minSdk 23; PMTiles supported since 11.7);
  - kotlinx-serialization 1.12.0, coroutines 1.11.0.

All versions live in `gradle/libs.versions.toml`. `local.properties` (`sdk.dir`) is gitignored, and no machine paths are committed.

## Modules

- **`shared/`** — KMP library: the `jvm()` target plus the Android target via `com.android.kotlin.multiplatform.library`, with `withHostTest`. It is pure Kotlin, with no platform, renderer or location code.
  - `geo/`: `LatLon`, `BoundingBox`, `Geodesy` (haversine, bearing, cardinal, point-to-segment), `Polyline` (independent parts are never joined), and `Nztm`. `Nztm` is an EPSG:2193 forward/inverse Krüger series; tests check it against PROJ to 5 mm.
  - `pack/`: `PackManifest` (manifestVersion 1 from `tooling/maps`) and `ManifestValidator`.
  - `doc/`: `DocFeatures` parses DOC tracks and huts, keeping characteristics, quality flags and clipping. `Nearby` ranks assets by distance from a point.
  - `route/ElevationProfile`: ascent and descent with 4 m hysteresis, downsampling, sections. It refuses partial elevation.
  - `map/`: `ScaleRuler` places ticks for the baseplate edge. `MapCapabilities` has `supportsDemTerrain = false`.
  - `format/Units`: platform-free number formatting.
  - iOS targets are intentionally not declared: they need a macOS host and are unverified. `commonMain` has no JVM dependencies, so adding them later is a build change only.
- **`androidApp/`** — `nz.bushline.app`, label "Bushline":
  - `pack/FixtureInstaller` copies bundled pack objects into `filesDir/packs/<packId>/<sha256>.<ext>`. Each copy streams to a `.part` file, is checked for size and SHA-256, then renamed atomically, with a `.verified` marker. Later downloaders should reuse `copyVerified`.
  - `map/MapHost` is a real `MapView` in `AndroidView`. Its lifecycle is forwarded from the hosting `LifecycleOwner`: start, resume, pause and stop. On dispose it unwinds pause and stop before calling `onDestroy` exactly once. It also forwards `onLowMemory` on trim. Camera, tap and command flows are its only interface to the shell.
  - `map/AlidadeStyle` fills `assets/style/alidade.json` and decides layer visibility.
  - `shell/` holds state, the view model and chrome. `panels/` holds the tab contents.

The download/storage core being built by another agent lives in `shared/.../download` and `androidApp/.../download`. This section did not touch those directories.

## Map data and style

*Superseded 2026-11-03: the bundled Anchorage pack, `FixtureInstaller` and the `stageAnchorageFixture` task (with `-Pbushline.allowMissingFixture`) were retired from the app; maps come from releases and offline areas. See [offline-areas.md](offline-areas.md#demo-pack-retirement-2026-11-03-branch-t3retire-pack-from-main-3a9c39f). The fixture objects remain a test input for shared `RealFixtureTest`.*

Map data is the real **Anchorage fixture** (`data/anchorage/manifest.json`, see `docs/map-fixture.md`): partial coverage around Anchorage, Abel Tasman, bbox `173.00,-40.92` to `173.10,-41.02`.

- **Build input:** objects are not committed. `scripts/fetch-fixture.sh` restores them from the pinned private release `data-anchorage-2026.11.01.1` and checks every size and SHA-256 against the committed manifest.
- **Staging:** Gradle task `stageAnchorageFixture` checks each size and hash again. It then stages the objects into generated assets; PMTiles are stored uncompressed. If objects are missing the build fails, unless `-Pbushline.allowMissingFixture=true` is passed; that APK says honestly that no pack is bundled. The release is a build input only, not a runtime endpoint.
- **Style** (`assets/style/alidade.json`, 45 lines):
  - Protomaps v4 vector layers in the Alidade palette;
  - Topo50 BP25 raster (`pmtiles://file://…`), z11–15;
  - DOC tracks and huts as GeoJSON, with a selected-track highlight;
  - a coverage mask that dims everything outside the pack, plus a dashed pack edge.
- **Basemaps:** Topo50 (default) keeps vector fills as context outside the Topo crop and hides vector labels; OSM vector shows labels.
- **Glyphs:** Noto Sans Regular, Medium and Italic, ranges 0–255, 256–511 (Māori macrons) and 8192–8447, from `protomaps/basemaps-assets@028c18f` (SIL OFL 1.1, `assets/glyphs/OFL.txt`). Served via `asset://`. No sprites are used: huts are circle layers.
- **Offline guarantee:** the merged manifest removes `INTERNET`, `ACCESS_WIFI_STATE` and both location permissions that MapLibre's AAR would add. Only `ACCESS_NETWORK_STATE` remains, used by MapLibre's connectivity receiver. A unit test asserts the filled style contains no `http(s)://`. **Section 2 must re-add `INTERNET`** when real downloads land.
- **Attribution:** MapLibre's own logo and attribution are off. A credit chip sits in the map corner, the same slot as the prototype's honesty label. Tapping it opens full credits from the manifest `sources`: attribution, licence, URL and modification notes for Protomaps/OSM, Natural Earth, LINZ BP25 and DOC. Glyph and renderer credits are included. The credits panel also notes that the full licence texts ship in the pack (`attribution` component).

## Native UI (Alidade carried over)

- **Bezel** (48 dp):
  - GNSS chip ("GNSS / off"; opens Sky);
  - heading tape showing the **map's** rotation (real camera bearing). Its description says the device compass is not connected;
  - compass button with a counter-rotating needle (resets north);
  - layers button.
- **Right controls:** zoom in, zoom out, frame the pack (no locate button, because there is no position). The **crosshair** sits at the centre of the unobstructed map; the camera padding follows the plate height.
- **Plate:** a 30 dp ruler edge drawn at true scale from `getMetersPerPixelAtLatitude`, then the sheet (peek/half/full), then four tabs (Map, Packs, Routes, Sky).
  - The 56 × 48 dp grab target overhangs the plate edge by 18 dp. That strip has no pointer input, so the map still pans beneath it.
  - A vertical drag on the edge also changes detent.
- **Map:**
  - Peek shows the crosshair NZTM grid reference and whether it is inside the pack.
  - Half adds latitude/longitude, "Elevation: not available", and the nearest DOC huts and tracks with distance and bearing from the crosshair.
  - Tapping a hut on the map opens a hut card.
- **Routes:**
  - The pack's 23 DOC track assets, stated plainly as independent clipped records, not hikes.
  - Detail shows measured length, parts and status. Flags appear for script-generated geometry and clipping.
  - Elevation shows an honest empty state, because DOC geometry carries no heights and the pack has no DEM. `ProfileChart` exists and is tested for packs that do have elevation.
  - Tapping a track on the map selects and highlights it.
- **Packs:** the bundled fixture with its bytes on device, install-time verification, coverage label, components, "Not in this pack" (from `missingCoverage`), and free device storage. Downloads are stated as a later section.
- **Sky:** "Not connected in this build". It also shows the device's reported GNSS hardware model and year, which need no permission. Location permission is never requested.
- **Layers:** Topo50 / OSM vector, plus DOC tracks, huts and coverage toggles. One line states that 3D terrain is unavailable (MapLibre Native 13.7.1 has no terrain renderer; no DEM in the pack).

## Commands

```bash
export JAVA_HOME=$HOME/.local/share/bushline/jdk21 ANDROID_HOME=$HOME/Android/Sdk
echo "sdk.dir=$ANDROID_HOME" > local.properties     # once, gitignored
./scripts/fetch-fixture.sh                            # optional since the pack retirement: only shared RealFixtureTest uses it; needs gh (contents:read) and uv
./gradlew :shared:allTests :androidApp:testDebugUnitTest :androidApp:lintDebug :androidApp:assembleDebug
ANDROID_SERIAL=emulator-5554 ./gradlew :androidApp:connectedDebugAndroidTest
```

APK: `androidApp/build/outputs/apk/debug/androidApp-debug.apk` (72,790,911 bytes at the final build, which also compiles the download agent's in-progress code). It is a debug build with all four MapLibre ABIs plus the 8.7 MB fixture; there is no ABI split or release shrinking yet.

CI (`.github/workflows/ci.yml`) has two jobs:

- **android:** restores the fixture with the workflow's `GITHUB_TOKEN` (`contents: read`), runs shared tests, app unit tests, lint and the debug build, and uploads the APK and reports.
- **prototype:** rebuilds `index.html` and fails if it is stale, runs the Playwright flows, and runs `measure.py --assert`.

CI has not run yet; nothing has been pushed.

## Results on this machine

- `:shared:allTests`: 33 tests passed. JVM ran 17, including `RealFixtureTest`, which parsed the real manifest and all 23 DOC tracks. Android host ran 16.
- `:androidApp:testDebugUnitTest`: 13 passed.
  - `ShellStateTest`: detents and navigation.
  - `AlidadeStyleTest`: valid JSON, no network URLs, every layer's source and font is bundled, coverage hole, visibility rules.
  - `FixtureInstallerTest`: atomic verified copy; hash mismatch or truncation leaves nothing behind.
- `:androidApp:lintDebug` (strict, `abortOnError`): passes. It reports no findings in files this section owns; the only warnings are 2 `UsableSpace` warnings in the download agent's `app/download/DownloadStore.kt`. `-Pbushline.lintAbort=false` writes a report without failing, for triage.
- `:androidApp:connectedDebugAndroidTest` on `Bushline_Test` (Android 16 emulator, 1080×2400, 420 dpi):
  - `OfflineMapSmokeTest` launches the real app. It waits for the verified install, the offline style loading into MapLibre, and the camera readout reporting "Inside" the pack.
  - `MapSpaceTest` measures the map area.
  - `ChromeSemanticsTest` has 8 tests: detent announcements, tab roles and selection, honest Sky and track surfaces, credits from the chip, the layers panel, the profile description, and **every clickable node ≥ 48 dp**. That last test caught a real bug: the grab target was clamped to the 30 dp edge. It is fixed by the overhang.
  - **All 10 passed** on the idle emulator (final run). Earlier runs failed with "No compose hierarchies found" only while the terrain-spike agent (`nz.bushline.spike.terrain`) was running its own instrumented suite on the same emulator; logcat shows its activities taking the foreground mid-test. Re-run on an idle device before treating that error as real.

Gradle prints repeated "Failed connection handshake … Did not receive connection preamble" stack traces in this sandbox. Builds and tests still complete; they come from local worker sockets, not from the project.

## Measured map space

- **Prototype**, 390×844: explore went from 57.9% to 73.5% of the window, and following from 30.2% to 70.8%. At 360×800: explore 60.5%\* to 71.8%, following 31.5%\* to 69.1%. The full table and method were in the removed `prototypes/02/DESIGN.md` (commit `13f30da^`); \* marks the clipped baseline frame.
- **Native**, emulator 411×914 dp, explore at peek after the map loads: **70.6%** of the screen is unobstructed map. Method: `MapSpaceTest` subtracts the union of the bezel (395×48 dp), the controls (48×146 dp), the credit chip (242×48 dp touch bounds) and the plate (411×177.5 dp, including the 3-button navigation inset) from the root bounds. There is no native baseline: the previous design was never built natively.

## Limitations and seams for the next sections

- **Offline packs:** only the bundled fixture exists. The download/storage core in progress will provide durable range downloads and an atomic catalogue. UI integration (library list, progress, delete) follows section review. `PackState` and `FixtureInstaller.copyVerified` are the seams.
- **Not yet validated:**
  - cold start with networking disabled and zero HTTP attempts. The permission removal makes network calls impossible, but this has not been measured on a device;
  - all zooms and pack edges;
  - frame time, memory and battery;
  - visual review on a device. The device screenshot tool was unavailable to this agent; the parent owns visual validation.
- **No position, compass, GNSS, following or route planning.** The bezel and Sky surfaces say so. `MapCapabilities` records it.
- **No elevation:** profiles need a DEM product. 3D terrain stays unclaimed (see `docs/terrain-options.md`; the terrain spike is separate).
- The debug APK is large; release configuration, ABI splits and signing are out of scope.

## Correction before section review (2026-11-01)

Two accepted Sol findings, fixed in the native UI and map files only.

- **Ruler scale (`map/MapHost.kt`).** MapLibre 13.7.1's `Projection.getMetersPerPixelAtLatitude` returns metres per *logical* pixel. The SDK bytecode shows `NativeMapView.pixelForLatLng` multiplying native output by `pixelRatio`, while `getMetersPerPixelAtLatitude` passes the native value through unscaled. Every readout path (initial, camera move, camera idle) now divides by the MapView's own `getPixelRatio()`, so `CameraReadout.metersPerPixel` is per physical pixel, as `ScaleRulerEdge` draws. Before the fix, the ruler overstated distance by 2.625× on the 420 dpi emulator. The ruler's description now states its interval ("major ticks every 500 m").
- **Layers panel (`shell/BushlineScreen.kt`, `shell/LayersPanel.kt`).** Draw order is now map, controls, plate, bezel, layers, so the panel sits above the plate at Full height (Sky) and the bezel's Layers button stays reachable.
  - The panel is anchored below the bezel, at most 440 dp wide, and bounded to the window height minus status bar, bezel and navigation inset.
  - Its header and Close stay fixed while the body scrolls.
  - System Back closes it.
  - The zoom/frame column now shows only when its 146 dp fits between the bezel and the plate. Before, in a 320 dp window, it rose over the Layers button. Without the column, pinch zoom and Packs › Show coverage still work.

Verification on this machine:

- `:shared:jvmTest` (34, including the tracking agent's updated `TrackingTest`), `:androidApp:testDebugUnitTest` (52), `:androidApp:lintDebug` and `:androidApp:assembleDebug` all pass. Lint's only findings are the 2 existing `UsableSpace` warnings in `download/DownloadStore.kt`. Run with `-Pkotlin.incremental=false -Pkotlin.compiler.execution.strategy=in-process`.
  - `DownloadHttpTest.realLoopbackHttpFreshTransferAndResumeAfterRecreation` failed once (resume offset 1078272, expected 1048576) and passed on rerun. It is the download agent's test and was left unchanged.
- `connectedDebugAndroidTest` on `emulator-5554`: 13 of 13 pass, the 10 existing tests plus 3 new ones:
  - `MapScaleTest` uses the real app and renderer. It unprojects the ruler's major interval across the camera target with MapLibre's own `fromScreenLocation`. The measured run: pixel ratio 2.625, 500 m over 208.98 px, 499.44 m of ground (0.11% error, tolerance 2%). It also checks that the camera target sits under the crosshair, within 3 px.
  - `ChromeSemanticsTest.layersPanelStaysUsableAboveFullHeightSky`: from Sky at Full height, choosing OSM vector, turning off Pack coverage, and Close all work through real hit testing.
  - `ChromeSemanticsTest.layersPanelFitsAndScrollsInAShortWindowAndClosesOnBack`: in a 400 × 320 dp host box, with no emulator configuration change:
    - the panel stays inside the window;
    - Close is visible;
    - the terrain note starts clipped and scrolls into view;
    - the huts toggle works;
    - the zoom controls do not overlap the bezel;
    - Back closes the panel without finishing the activity.
- The new tests catch the old bugs. With the logical-pixel readout and the old panel order temporarily restored, all three failed. The ruler test measured 380.5 m for a 1000 m interval. The basemap and toggle taps from Sky and in the short window landed on the plate. The fixes were then restored, and the 13/13 run above is on the fixed code.
- Still not checked by eye: device screenshots stayed unavailable. Real landscape rotation and multi-window were not exercised; the short layout is a host-box constraint. In that box, the navigation inset still comes from the portrait device.
