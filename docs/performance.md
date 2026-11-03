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

**Startup opportunity, not taken.** On the emulator's debug build, StrictMode attributes 185–210 ms on the main thread to loading `libmaplibre.so` inside `MapLibre.getInstance` in `Application.onCreate`. That figure is from the emulator; the load has not been measured on the phone. `TileRuntime.start()` calls `MapLibre.setConnected`, which needs that instance, so the load cannot overlap app setup without moving MapLibre's initialisation next to the first `MapView` (W2's `map/*`). Measure the load on a phone before reorganising.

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

Current code, measured on 2026-11-03 at 21:25. `abiFilters` is arm64-v8a plus x86_64 for every build type. Bytes are as stored: native libraries are stored uncompressed and page-aligned in APKs, which Android needs for direct mapping.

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

- R8 cuts dex by 90 %. Keeping MapLibre's Java surface whole cost 0.57 MB of dex, measured before the merges ([release.md](release.md)).
- The two bundled demo packs, which W3's `t3/retire-pack` removes, are 13.9 MB of every APK and 13.6 MB of the AAB. Once they are gone, the arm64 download should be about 7 MB. That figure is computed, not measured. *Measured on `t3/retire-pack` after it removed them: 7,304,766 B for arm64 (unsigned AAB, same bundletool spec); see [offline-areas.md](offline-areas.md#demo-pack-retirement-2026-11-03-branch-t3retire-pack-from-main-3a9c39f).*
- The size history on this branch:
  - Before any ABI filter: release APK 68.0 MB (four ABIs), debug APK 100.3 MB.
  - With the x86 filter: release APK 54.6 MB and AAB 32.4 MB (three ABIs).
  - Dropping 32-bit ARM as well removed its 9.61 MB `libmaplibre.so` from each APK. The 54.6 MB and 45.4 MB APK sizes straddle the W2 and W3 merges, so they do not differ by exactly that.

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
