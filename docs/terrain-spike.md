# WorldWind Kotlin 2.0.6 terrain feasibility spike

Date: **2026-11-01**. A standalone engineering renderer test under [`spikes/terrain/`](../spikes/terrain/). It is not product UI and does not set any visual direction. The Bushline root build, `androidApp/`, `shared/` and `prototypes/` were not modified. Nothing was committed or pushed. No SDK packages were installed. The only device change was a temporary debug log property, now reset.

## Verdict

**WorldWind Kotlin 2.0.6 is feasible as a separate terrain renderer, with no fork and no rebuild.** Every adapter uses public released APIs. With a deterministic synthetic fixture, the spike shows:

- DEM-displaced mesh terrain served from a local in-memory grid.
- A local raster file draped over that terrain.
- Canonical geographic routes and POIs, picked back by ID.
- Terrain picking that rejects sky, holes, survey edges and out-of-coverage hits.
- The default EGM96 geoid replaced and never loaded.
- No INTERNET permission in the APK.
- Zero frames assembled or drawn while idle or stopped.

All of this was verified on the JVM and on the emulator.

Recommendation: **proceed to a real-data WorldWind stage-2 spike** (see the gates below). Do not switch to Filament on present evidence. Three costs are real and must be accepted or solved before production adoption:

1. **Dependency weight.** The unmodified closure adds about 9.56 MB to a shrunk all-ABI APK, mostly GeoPackage's SQLite native library and the EGM96 asset.
2. **Holes cannot be omitted from the mesh.** A nodata cell is drawn at height 0. It is masked by the drape and rejected by picking, but the geometry still exists.
3. **Display LOD error.** The rendered summit sits 6.3 m below the DEM at the test camera. Exact heights must come from the DEM, never from the mesh.

## Exact versions verified

| Item | Value | Evidence |
| --- | --- | --- |
| WorldWind | `earth.worldwind:worldwind:2.0.6` (Android variant `worldwind-android-2.0.6.aar`) | Tag `v2.0.6` = commit `4dadeca3aa3803d4ea67aeb36d1803813ca52b49`, cloned to `/tmp` and read only. AAR SHA-256 `7462c1fc…a5dc34`, matching `terrain-options.md`. Gradle module metadata was created by Gradle 9.6.1. |
| Toolchain inside the spike | AGP **9.2.1**, Kotlin **2.4.0** (AGP 9 built-in Kotlin; KGP pinned in the spike root), Gradle **9.4.1**, JDK 21.0.13 | These match WorldWind's own tagged build (AGP 9.2.1, Kotlin 2.4.0). The tagged build uses Gradle 9.6.1; 9.4.1 was already cached locally and works. Wrapper JAR SHA-256 matches Gradle's published value; distribution SHA-256 is pinned. |
| SDK | compileSdk/targetSdk **37** (installed `android-37.0`), minSdk 26, build-tools 37.0.0 | WorldWind's tag also uses target 37. API 36 was not needed for compiling. |
| Device | `emulator-5554`, AVD `Bushline_Test`, Android 16 / API 36 google_apis x86_64 | Used only through Gradle's `connectedDebugAndroidTest` runner. No UI driving, screenshots or device tools. |
| Other dependencies | kotlinx-coroutines-android 1.11.0, desugar_jdk_libs 2.1.5. Tests: JUnit 4.13.2, androidx.test ext-junit 1.3.0, runner/rules 1.7.0 | `spikes/terrain/measurements/release-runtime-classpath.txt` (144 unique coordinates). |

Version trap confirmed: `GeoTiffElevationCoverage` is not used. The spike implements `AbstractElevationCoverage` (public in 2.0.6) directly.

## What was built

| File | Purpose |
| --- | --- |
| `elevation/HeightGrid.kt` | Geographic post grid, matching WorldWind's layout (row 0 = south, posts on sector edges). Bilinear sampling that never interpolates across a missing post with non-zero weight. Rejects grids that cross the antimeridian. |
| `elevation/ElevationProvenance.kt` | **Provenance seam.** Source ID, synthetic flag, licence, attribution, horizontal CRS, `VerticalReference` (`Wgs84Ellipsoidal` / `Orthometric(datum, geoidModel)` / `Unknown`), units and nodata policy. |
| `elevation/NoGeoid.kt` | `NoGeoid` replaces EGM96. `geoidFor(provenance)` **fails closed**: `Unknown` and `Orthometric` throw, so a real DEM cannot be drawn until its datum is verified and converted. |
| `elevation/LocalGridElevationCoverage.kt` | The local elevation adapter. It does no network, caching or retrieval, and leaves missing cells untouched. |
| `fixture/SyntheticRidgeFixture.kt` | **SYNTHETIC** analytic ridge plus summit (crest 1900 m), an interior nodata hole and a western survey-edge strip. Placed in the open South Pacific (−45°, −150°) so it cannot be mistaken for NZ data. Heights are defined as WGS84 ellipsoidal metres. Includes a synthetic route and POIs. |
| `scene/DrapeRasterizer.kt`, `DrapeFile.kt` | An engineering drape derived from the grid (tint, hillshade, 0.01° graticule, magenta hatch over nodata). Written to app-private storage once, then loaded with `ImageSource.fromFile` → `SurfaceImage`. |
| `overlay/*` | Canonical `GeoPoint`/`GeoRoute`/`GeoPoi` types that know nothing about WorldWind, plus one-way adapters. The route is a ground-clamped surface `Path` (it cannot cut through a ridge). POIs are ground-clamped `Placemark`s. The feature ID travels as `pickDelegate`. |
| `pick/TerrainPick.kt` | Resolves a raw WorldWind hit into `Sky`, `OutsideCoverage`, `MissingTerrain`, `InconsistentSurface` (mesh vs DEM differ by more than 50 m) or `Ground`. `Ground` carries the DEM height to persist. |
| `scene/TerrainScene.kt` | Builds the engine configuration explicitly: clears all layers and coverages, sets the geoid, VE = 1, and a 120-entry tessellator tile cache (default 300). |
| `scene/SpikeWorldWindow.kt` | 32 MiB `RenderResourceCache` (WorldWind's default is 3/16 of device RAM), frame counters for tests, and a redraw gate while paused. |
| `TerrainSpikeActivity.kt` | Plain `Activity` harness with a `SYNTHETIC FIXTURE` banner. Tap shows a pick result. Saves and restores the camera pose across recreation. |
| `baseline/` | An empty app with the same toolchain and shrink settings, used as the denominator for APK size. |

All source files are under 400 lines (largest: a 163-line test).

## Height convention and datum

- Units are metres throughout. Renderer convention: **height above the WGS84 ellipsoid**, with `Globe.geoid = NoGeoid`.
- WorldWind 2.0.6 `Globe.getElevation`/`getElevationGrid` add `geoid.getOffset()` to every coverage height, and the engine's constructor-default `Globe()` uses `EGM96Geoid` (loaded lazily on first `getOffset`). Measured EGM96 N at the fixture centre: **−11.54 m**. That is the error the default would add.
- The spike replaces the geoid before the first frame. The instrumented test confirms by reflection that the replaced default never loaded `EGM96.dat`. `Globe.getElevation(summit)` returns exactly **1900.0**, the DEM value.
- `Globe.cartesianToGeographic` divides out vertical exaggeration. At VE = 2.5 a pick returns 1900 m true scale, while the mesh point sits 4750 m above the ellipsoid surface (JVM test).
- **Real NZ data:** its vertical datum is currently unknown, and the spike assumes none. `VerticalReference.Unknown` refuses to render. The seam allows exactly two later paths:
  - (a) convert orthometric heights to ellipsoidal offline with the verified geoid grid and frame/epoch notes, then use `NoGeoid`; or
  - (b) implement a `Geoid` adapter for the verified geoid model.

  Profiles should keep using the source orthometric heights and should not round-trip through the renderer.

## Evidence

### JVM unit tests: 23/23 pass (`measurements/unit-tests.txt`)

- **Fixture and grid.** Posts equal the analytic function exactly; centre = 1900. Bilinear sampling is exact at posts and at cell midpoints. No interpolation into holes, edges or partial hole cells. Antimeridian grids are rejected.
- **Convention.** `NoGeoid` is 0 everywhere. Unknown and orthometric datums throw. Globe elevation equals the DEM. The coverage returns `MISSING_DATA` (not 0) in holes and outside the grid, and leaves missing cells untouched in grid requests. Elevation limits cover valid posts only.
- **Coordinates.** Matches the closed-form WGS84 ECEF within 1 mm at the fixture, −41.29/174.78, Chatham-longitude and ±179.99999° points, for heights −50 to 3754 m.
  - Measured round-trip worst case: **3.05 mm horizontal, 0.000 mm vertical** at VE 1 and 3. Budget is 1 cm. The longitude side of the antimeridian is preserved.
  - Note that WorldWind's inverse projection is approximate (~2e-8°). A 1e-9° tolerance failed honestly and was replaced by a measured budget.
- **Picking math.** These tests use WorldWind's own `TerrainTile.prepare` and `BasicTerrain.intersect` (the CPU path behind `pickTerrainPosition`) on a 101×101-vertex tile:
  - A vertical pick on a vertex returns 1900 ± 0.05 m at the exact location.
  - Mid-cell picks fall within 15 m.
  - Hole and survey-edge picks are `MissingTerrain`. They are also confirmed to hit mesh at **0 m**, which documents the hole behaviour.
  - An upward ray or a ray off the grid gives `Sky`; an off-grid position gives `OutsideCoverage`.
  - A ray from the SE valley toward a target behind the ridge stops on the ridge, more than 1 km short of the target.
  - Exaggeration is removed on pick. A large mesh/DEM mismatch is rejected.
- **Drape.** Nodata pixels correspond exactly to cells without elevation. Row 0 is the north edge.

### Instrumented tests on the emulator: 12/12 pass on the default build (`measurements/instrumentation-default.txt`)

- **Offline.** `INTERNET` is denied for the package. The merged manifest rejects okhttp-android's INTERNET declaration (`tools:node="remove"`). Layers are exactly the two local ones; the elevation model is exactly the synthetic coverage. WorldWind adds no default layers or elevation sources. Its Ktor clients are created lazily and are never constructed without URL sources.
- **Geoid.** As described above: never loaded, and N = −11.54 m measured from the bundled asset.
- **Rendered-surface pick round trip.** Four visible points (summit plus three SE-side points) were taken from the last frame's rendered mesh, projected to on-screen pixels, then picked back. Each returned `Ground` within 1e-7° of its location.
  - At the summit, mesh = **1893.69 m** vs DEM 1900.00 m. That is display-LOD error at this camera.
- **Sky.** The top of the screen returns `Sky`.
- **Hole.** A nadir camera over the hole returns `MissingTerrain`. From the default oblique camera, the hole is hidden behind the ridge and the pick correctly returns the ridge surface (`Ground`, 1256.7 m).
- **Feature pick.** `pickAsync` at the summit returns `poi-synthetic-summit` as the top object.
  - Caveat: in the same pick, WorldWind's own terrain picked object lay 7 km beyond the summit at 0 m. The summit pixel is on a silhouette, and `pickAsync` rounds to pixel centres. Any WorldWind terrain position must therefore go through `TerrainPickResolver`, never be persisted raw.
- **Lifecycle.**
  - Idle 2 s while resumed: 0 frames assembled and 0 drawn.
  - Stopped activity, five camera changes plus `requestRedraw()`: 0 frames assembled and 0 drawn. Frames resume after RESUMED.
  - Recreation restores the exact camera pose. An earlier LookAt-based restore drifted ~3–7 m because `cameraAsLookAt` intersects the current LOD mesh, so the spike now saves the camera itself.

**Contention note.** The main agent's `nz.bushline.app` instrumentation ran on the same emulator during some of my runs (its logcat was captured in my results). Runs during that window produced non-reproducible failures. The tests now first require window focus and fail with a "device contended" message. The final runs above executed with the launcher idle, and the default suite passed twice in a row. Treat shared-emulator results as fragile and serialise device test runs between agents.

## Artifact size (measured APK bytes, not AAR bytes)

All release APKs use R8 plus resource shrinking, minSdk 26, all four ABIs, and debug signing (measurement only). Full breakdowns: `measurements/apk-release-*.txt`.

| APK | Bytes | Notes |
| --- | ---: | --- |
| Empty baseline release | 21,180 | Same toolchain, shrink settings and coroutines/desugaring. |
| Spike release, WorldWind closure unmodified | **9,577,964** | `lib/*/libsqliteX.so` totals 6,901,756 bytes over 4 ABIs (arm64 1,955,800), from `mil.nga:sqlite-android` via `geopackage-android`. `assets/EGM96.dat` stored 1,703,668. `classes.dex` stored 738,089. |
| Spike release, `-Pspike.slim=true` | **614,664** | Excludes GeoPackage, sqlite-android, ORMLite and mil-sym, and ignores `EGM96.dat`. `classes.dex` stored 530,728. |
| Spike debug (unshrunk) | 26,166,952 | Not a delivery size. |

- **Incremental delivery cost.** About +9.56 MB with the closure unmodified (all-ABI APK minus baseline). A single arm64 device would receive roughly 4.6 MB, but that figure is *arithmetic* from the all-ABI APK. No ABI-split APK or AAB was built.
- **Slim variant validation.** The slim *debug* build passed 11/11 relevant instrumented tests, with the EGM96 probe skipped by design (`measurements/instrumentation-slim.txt`). The **slim R8 release was not run on a device**.
  - Stripping `EGM96.dat` is unsafe as a general rule. Touching any `EGM96Geoid` then crashes the process: an uncaught `FileNotFoundException` on `GlobalScope`, which was observed.
  - Excluding WorldWind's runtime modules is safe only for the code paths tested. Upstream classes that reference GeoPackage, MIL symbology or ORMLite would fail if reached.
- **16 KB pages.** arm64-v8a and x86_64 `libsqliteX.so` have LOAD `p_align` = 16384, and `zipalign -c -P 16` passes. The armeabi-v7a/x86 libraries are 4096-aligned; the 16 KB requirement only applies to 64-bit.
- **Not measured:** installed size, RAM, GPU memory, frame time, first-complete-frame time, thermal behaviour and energy.

## Not validated (blocked or out of scope)

- **Visual output.** No screenshot or human view of the rendered scene exists, because device screenshots are blocked. The geometric facts (vertex heights, occlusion, picks) come from CPU mesh data and the GL pick pass, not from inspecting pixels. Shading, drape alignment, silhouettes and z-fighting need visual review.
- **Hardware performance and energy.** Emulator only; no physical GPU families, no power rails. Lifecycle tests show zero idle and background frames on the emulator, which is necessary but not sufficient for an energy claim.
- **Real NZ elevation and imagery.** None was used. The datum is unknown, decoding and quantisation budgets are unknown, and no LINZ fixture exists yet.
- **Tiled or paged data.** The drape is one `SurfaceImage` and the DEM is one in-memory grid (201², 161 KB). No PMTiles or tile-pyramid adapter, mixed-LOD seams, survey-edge seams, overzoom, rapid pan or memory-pressure tests.
- **Pack lifecycle.** No pack install, replacement or deletion while open; no process death beyond `recreate()`; no surface loss through rotation on a physical device.
- **Route behaviour.** No editing, persistence or occluded-POI visibility policy. Feature picking was tested for one POI only.
- **R8 release runtime.** Never instrumented.

## Integration recommendation

1. **Keep WorldWind outside production modules for now.** Do not add it to `androidApp/` or `shared/` until stage 2 passes. When it is adopted, isolate it in its own Android module (e.g. `:terrain-worldwind`) that depends only on shared domain types (`GeoPoint`/route/POI IDs and the provenance record). WorldWind types must not leak into shared code.
2. **Carry the seams over as-is:** `ElevationProvenance` + `geoidFor` (fail closed), `TerrainPickResolver` (all picks resolved against the DEM), canonical features with IDs as `pickDelegate`, explicit scene installation (no defaults), a bounded render cache, and camera-pose save/restore.
3. **Stage-2 spike, still standalone:**
   - Build a tile-pyramid `ElevationCoverage` and a `TiledSurfaceImage` `TileFactory` reading the planned pack format.
   - Add a datum-verified real NZ fixture.
   - Choose between the published dependency closure and a supported way to drop the GeoPackage/SQLite/MIL closure. Ask upstream for optional modules rather than maintaining exclusions, and runtime-test whichever exclusions remain.
   - Test mixed-LOD seams, picking at the mesh-vs-DEM budget on steep slopes, and physical-device frame time and energy.
   - Get a visual review once device screenshots work.
4. **Fallback trigger for Filament (not taken):** pick Filament only if the tile adapters need a WorldWind fork, if true hole omission becomes a hard requirement (it needs a custom tessellator/drawable or shader discard, which goes beyond the public API), or if physical-device frame time and energy fail the gates in `terrain-options.md`. The smallest Filament proof would be: `filament-android` 1.79.0, one precompiled unlit/lit material, a CPU-built indexed heightfield mesh per tile with a validity mask (holes omitted), texture-drape UVs, and a CPU ray–triangle picker that reuses `TerrainPickResolver`.

## Reproduce

```sh
export JAVA_HOME=/home/fallstop/.local/share/bushline/jdk21 ANDROID_HOME=/home/fallstop/Android/Sdk
cd spikes/terrain   # local.properties (sdk.dir) is gitignored; create it or rely on ANDROID_HOME
./gradlew :app:testDebugUnitTest :app:assembleDebug
./gradlew :app:connectedDebugAndroidTest              # needs an idle, uncontended device
./gradlew -Pspike.slim=true :app:connectedDebugAndroidTest
./gradlew :app:assembleRelease :baseline:assembleRelease
```
