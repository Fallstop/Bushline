# Performance baselines

Measured on 2026-11-03 by workstream W4. Phone numbers come first. The emulator section is secondary: it is only for comparing builds on that same setup, and makes no claim about phones. Nothing here measures battery.

## Phone: Google Pixel 9 Pro

- **Device**: Pixel 9 Pro, Tensor G4, Android 17 (SDK 37), 1280 × 2856 at 120 Hz (8.3 ms per vsync). It is the user's own phone, connected over USB and kept awake.
- **Code**: this branch with main at `3a9c39f` (W1, W2 and W3 merged). Live data comes from the dev tile server, release `2026.11-nz8`.
- **DOC data at startup**: the national DOC dataset was already installed, and the app parses it at startup (10.9 MB on disk, `no_backup/tile-api/datasets`). Every phone number below includes that work.
- **Builds**:
  - **Debug**: the phone's own `nz.bushline.app`, updated in place with `adb install -r` and the machine's debug key. It is debuggable and StrictMode logging is on. It was built as versionCode 1 with `-Pbushline.version=0.0.0 -Pbushline.build=1`, so debug builds from branches without the new version scheme (also versionCode 1) can still replace it.
  - **Benchmark**: the `benchmark` build type, `nz.bushline.app.bench`. It is release code with R8 and resource shrinking, not debuggable, signed with the debug key, and installed beside the debug app.

### Cold start

Method: `am start -W -S -n <package>/nz.bushline.app.MainActivity`, reading `TotalTime`. Each run follows `am force-stop` and a 3 s pause. 10 runs each, after one warm-up launch. The page cache is not dropped.

| Build | Compilation state | Median | Min | Max |
| --- | --- | --- | --- | --- |
| Debug | as installed (`run-from-apk`, JIT) | 860 ms | 831 | 963 |
| Benchmark | as installed by adb (`verify`) | 276 ms | 260 | 303 |
| Benchmark | `cmd package compile -m speed-profile -f` | 267 ms | 241 | 427 |

Runs, in order:

- Debug: 845 963 852 889 849 849 884 831 891 868
- Benchmark, verify: 276 303 297 275 260 274 273 268 289 302
- Benchmark, speed-profile: 260 269 417 266 253 268 259 241 267 427

Earlier the same day, on main `bb9eba6` (before W2's map changes), the same method gave:

- Debug: 823 ms (794–859).
- Benchmark: 215 ms (202–236) as installed, 197 ms (188–228) with `speed-profile` and 235 ms (209–266) with full AOT (`speed`).

W2's merge therefore added about 60 ms to benchmark cold start.

**No app Baseline Profile was added.** A profile would at best bring a fresh install to roughly the `speed-profile` state. On the phone that is 9 ms faster at the median (276 → 267 ms) on current code, and 18 ms (215 → 197 ms) before W2. Both differences sit inside the run-to-run spread. Full AOT was slower than `speed-profile`. A Macrobenchmark module and generator are not justified by that.

One caveat: the `speed-profile` state was compiled after the earlier runs, so its profile includes their JIT samples as well as the profiles bundled in the APK (Compose and AndroidX ship their own, and `profileinstaller` is already a transitive dependency).

**Startup opportunity, not taken.** On the emulator's debug build, StrictMode attributes 185–210 ms on the main thread to loading `libmaplibre.so` inside `MapLibre.getInstance` in `Application.onCreate`. That figure is from the emulator. `TileRuntime.start()` calls `MapLibre.setConnected`, which needs that instance, so the load cannot overlap app setup without moving MapLibre's initialisation next to the first `MapView` (W2's `map/*`). *Measured on the OnePlus 6T on 2026-11-24: `Application.onCreate` is over before `activity.onCreate`, 71 to 84 ms after process start, so there is nothing to take; see [app-performance.md](app-performance.md).*

### Frames and memory during pan/zoom

Method: benchmark build (`speed-profile`) in a fresh process for each basemap, starting at the app's default camera. The scripted gestures go through the codeslop `agent-device` CLI: two rounds of pan left, pan up, pinch ×2, pan right, pan down and pinch ×0.5, with 1–2 s pauses (about 40 s). Three tools:

- `dumpsys gfxinfo` (reset first) covers the HWUI/Compose overlay only.
- `dumpsys SurfaceFlinger --latency` on the map's own `SurfaceView` layer, polled every 0.8 s and merged by present time. MapLibre draws on its own GL surface, which gfxinfo does not see. Gaps over 250 ms count as idle and are dropped.
- `dumpsys meminfo` TOTAL PSS, taken straight after the session without a forced GC.

| Basemap | UI frames, janky | UI p50 / p90 / p99 | Map frames | Map interval p50 / p90 / p99 | Map > 8.4 ms / > 16.7 ms | PSS (graphics / native) |
| --- | --- | --- | --- | --- | --- | --- |
| Topo50 (live AVIF raster) | 301, 0 % | 5 / 9 / 13 ms | 1161 | 8.3 / 8.4 / 8.5 ms | 2.0 % / 0.5 % | 388 MB (211 / 102 MB) |
| Aerial (live AVIF) | 332, 0.6 % | 5 / 7 / 15 ms | 1378 | 8.3 / 8.4 / 16.7 ms | 3.5 % / 1.0 % | 512 MB (275 / 152 MB) |

In KB: Topo50 PSS 396,791 (graphics 216,332, native 104,092, Java 44,280); aerial PSS 524,545 (graphics 282,032, native 155,188, Java 45,452).

The map holds 120 Hz while panning and zooming on both basemaps. Aerial misses more frames (3.5 % over one vsync, p99 two vsyncs) and uses about 125 MB more PSS, mostly graphics and native memory.

### AV1 decoder

AVIF tiles, both Topo50 and aerial, are decoded by **`c2.android.av1-dav1d.decoder`**, the platform's software dav1d. The phone also has a hardware decoder, `c2.google.av1.decoder` (listed for `video/av01` in `/vendor/etc/media_codecs_c2.xml`), but it was never used. The aerial session above created 103 dav1d decoder instances, according to the app's logcat (`CCodec: Created component [c2.android.av1-dav1d.decoder]`). That includes the Topo50 decoders made at startup. Whether the hardware decoder would cost less per tile is a question for the imagery owners. It was not measured here.

## APK and AAB size

Measured on 2026-11-03 at 21:25, when every build had libraries for arm64-v8a and x86_64. Bytes are as stored: native libraries were then stored uncompressed and page-aligned in every APK. Releases for GitHub and F-Droid now have them [compressed](#compressed-and-stored-2026-12-29).

| Artefact | Size |
| --- | --- |
| Debug APK | 77.4 MB (77,435,239 B) |
| Release APK, signed | **45.4 MB** (45,422,467 B) |
| Release AAB, signed (upload artefact) | 29.0 MB (28,956,374 B) |
| **Download for one arm64-v8a phone (SDK 36, 480 dpi), from the AAB** | **20.9 MB** (20,924,173 B) |
| Download per ABI (min–max over other dimensions) | arm64-v8a 20.92–20.95 MB, x86_64 20.98–21.01 MB |

The download figures come from bundletool 1.18.3 (`bundletool-all` from GitHub, digest checked against the release asset):

```sh
build-apks --bundle=…/androidApp-release.aab --output=app.apks
get-size total --apks=app.apks --device-spec=arm64.json   # {"supportedAbis":["arm64-v8a"],"supportedLocales":["en-NZ"],"screenDensity":480,"sdkVersion":36}
get-size total --apks=app.apks --dimensions=ABI
```

Contributors (MB as stored):

| Part | Release APK | Debug APK | AAB |
| --- | --- | --- | --- |
| `libmaplibre.so` arm64-v8a / x86_64 | 13.03 / 13.62 | same | 4.56 / 4.63 (compressed) |
| Bundled Anchorage pack (`assets/packs`) | 8.54 | 8.55 | 8.50 |
| Bundled aerial pack (`assets/imagery`) | 5.33 | 5.33 | 5.09 |
| dex | **3.66** | 35.26 | 1.80 |
| Glyphs | 0.78 | 0.80 | 0.78 |
| res + resources.arsc | 0.27 | 0.65 | 0.18 |
| Notices | 0.04 | 0.05 | 0.04 |

- R8 cuts dex by 90 %. Only the MapLibre classes that its C++ names are kept whole ([release.md](release.md)); keeping all of its Java surface, as builds up to 12 did, cost another 0.47 MB of dex.
- The two bundled demo packs, which W3's `t3/retire-pack` removes, are 13.9 MB of every APK and 13.6 MB of the AAB. Once they are gone, the arm64 download should be about 7 MB. That figure is computed, not measured. *Measured on `t3/retire-pack` after it removed them: 7,304,766 B for arm64 (unsigned AAB, same bundletool spec); see [offline-areas.md](offline-areas.md#demo-pack-retirement-2026-11-03-branch-t3retire-pack-from-main-3a9c39f).*
- The size history on this branch:
  - Before any ABI filter: release APK 68.0 MB (four ABIs), debug APK 100.3 MB.
  - With the x86 filter: release APK 54.6 MB and AAB 32.4 MB (three ABIs).
  - Dropping 32-bit ARM as well removed its 9.61 MB `libmaplibre.so` from each APK. The 54.6 MB and 45.4 MB APK sizes straddle the W2 and W3 merges, so they do not differ by exactly that.
  - 2026-12-29, unsigned, with the vector Topo library in Blood alone: release APK 37.4 MB to 30.2 MB (37,418,161 to 30,159,908 B), AAB 32.9 MB to 30.0 MB (32,903,705 to 30,031,548 B). For arm64-v8a the library went from 2,395,944 to 1,725,224 B; the x86_64 one, 6,571,688 B, is gone, as Blood 0.0.25 does not compile for Android on x86_64.
  - With arm64-v8a libraries alone, the same day: release APK 18.3 MB (18,258,609 B), AAB 19.4 MB (19,444,713 B), both unsigned.
  - With only the MapLibre classes that its C++ names kept whole, the same day: release APK 17.7 MB (17,734,529 B), AAB 19.2 MB (19,154,092 B), both unsigned.
  - With [MapLibre linked smaller](../tooling/maplibre/README.md#linking), the same day: AAB 19.2 MB to 18.9 MB (19,159,862 to 18,930,763 B). With the libraries and dex compressed as well, the APK for GitHub went from 17.8 MB to 8.8 MB (17,767,421 to 8,845,761 B). All unsigned.

### Compressed and stored, 2026-12-29

The APK for GitHub and F-Droid has its libraries and dex compressed ([release.md](release.md#how-the-apk-is-packed)). Measured with five forms of the benchmark build side by side on one emulator, each with its own application ID and the same data:

| Form | APK | On the phone once installed |
| --- | --- | --- |
| Before: all stored | 17,755,153 B | 17,915,949 B |
| MapLibre linked smaller, all stored | 17,163,881 B | 17,324,677 B |
| MapLibre linked smaller, only libraries compressed | 11,018,205 B | 22,542,977 B |
| MapLibre linked smaller, only dex compressed | 14,984,809 B | 19,697,257 B |
| MapLibre linked smaller, both compressed: what is released | **8,841,333 B** | 24,917,757 B |

On the phone means the whole code folder: the APK, the unpacked libraries, and Android's own `base.odex` and `base.vdex`, the last of which holds the dex when the APK has it compressed. Android compiles the app later by what is used of it. That adds 8.5 to 8.8 MB to either form: 26.4 to 26.7 MB before, 33.5 to 33.7 MB now. The code it makes was for x86_64 here, so a phone's will be of another size.

**Cold starts are the same.** Milliseconds, medians, first frame and CPU time of the main thread over the first 5 s:

| Before the start | Starts of each | Before: first frame, CPU | Compressed: first frame, CPU |
| --- | --- | --- | --- |
| As installed, files in memory | 20 | 692, 710 | 679, 715 |
| As installed, no file in memory | 20 | 769, 735 | 770, 740 |
| Compiled by its profile, files in memory | 10 | 596, 550 | 596, 560 |
| Compiled by its profile, no file in memory | 13 and 12 | 843, 670 | 740, 625 |
| Android's files of the app deleted, no file in memory | 10 | 1,052, 945 | 1,090, 1,035 |

With no file in memory a start reads as much from storage in both forms, 48 to 59 MB, most of it the app's own data. In the last row Android has to unpack the dex into memory at each start. It makes those files when it installs an app, so that state is rare; it is the one where compressed dex costs something, some 90 ms of CPU in ten noisy starts.

A second set, of signed releases, agrees: the main thread took 665 ms before and 690 compressed with the files in memory (22 starts of each), 670 and 685 with none (12 of each). Within the rounds neither form was faster more often than chance allows.

- **Installing** takes a fraction of a second either way. A first installation: 377 ms before and 399 compressed, in a second set 280 and 311 (ten of each in both). An update: 376 and 554 ms (16 of each), in the second set 287 and 322 (12 of each). The page cache was emptied before each.
- **Memory** 30 s after a start, untouched: 201 MB in both (four each, 191 to 205 before and 194 to 203 compressed).
- **Pictures**: the five forms drew the same Topo50 view without one pixel of the map that differed. So did the first and the last form for Topo50, Topo250, aerial photos with and without DOC tracks, and OSM. A start can put the whole map one pixel aside, in either form.
- **Updating** with the app's own updater, from a stored build 12 to a compressed 13 and on to a stored 14, signed by a throwaway key and offered by a server on loopback: both installed, and the 27 files with the app's data had the same checksums after the update as before.

Conditions: Android 16 on x86_64, 4 cores, software Vulkan, the arm64 libraries translated; forms in turns, the order changing each round; load of the host 2 to 18, and 16 to 29 for the last row. The host's disk is much faster than a phone's, so the equal amounts read say more about a phone than the times do. Nothing here was measured on one.

## Emulator (secondary)

These runs predate the W2 and W3 merges (main `a587781` to `eb801c9`, release `2026.11-nz7`).

- **Device**: AVD `Bushline_Release`, Pixel 6a profile (1080 × 2400, 420 dpi), `system-images;android-36;google_apis;x86_64` r7, Android 16, 4 vCPU, 3 GB RAM, KVM.
- **GPU**: SwiftShader, i.e. software OpenGL ES 3.0 on the host CPU.
- **Host**: Linux x86_64, shared with two other emulators, Gradle daemons and a nice-19 imagery worker. Host swap was full (9.0 of 9.0 GB), so expect high variance.
- **Builds**: debug, and a release signed with a throwaway key.

### Cold start

Method: `am start -W -S -n nz.bushline.app/.MainActivity`, reading `TotalTime`, after `am force-stop` and a 3 s pause. 10 runs each. The process is cold, but the page cache is not dropped. The permissions were granted beforehand.

| Build | Compilation state | Median | Min | Max |
| --- | --- | --- | --- | --- |
| Debug | as installed (JIT) | 2050 ms | 1610 | 2752 |
| Release | as installed by adb (`verify`) | 1708 ms | 1121 | 1984 |
| Release | `cmd package compile -m speed-profile -f` | 910 ms | 759 | 1657 |
| Release | `cmd package compile -m speed -f` (full AOT) | 960 ms | 695 | 1598 |

Runs, in order:

- Debug: 2661 2067 1652 1980 2498 2752 1610 1717 2033 2111
- Release, verify: 1513 1664 1901 1796 1507 1121 1984 1752 1799 1500
- Release, speed-profile: 933 1657 881 759 772 1004 1291 1040 825 886
- Release, speed: 921 1080 695 1123 887 1598 960 1094 944 960

`speed-profile` is close to the state an installed app reaches after background dexopt: Compose and AndroidX ship their own baseline profiles in the APK, and `profileinstaller` is already a transitive dependency. The same caveat as in the phone section applies: these runs were compiled after earlier launches, so their JIT samples are included.

On the emulator, full AOT measured no better than `speed-profile`. Under SwiftShader, frame jank is dominated by software GL.

### Memory and frames during pan/zoom

Method: release build (`speed-profile`), started at the default Anchorage camera. The scripted gestures go through the codeslop `agent-device` CLI: two rounds of pan left, pan up, pinch ×2, pan right, pan down and pinch ×0.5, with 1–2 s pauses (about 40 s). Measured:

- `dumpsys gfxinfo nz.bushline.app` (reset first), which covers the HWUI/Compose overlay only.
- `dumpsys SurfaceFlinger --latency` on the map's own `SurfaceView` layer, polled every 1.5 s and merged by present time. MapLibre draws on its own GL surface, so gfxinfo does not see map frames. Gaps over 250 ms are treated as idle and dropped.
- `dumpsys meminfo nz.bushline.app` TOTAL PSS straight after the session, without a forced GC.

| Basemap | UI frames, janky | UI p50 / p90 / p99 | Map frames | Map interval p50 / p90 / p99 | Map > 33 ms | PSS |
| --- | --- | --- | --- | --- | --- | --- |
| Topo50 (live raster) | 185, 74.1 % | 34 / 81 / 121 ms | 440 | 25.3 / 59.3 / 112.4 ms | 31.5 % | 174 MB (177,931 KB) |
| Aerial (live AVIF) | 170, 82.9 % | 48 / 85 / 121 ms | 383 | 39.1 / 79.1 / 126.5 ms | 63.4 % | 214 MB (218,983 KB) |

With software GL and a memory-starved host, these frame times show the emulator's limits, not the app's. Use them only to compare builds on this same setup. 

## StrictMode (debug)

Debug builds enable `detectAll()` thread and VM policies with `penaltyLog()` (`BushlineApplication`). Violations were collected on the emulator, twice:

- **Before the W2 and W3 merges**: launch, pinch and pan on Topo50, switch to aerial and OSM, open the Library and notices pages, and start, pause and end a followed-section recording.
- **On current main (`3a9c39f`)**: launch, pinch and pan, layer switches, then the Library, Offline maps, Sources & licences and notices pages. Accessibility snapshots kept timing out on the loaded emulator, so this session was shorter. The layer previews did not render, and no recording was made.

Current main (44 unique violations):

| Count | Violation | First app frame | Owner | Status |
| --- | --- | --- | --- | --- |
| 20 | DiskRead, up to 185 ms | `BushlineApplication.onCreate` → `MapLibre.getInstance` loading `libmaplibre.so` | W4 | Kept. It is one library load seen through several I/O calls; see "Startup opportunity". |
| 4 | DiskRead, up to 865 ms | `map.MapHost` → `MapLibreMapOptions.createFromAttributes` | W2 (`map/*`) | Reported. Still present after W2's merge. |
| 8 + 1 | DiskRead + DiskWrite, up to 5 ms | `map.LayerFiles.dir` from a `MapHost` effect on the main dispatcher | W2 (`map/*`) | Reported. Still present. |
| 7 | DiskRead, up to 97 ms | `pack.InstalledPack.bytesOnDisk`, now called while composing W3's `OfflinePage` (it used to be `LibraryPage`) | W3 (`pack/*`, `OfflinePage`) | Reported. It moved and remains. |
| 2 + 2 | UntaggedSocket | `download.OriginHttpTransport` (metadata) and `tileapi.TileInterceptor` (MapLibre's OkHttp client) | tile API / download | Reported. Only affects per-tag traffic accounting. |

Gone or not reproduced since the first session:

- MapLibre `MapSnapshotter.createTextView` IncorrectContextUse (16) from layer previews. Previews did not render in the second session, so this is unconfirmed rather than fixed.
- `map.AlidadeStyle.localRasterUrl` DiskRead (1).

No violation came from W4's own new code. Notices are read on `Dispatchers.IO`.

2026-12-29, launch alone, 20 s with everything stored: the loading of `libmaplibre.so` (10 reads, one library load) and two untagged sockets. The reads of `MapHost` and `LayerFiles` above are gone.

## Polish and performance (W9), 2026-11-04

All numbers here are from the **emulator** `Bushline_Test` (Android 16, x86_64, SwiftShader GL, host shared with two other emulators and a coverage worker), not a phone. They compare builds on that one setup. Phone confirmation is pending: the Pixel 9 Pro was back with the user. Live data came from release `2026.11-nz9`/`nz10` on the dev server.

**Measuring.** `nz.bushline.app.Perf` adds trace sections and, after `adb shell setprop log.tag.BushlinePerf DEBUG`, timing lines in logcat: spans (`tap.hitTest`, `tap.handle`, `plan.legs`, `plan.overlay`, `doc.verify`, `doc.parse`, `release.decode`, `release.areas`, `doc.mapFiles`) and marks in milliseconds after process start (`release.loaded`, `doc.published`, `style.loaded`, `doc.onMap`, `map.fullyRendered`). It logs nothing by default. The `benchmark` build is now `profileable` from the shell.

### Plan-mode taps

Method: benchmark build, plan mode at Tongariro, driven through `agent-device`. Latency runs from the tap's touch-up (`MotionEvent.eventTime`) to the plan overlay being set on the map. It is logged as `plan.overlay … after touch-up`, twice per tap (straight legs first, then routed ones). Two runs of 8 spaced taps each, then 6 taps 150 ms apart with up to 100 px jitter.

| | Touch-up to point on the map | 6 quick taps |
| --- | --- | --- |
| Before | 312–567 ms | 0 points added; the map zoomed in three times |
| After | 17–144 ms | 6 points added |

- **Cause.** MapLibre 13.7.1 reports a map click from `onSingleTapConfirmed` (checked in the AAR's bytecode), only after Android's 300 ms double-tap timeout. A second tap inside that window becomes a double-tap zoom if it is near the first. If it is further away, it cancels the first tap's confirmation, and that tap is lost.
- **Fix.** While a plan is open, `QuickTaps` watches the MapView's touches without consuming them and reports each tap on touch-up. Double-tap zoom is off while planning. Pans and long presses are untouched (pan checked on the device; long press drops no point in plan mode either way).
- **Main-thread work per tap, measured.** On the benchmark build, `tap.hitTest` (four `queryRenderedFeatures`) took 0.4–7.6 ms and `tap.handle` 1–10 ms. On the debug build from a fresh process, while the national graph was being built, they took ≤ 2.6 ms and 2–28 ms. Legs route off the main thread in ≤ 8 ms each (≤ 25 ms in debug).
- **Not reproduced.** W8's "taps took seconds" did not reproduce in either build. The 300 ms confirmation, on a busy emulator whose UI frames ran at p50 28–65 ms, is the likely cause.

### Stored DOC on later launches

Method: cold launches (`am force-stop`, 3 s pause, `am start -W`) with the national DOC dataset and release stored, reading `Perf` marks; `doc.onMap` is when the slim copies are set on the style's sources. The debug build also had one 27 MB offline area installed.

| Build | Before: `doc.onMap` | After: `doc.onMap` |
| --- | --- | --- |
| Benchmark (warm runs) | 1,179–1,444 ms (5 runs) | 788–1,108 ms (3 runs; the 2 straight after install took 1,668–1,826 ms); final code (review round 3): 725–1,627 ms (4 runs), `doc.onMap` within 2 ms of `style.loaded` |
| Debug, one area installed | 2,340–3,757 ms (6 runs) | 1,664–2,848 ms (5 runs) |

Where the time went, before:

- **The style waited for the area store.** `TileRuntime` opened `AreaStore`, then read the persisted release, and the style waits for that release. Opening the store hashed every installed area object on `DownloadStore` recovery, and again when `AreaStore.refresh` took its first lease. With one 27 MB area that took 2.2–2.9 s in debug, and it grows with the user's offline areas.
- **The parse was on the path.** `DocRepository` verifies the stored files (30–190 ms) and then parses them: 0.4–0.9 s in benchmark, 1.7–2.9 s in debug. The map only needed slim copies that were already on disk.
- **One more step after the style loaded.** The DOC effect needed a recomposition and an IO hop after the style loaded: 300–490 ms on the benchmark build.
- **Not causes.** Rewriting the slim copies (0.2–1 ms, since they are kept per revision) and the style build (5–50 ms) were not to blame.

After:

- The persisted release is published before the area store opens. Tile requests wait on a latch until it is open, so an installed tile is never answered as missing.
- Each area object is hashed once per process. A memo keyed on length and mtime catches a changed file: `DownloadStoreTest.anObjectIsHashedOncePerProcessUnlessItChanges`.
- `DocRepository.stored` publishes the stored snapshot's revision as soon as its files verify. The map draws the slim copies written for that revision without waiting for the parse.
- The copies are applied in the same step that loads the style.

The debug build still spends 1.2–1.8 s opening the area store. The style and DOC no longer wait for it, but every tile request still does, live tiles included, because the interceptor looks in installed areas first. So the basemap's first tiles are no earlier than before.

### Memory

- **The national route graph is released when no plan is open.** `PlanMath` used to keep the national `LineGraph`, and `PlanLegs` its line bounds and leg cache, for the life of the process. Method: debug build, Bark Bay, Java heap after a forced GC (`kill -10` via `run-as`), two runs each.

  | | Before plan | Planning (3 points) | After the plan closes |
  | --- | --- | --- | --- |
  | Before | 50.6 MB | 83.2 MB | 83.2 MB (PSS 279–282 MB) |
  | After | 50.6 MB | 83.2 MB | 52.3 MB (PSS 249 MB) |

  The next plan rebuilds the graph off the main thread: 0.2–0.7 s on the JVM here, and 0.9–1.5 s on the emulator when W2 measured it.

- **MapLibre tile settings: measured, not changed.** `MapMemoryProbe` is an opt-in device test. It moves the app's own map through the same 32 views (Tongariro, z13 and z15) on live tiles, waits for idle at each, then reads memory. It sets the chosen option on the map first and runs one process per variant: `-e mapMemory Topo50|Aerial [-e prefetchDelta N] [-e tileCache false]`. Debug build, three runs each after a warm-up, PSS in MiB with idle median in ms:

  | Basemap | Default | `prefetchZoomDelta` 2 | `prefetchZoomDelta` 0 | `setTileCacheEnabled(false)` |
  | --- | --- | --- | --- | --- |
  | Topo50 | 361–374 (729–772 ms) | 325–356 (685–764 ms) | 308–331 (509–660 ms) | 254–343 (770–816 ms) |
  | Aerial | 336–341 (738–775 ms) | 298–385 (734–789 ms) | 294–373 (627–689 ms) | 266–288 (760–914 ms) |

  - **Tile cache off.** This gives the largest consistent drop on aerial, 48–75 MiB. But tiles that leave the view are dropped, and panning back decodes their AVIF again (15–30 ms a tile on this emulator). That costs CPU and battery, which this setup cannot measure.
  - **`prefetchZoomDelta` 0.** This saves memory on Topo50 only and shows blank areas, rather than coarse parents, while tiles load.
  - Neither is a cheap, safe change without phone numbers, so the defaults stay. Run the probe on the Pixel to decide.
  - On this emulator `summary.graphics` reads 0: SwiftShader's GL memory is counted in the native heap.

### Route snapping evidence

From the national DOC files on the device: 3,257 tracks in 4,611 parts, and 953 huts.

- **Huts to the nearest track.** 734 huts have a track within about a kilometre. Of those, the median distance is 14 m, 69% are within 35 m (the usual tap snap) and 81% within 75 m. Beyond that the distances trail off with no natural break: 28 at 75–100 m, 32 at 100–150 m. A tapped hut or campsite therefore places its point on the nearest track within 75 m. Campsites sit further out (median 52 m).
- **Track ends near another record.** Per metre of distance to the other record's line, ends number 205 at 0–2 m, 117 at 2–4 m, 64 at 4–6 m, 44 at 6–8 m, 26 at 8–10 m and 12 at 10–12 m. Beyond 12 m the rate is a flat 6–14 per metre, the background rate of unrelated lines. So 12 m stays the join distance.
- **The missed junctions.** 538 ends were within 12 m of another record's line but more than 12 m from any of its vertices. These are T junctions onto long segments that the vertex-only rule never joined. Of these, 464 meet the line at 30° or more (median 3 m away), and 74 run closer to parallel. Ends now join the line itself when they meet it at 30° or more. On the national data this adds 510 junction links, from ends that did not already join that record at a vertex. Building the graph took 261–687 ms on the JVM, against 217–615 ms for the old rule back to back on the same loaded host: no clear difference. Ends 8–12 m from a line are only about twice as common as unrelated ones, so a few of the new links in that band may join tracks that do not truly meet. The 30° rule and the 12 m limit keep that small.

**Hut snapping trade-off.** A tapped hut's point moves onto the track, as the request specified, so the route stops up to 75 m short of the hut and leaves that distance out. A hut across a stream from a track that does not reach it would also be attached to that track. Keeping the hut as the end and letting only its leg snap 75 m would avoid both; that needs a per-point hut flag in `PlanDraft`, and is not done.

### Smaller fixes

- **CompassHub.** `ContextCompat.getDisplayOrDefault` on the application context logged a warning on every compass sample: 130 in 5 s. Asking `DisplayManager` for the default display gives the same rotation, and 0 warnings in 8 s.
- **Aerial proofs.** These are restored on six published tiles, 11 KB in total (assets/aerial/README.md). Coverage edge 0–2 px from its projection, with a 2 px ramp. Colour blocks within 2 levels of the platform decode. BitmapFactory decode median 15–17 ms per tile. A second pan pass adds no PSS.
- **Rename tick (investigated, not changed).** The report was that the first tap on "Save name" is missed with the keyboard up. With Gboard showing on the emulator, the first tap renamed the route in 5 of 5 tries, so it is not reproduced. The emulator normally runs the test driver's invisible IME.
- **GPX picker (investigated, not changed).** Our `OpenMultipleDocuments` picker lists `.gpx` files as enabled: MediaStore types them `application/octet-stream`, which the filter accepts. On the emulator one tap opens a file when the injected touch lasts 60 ms. With the driver's default near-zero hold, nothing happens until a long press starts selection. A single-document picker started from the shell behaved the same way. This is an input-injection artefact, not our intent or MIME filter.

## Startup and map scrolling, 2026-11-10

All numbers here are from the **emulator** `Bushline_Release` (Android 16, x86_64, 4 vCPU, software Vulkan), on a host that was busy throughout (load average 20–40: two other emulators and the coverage worker). They show where time goes and compare builds on that one setup. No phone was connected, so nothing here is phone evidence; `MapScrollProbe` and the `Perf` marks below are there to repeat it on one. Live data was release `2026.11-nz14`.

### Scrolling: the main thread

MapLibre applies gestures and camera animations on the main thread, so anything else that thread does during a pan delays the map. Method: `MapScrollProbe` (below) pans at two screen widths a second for 12 s; `simpleperf record -g` on the debug build during the pan.

Before, the main thread was the busiest thread in the process (39.7% of samples), and 70% of its time was Compose: 35% recomposing and 32% redrawing. The compass tape, the compass button and the scale ruler recomposed and redrew on every camera frame, although a pan changes neither bearing nor (visibly) scale. The compass was also fed to every page twice a second, which recomposed the whole screen.

| Debug build, 12 s pan | Main-thread CPU |
| --- | --- |
| Before | 3.5–4.5 s |
| After | 0.9–1.0 s |

The "after" figure includes the probe's own listeners and the debug-only `FrameStats`. Changes:

- The instruments read bearing, heading and scale through derived state, in the draw phase, so they redraw only when the value they show changes (`Instruments.kt`). The ruler's scale moves in steps of 0.25%, which keeps its ticks within about 1.5 px.
- `ShellViewModel.liveCamera` is published only when bearing or scale changes, so a pure pan writes no Compose state at all.
- The sampled compass reaches `LiveUi` only while the Position page is on the stack.

Frame intervals on this emulator are set by software rendering (35–45 ms a frame) and say nothing about a phone.

### Startup: what the first tiles wait for

Method: benchmark build, `am start -W -S` after `am force-stop` and 3 s, ten runs, `speed-profile`, reading `Perf` marks. The package had one 21 MB offline area installed. "Before" is the benchmark APK archived on 2026-11-07 (`build/performance/final/Bushline-optimized.apk`), which is this tree without today's changes.

| Median (range), ms | Before | After |
| --- | --- | --- |
| First frame (`TotalTime`) | 1,398 (961–1,935) | 1,475 (887–1,645) |
| Style loaded, after the first frame | 724 (145–1,420) | 62 (0–301) |
| Map fully rendered, after the first frame | 2,257 (1,247–2,828) | 1,782 (1,061–2,465) |
| `release.decode` | 1,026 (543–1,719) | 850 (596–1,165) |

- **The style waited for the release, then for the main thread.** It was built only after the stored release had been hashed and parsed, and then took two hops to a background thread and back. Each hop waited about 400 ms behind a main thread busy with its first frames (`map.ready` to `style.set`: 770–1,470 ms). `StyleLoader` now keeps the last style built, reads it while the map view is starting and sets it as soon as the map is ready (52–125 ms). The release's own style is still built, and replaces the kept one only if it differs. The first launch after an install has no kept style and takes the old path.
- **A hidden pinned image stopped the map ever finishing.** MapLibre 13.7.1's `RenderImageSource::isLoaded()` is true only once the image has been drawn. With a hidden image layer in the style the map never reported a complete frame or went idle, so the launch cover always waited its 1.5 s fallback. Hidden images are now left out of the style (`UserOverlays`). An image smaller than two pixels on screen still has this effect; that needs the one-line fix in the native build.
- **Decoding a release.** Its layers now decode on two threads, and a snapshot is decoded once however many offline areas carry a copy of it (`MetadataClient.decode`).
- **Tried and removed: loading `libmaplibre.so` on its own thread.** It deadlocked the benchmark build at startup: the main thread initialising a MapLibre class waits for the loader, while `JNI_OnLoad` on the loading thread waits for that class. The debug build did not show it.

New marks: `map.ready`, `style.set`, and spans `style.wire` and `release.coverage`.

### Vector detail under the raster basemaps

In Topo and Aerial the OSM land cover, streams, roads and buildings were parsed, uploaded and drawn beneath an opaque raster. They are now hidden once the raster covers them: a level above the zoom where it starts drawing, and shown again half a level before it stops (`AlidadeStyle.underRaster`). Land and water stay as the backdrop while raster tiles load and outside their coverage. The trade: on a slow connection the roads and forest no longer show while a raster tile is on its way.

| Draw calls a frame, mean (p90) | Before | After |
| --- | --- | --- |
| Topo, zoom 14 | 57 (126) | 43 (84) |
| Aerial, zoom 16 | 50 (80) | 35 (49) |

### Installed objects are verified once, not at every start

Tile requests wait for the area store to open, and opening it hashed every installed object on each launch (`release.areas` about 1.5 s here with one 21 MB area), growing with the total size of a user's offline areas. The store now keeps a record of verified objects (`areas/verified`: hash, length, mtime) and hashes an object again only when its length or mtime has changed. Damage that changes neither is no longer caught at start-up; a lost record costs one round of hashing. Not timed after the change.

### Not yet broken down

- **After the style, the cover waits for everything.** "Fully rendered" includes the national DOC GeoJSON and every tile; that is now the longest part of a launch here (1.1–2.5 s).
- One launch out of fifteen on the emulator, straight after an instrumented run, showed the map area blank 12 s in. It did not recur in thirteen more launches and has no explanation yet.

### MapScrollProbe

`MapScrollProbe` is an opt-in device test: constant-speed pans out and back over the live map, twice per basemap, logging one JSON line per pass under the `MapScrollProbe` tag. It reports map frame intervals, MapLibre's encode and GPU times, draw calls, how late the main thread ran its frame callbacks, CPU time by thread, tile request-to-parsed times per source and the time to settle after the camera stops.

```sh
adb shell am instrument -w -e class nz.bushline.app.MapScrollProbe -e bushlineScroll true \
  -e scrollBasemaps Topo,Aerial -e scrollLabel after nz.bushline.app.test/nz.bushline.app.BushlineTestRunner
```

Optional: `scrollScreensPerSecond`, `scrollZoom`, and the experiment switches `scrollHide` (layer ID prefixes, hidden once at the start of each basemap), `scrollHillshade` and `scrollPrefetchDelta`, which change the running map so one APK measures both sides. Use `-Pbushline.testBuildType=benchmark` for release code, and `dumpsys SurfaceFlinger --latency` for presented frames.
