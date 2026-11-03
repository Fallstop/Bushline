# Performance baselines

Measured on 2026-11-03 by workstream W4. **Every runtime number here is from an emulator, not a phone.** They are baselines to compare later builds against on the same setup. They make no claim about a real device's speed, smoothness or battery.

## Setup

- **Device**: AVD `Bushline_Release`, Pixel 6a profile (1080 × 2400, 420 dpi), `system-images;android-36;google_apis;x86_64` r7, Android 16, 4 vCPU, 3 GB RAM, KVM.
- **GPU**: SwiftShader, i.e. software OpenGL ES 3.0 on the host CPU (`dumpsys SurfaceFlinger`: "Google SwiftShader"). Map rendering cost is therefore host CPU cost, so frame times say nothing about a phone GPU.
- **Host**: Linux x86_64, shared with two other emulators, Gradle daemons and a nice-19 imagery worker. Host swap was full (9.0 of 9.0 GB) during the runtime measurements, so expect high variance.
- **Builds**: commit of this document's branch, with `-Pbushline.apiOrigin` pointing at the dev tile server (release `2026.11-nz7`).
  - Debug: debuggable, StrictMode logging on.
  - Release: R8, resource shrinking, signed with a throwaway key.

## Cold start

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

`speed-profile` is close to the state an installed app reaches after background dexopt: Compose and AndroidX ship their own baseline profiles in the APK, and `profileinstaller` is already a transitive dependency. See the caveat below.

**No app Baseline Profile was added yet.** On this setup, full AOT (`speed`) measured no better than `speed-profile` (960 ms against 910 ms, inside the run-to-run spread), so there was no startup gain to show. That is not a strict upper bound: `speed` builds no app image, and a startup profile also lets R8 lay out dex for startup. The `speed-profile` row was also compiled after earlier runs, so its profile includes their JIT samples, not just the bundled profiles. Under SwiftShader, frame jank is dominated by software GL, so a jank gain could not be shown either. Settle the question on a phone, resetting with `cmd package compile --reset` between states.

**Startup opportunity, not taken.** In debug, StrictMode attributes 208–210 ms on the main thread to loading `libmaplibre.so` inside `MapLibre.getInstance` in `Application.onCreate`. `TileRuntime.start()` calls `MapLibre.setConnected`, which needs that instance, so the load cannot overlap app setup without moving MapLibre's initialisation next to the first `MapView` (W2's `map/*`). Worth measuring on a phone first.

## APK size

Bytes as stored in the APK (native libraries are stored uncompressed and page-aligned, as Android requires for direct mapping).

| Build | Size |
| --- | --- |
| Debug APK | 100.3 MB (100,324,395 B) |
| Release APK, four ABIs (before the x86 filter) | 68.0 MB (67,996,939 B) |
| Release APK, arm64-v8a + armeabi-v7a + x86_64 | **54.6 MB** (54,578,293 B) |
| Release AAB (upload artefact, compressed) | 32.4 MB (32,412,153 B) |

Main contributors in the release APK:

| Part | Release | Debug |
| --- | --- | --- |
| `libmaplibre.so` x86_64 / arm64-v8a / armeabi-v7a | 13.61 / 13.02 / 9.61 MB | same, plus x86 13.39 MB |
| Bundled Anchorage pack (`assets/packs`) | 8.54 MB | 8.55 MB |
| Bundled aerial pack (`assets/imagery`) | 5.33 MB | 5.33 MB |
| dex | **3.55 MB** | 34.78 MB |
| res + resources.arsc | 0.27 MB | 0.64 MB |
| Glyphs (`assets/glyphs`) | 0.46 MB | 0.47 MB |
| Notices (`assets/notices`) | 0.01 MB | 0.02 MB |

- The debug APK is large mainly because of four renderer ABIs (49.6 MB) and unshrunk dex (34.8 MB). The bundled demo fixture is 13.9 MB of it.
- R8 cuts dex by 90 %.
- Keeping MapLibre's Java surface whole costs 0.57 MB of that dex ([release.md](release.md)).
- An arm64 phone installing from the AAB would get one renderer ABI. Computed from the parts above (not measured with bundletool), that is about 31.4 MB with the fixture, or about 17.5 MB once W3 removes it.

## Memory and frames during pan/zoom

Method: release build (`speed-profile`), started at the default Anchorage camera. The scripted gestures go through the codeslop `agent-device` CLI: two rounds of pan left, pan up, pinch ×2, pan right, pan down and pinch ×0.5, with 1–2 s pauses (about 40 s). Measured:

- `dumpsys gfxinfo nz.bushline.app` (reset first), which covers the HWUI/Compose overlay only.
- `dumpsys SurfaceFlinger --latency` on the map's own `SurfaceView` layer, polled every 1.5 s and merged by present time. MapLibre draws on its own GL surface, so gfxinfo does not see map frames. Gaps over 250 ms are treated as idle and dropped.
- `dumpsys meminfo nz.bushline.app` TOTAL PSS straight after the session, without a forced GC.

| Basemap | UI frames, janky | UI p50 / p90 / p99 | Map frames | Map interval p50 / p90 / p99 | Map > 33 ms | PSS |
| --- | --- | --- | --- | --- | --- | --- |
| Topo50 (live raster) | 185, 74.1 % | 34 / 81 / 121 ms | 440 | 25.3 / 59.3 / 112.4 ms | 31.5 % | 174 MB (177,931 KB) |
| Aerial (live AVIF) | 170, 82.9 % | 48 / 85 / 121 ms | 383 | 39.1 / 79.1 / 126.5 ms | 63.4 % | 214 MB (218,983 KB) |

With software GL and a memory-starved host, these frame times show the emulator's limits, not the app's. Use them only to compare builds on this same setup. The difference between Topo50 and aerial (slower frames, about 40 MB more PSS) is consistent with AVIF decoding and larger textures, but it needs confirming on a phone.

## StrictMode (debug)

Debug builds enable `detectAll()` thread and VM policies with `penaltyLog()` (`BushlineApplication`). Session: launch, pinch and pan on Topo50, switch to aerial and OSM, open the Library and notices pages, and start, pause and end a followed-section recording. StrictMode logged 56 unique violations:

| Count | Violation | First app frame | Owner | Status |
| --- | --- | --- | --- | --- |
| 10 | DiskRead, ~208 ms | `BushlineApplication.onCreate` → `MapLibre.getInstance` loading `libmaplibre.so` | W4 | Kept; see "Startup opportunity" above. It is one library load seen through several I/O calls. |
| 15 | DiskRead, up to 115 ms | `pack.InstalledPack.bytesOnDisk`, called while composing `LibraryPage` | W3 (`pack/*`) | Reported. The pack is being retired. |
| 16 | IncorrectContextUse | MapLibre `MapSnapshotter.createTextView` (layer previews, application context) | W2 (`map/Previews.kt`) | Reported |
| 6 + 1 | DiskRead + DiskWrite | `map.LayerFiles.dir` from a `MapHost` effect on the main dispatcher | W2 (`map/*`) | Reported |
| 4 | DiskRead, up to 108 ms | `map.MapHost` → `MapLibreMapOptions.createFromAttributes` | W2 (`map/*`) | Reported |
| 1 | DiskRead | `map.AlidadeStyle.localRasterUrl` from `addImagery` | W2 (`map/*`) | Reported |
| 2 + 1 | UntaggedSocket | `tileapi.TileInterceptor` (MapLibre's OkHttp client) and `download.OriginHttpTransport` | tile API / download (W1, W3) | Reported. Only affects per-tag traffic accounting. |

No violation came from W4's own new code (notices loading is on `Dispatchers.IO`).
