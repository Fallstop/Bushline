# AV1 hardware decoding for raster tiles

Workstream W6, 2026-11-03. The user asked for "a deep dive into how we can use AV1 hardware decoding on as many phones as possible".

- Spike: `spikes/av1-hw/` is a standalone app, `nz.bushline.av1bench`. Production rendering is unchanged.
- Measurements: `spikes/av1-hw/measurements/`.
- Review ledger: [av1-hardware-decoding-review.md](av1-hardware-decoding-review.md).
- Every web source was accessed on 2026-11-03.

## Summary

1. **Today the hardware decoder is never used, and the decoder is not the bottleneck.**
   - MapLibre hands every tile to `BitmapFactory`, and Android's Skia passes AVIF to CrabbyAvif. CrabbyAvif creates a new `c2.android.av1-dav1d.decoder` for every image, two for tiles with alpha.
   - It picks hardware only if a system property is set, which apps cannot do.
   - Android 17 lets one process decode only one AVIF at a time.
   - On the Pixel 9 Pro a tile costs **p50 155 ms, at 6.2 tiles/s**. Four threads reach only **6.9 tiles/s**. Most of the time is spent creating and tearing down the codec.
2. **Owning the decode fixes this on every phone, with or without hardware:**
   - The app parses the AVIF container, feeds AV1 to **long-lived** MediaCodec sessions, converts YUV to BGRA in native code, and hands MapLibre an uncompressed BMP.
   - On the Tensor G4 hardware decoder: **p50 17 ms per tile and 51 tiles/s** on one thread; **282 tiles/s** with four sessions.
   - On the platform's software dav1d, kept alive: **p50 64 ms and 15 tiles/s**; **73 tiles/s** with four sessions.
   - Output is within ±1 of the platform on 76 tiles. Alpha is exact, and hardware and software outputs are bit-identical.
3. **CPU time per tile** (app plus codec processes): about 170 ms on the platform path, 68 ms for a dav1d session, 19 ms for a hardware session.
   - Energy is provisional: 16.7–28.5 mJ per tile on the platform path (n=2), 5.2–5.6 mJ for a dav1d session (n=2), 8.1 mJ for a hardware session (n=1).
   - Decode energy is small against the display. **The case for this work is tile latency and CPU contention, not battery.**
4. **Hardware AV1 decode is in roughly a quarter to two fifths of Android 16+ phones (estimate).**
   - It is present in flagship and upper-mid SoCs: Tensor, Snapdragon 8 Gen 2+, Dimensity 8000/9000, Exynos 2200.
   - It is absent from most mid and entry SoCs. So the software session is the main path for most phones, and hardware is a bonus.
5. **Recommendation:** build the app-owned decoder with three tiers: hardware session, then software session, then today's platform path per tile. The gate is a map-flight measurement on the phone (stage 1), which this workstream built but did not run.
   - Owning the decode does not bring 4:4:4: no MediaCodec AV1 decoder here offers it. It does allow bilinear chroma upsampling for Topo50.

## 1. Today's decode path

1. **MapLibre Native 13.7.1** (tag `android-v13.7.1`, commit `4cf121e515d8d065b57cd555a0b231ea27ff0e5d`, [source](https://github.com/maplibre/maplibre-native/tree/android-v13.7.1)):
   - `src/mln/tile/raster_tile_worker.cpp`: `RasterTileWorker::parse` calls `decodeImage(*data)` on a background worker.
   - `platform/android/src/image.cpp` copies the bytes into a Java `byte[]` and calls `BitmapFactory.decodeByteArray` without options, which gives ARGB_8888 premultiplied (`platform/android/src/bitmap_factory.cpp`).
   - `Bitmap::GetImage` (`platform/android/src/bitmap.cpp`) copies the pixels into a `PremultipliedImage`.
   - MapLibre has no image decoder of its own on Android. Its background `ThreadPool` has four threads (`src/mln/util/thread_pool.hpp`: `ParallelScheduler(3)`, so 1 + 3).
2. **Skia, in the Android framework** (`platform/external/skia`, `src/codec/SkCodec.cpp`):
   - In framework builds, AVIF goes to `SkAvifDecoder::CrabbyAvif`. Checked on `android16-release` `bcb0f77c44783b1800ba37641ba7ecab04f05e07` and `android17-release` `508606366e71a3daa933a4e08bc49b84e387ec18`.
   - It is not libavif, which only non-framework builds use, and not `SkHeifDecoder`, which comes after it on 16 and is gone from the list on 17.
   - `src/codec/SkCrabbyAvifCodec.cpp`: "Android uses MediaCodec for decoding the underlying image". YUV to RGB uses `AVIF_CHROMA_UPSAMPLING_FASTEST`, which is nearest neighbour.
   - **Android 17 only:** `onGetPixels` holds a static mutex "so that a single app process can only create one MediaCodec instance at a time" (b/447869238). This is absent from `android16-release` and `android16-qpr2-release`.
3. **CrabbyAvif** (`platform/external/rust/crabbyavif`; `android16-release` `9f3e32a2ffc45466eaed69ad522080cbf67f827b`, `android17-release` `c718caf5bc658d3f806a442666800781c66a5274`):
   - `src/codecs/android_mediacodec.rs` `get_codec_initializers` tries **`c2.android.av1-dav1d.decoder` by name first**. "Any `video/av01` decoder" comes first only when `prefer_hardware_decoder()` is true.
   - That needs the system property `media.stagefright.thumbnail.prefer_hw_codecs=true`. It also needs an item that is neither alpha nor gain map ("using hardware for that is unreliable"), profile 0 and 8-bit.
   - The property is unset on the Pixel 9 Pro (build `CP3A.261005.005`). Apps cannot set it, nor the `media.crabbyavif.debug.decoder` override.
   - `src/decoder/mod.rs` `create_codecs` makes one codec per item: colour, plus another for alpha. `initialize_impl` uses `AMediaCodec_createCodecByName` with `low-latency` 1 and `importance` 1. The codec is deleted when the decoder is dropped.
4. **Codec2:** the dav1d component runs in `media.swcodec`, over binder. Each tile creates and destroys one or two components. That is W4's 103 `CCodec: Created component [c2.android.av1-dav1d.decoder]` lines.

Colour handling is correct for Bushline's tiles:
- The `nclx` box says BT.709 primaries, sRGB transfer, BT.601 matrix, full range. For AVIF, CrabbyAvif lets the `colr` box override what MediaCodec reports (`copy_properties_from`).
- The platform output is **bit-identical to `avifdec -c dav1d -u nearest`** on all 76 checked tiles (section 4).

## 2. Routes to hardware decode

| Route | Verdict |
| --- | --- |
| A. Platform flag or hint | **None exists.** `BitmapFactory.Options` and `ImageDecoder` have no codec choice, and the switches are system properties. Even when the property is set, a codec is created per tile and the 17 mutex stays. |
| B. Batching through the platform | **Not possible.** One `decodeByteArray` call is one image, with its own codec. |
| C. App-owned decode on long-lived MediaCodec sessions | **Works; recommended.** Built and measured (below). |
| D. Bundled dav1d/libavif in the app | Only needed for AV1 4:4:4. It would add CPU decode on every phone. |
| E. MapLibre patch: raw-pixel hand-off or a decode hook | A later optimisation of route C. It saves the BMP step and one copy, at the cost of a fork. |

How the spike implements route C:

1. **Container** (`Avif.kt`, about 150 lines):
   - Reads `pitm`, `iinf`, `iloc` (method 0/1), `iprp`/`ipma`, the `auxl` alpha reference, `av1C` (passed as `csd-0`), `ispe` and `nclx`.
   - Bushline tiles have one item, no grid and an in-band sequence header (the `av1C` has no config OBUs). Every sampled colour item is profile 0, `seq_level_idx` 1, 4:2:0; the alpha items are monochrome.
   - Anything else is rejected, and that tile falls back to the platform.
2. **Sessions** (`Codec.kt`): one `MediaCodec` for colour and one for alpha. Each is configured once for 512×512 `video/av01` with YUV420Flexible output in ByteBuffer mode and fed one tile per input buffer, with increasing timestamps.
   - Each tile is a key frame with its own sequence header, so consecutive tiles form a valid stream. No flush or reconfigure is needed.
   - **Pitfall:** without `KEY_LOW_LATENCY`, the dav1d component holds frames until more input arrives. The first run timed out, and late frames could have been matched to the wrong tile.
   - Set low latency wherever `FEATURE_LowLatency` is advertised, and match each output to its input by timestamp. The spike drops and counts stale frames; there were none in the final runs.
   - The Pixel's hardware decoder doesn't advertise low latency, but returns each frame without more input.
3. **Conversion** (`yuv.cpp`): fixed-point BT.601 or BT.709, full or limited range, nearest or bilinear chroma, with the alpha plane merged in.
   - **Pitfall:** reading the hardware decoder's output buffer pixel by pixel cost **47 ms per tile**; the memory behaves as if uncached for the CPU, which is an inference.
   - Copying each plane with `memcpy` first brought conversion to **5–6 ms**.
4. **Hand-off:** the interceptor returns a 32-bit top-down BMP with a 122-byte header. `BitmapFactory` decodes it as a copy.
   - The tile source must be marked volatile (`Source.setVolatile(true)`, present in 13.7.1). Otherwise MapLibre's SQLite ambient cache stores a 1 MiB BMP per tile (`platform/default/src/mln/storage/database_file_source.cpp`: `if (res.storagePolicy == Resource::StoragePolicy::Volatile) return;`).
   - Today the AVIF tiles also land in that cache, on top of the app's 128 MiB OkHttp cache. Marking raster sources volatile is worth doing anyway.

## 3. Which phones have AV1 hardware decode

### What Android requires

- **Every handheld must decode AV1, in software if need be.** The [Android 16 CDD](https://source.android.com/docs/compatibility/16/android-16-cdd) §2.2.2 lists "[5.3/H-0-6] AV1" with no profile or hardware qualifier. The same requirement is in the [Android 14](https://source.android.com/docs/compatibility/14/android-14-cdd) and [17](https://source.android.com/docs/compatibility/17/android-17-cdd) CDDs. `c2.android.av1-dav1d.decoder` meets it.
- **A hardware decoder is required only for Media Performance Class 33 and up.** "[5.1/H-1-14] MUST support AV1 hardware decoder Main 10, Level 4.1"; MPC 34+ adds film grain ([Android 17 MPC](https://source.android.com/docs/compatibility/17/mpc), [performance class](https://developer.android.com/topic/performance/performance-class)).
  - MPC is declared mostly by flagships. The Pixel 9 Pro reports `MEDIA_PERFORMANCE_CLASS` 35.
  - MPC 33+ also requires six concurrent 1080p hardware decode sessions [5.1/H-1-1].

### SoC families

"Yes" or "no" is given only where a vendor or AOSP source states the codec list; secondary sources are labelled.

| Family | AV1 hardware decode | Source |
| --- | --- | --- |
| Tensor G1, G2, G3, G4 (Pixel 6–9) | yes, `c2.google.av1.decoder`, ≤ 3840×2160 | AOSP `device/google/{gs101,gs201,zuma,zumapro}/media_codecs_bo_c2.xml` (main `fd8ae4a`, `0e10376`, `ed3585c`, `54b152e`); the Pixel 9 Pro's `/vendor/etc/media_codecs_c2.xml` |
| Tensor G5 | unverified (no public device tree) | none |
| Snapdragon 8 Elite | yes: "Hardware-accelerated H.265, VP9, AV1 decoder" | [Qualcomm brief 87-83196-1 A](https://docs.qualcomm.com/doc/87-83196-1/87-83196-1_REV_A_Snapdragon_8_Elite_Mobile_Platform_Product_Brief.pdf) |
| Snapdragon 8s Gen 3 | yes: "native decode support VP9 and AV1", 4K60 | [Qualcomm brief 87-73942-1 C](https://docs.qualcomm.com/bundle/publicresource/87-73942-1_REV_C_Snapdragon-8s-Gen-3-Mobile-Platform-Product-Brief.pdf) |
| Snapdragon 8 Gen 2, 8 Gen 3 | yes (secondary) | [Android Authority](https://www.androidauthority.com/qualcomm-snapdragon-8-gen-2-av1-3111579/) launch coverage |
| Snapdragon 8 Gen 1 and older | no (secondary) | [Notebookcheck](https://www.notebookcheck.net/Qualcomm-Snapdragon-8-series-chipsets-will-not-support-the-AV1-codec-until-2023.601863.0.html) |
| Snapdragon 7 Gen 3 | no: "native decode support VP9, H.264, H.265" | [Qualcomm brief 87-73943-1 D](https://docs.qualcomm.com/doc/87-73943-1/87-73943-1_REV_D_Snapdragon_7__Gen_3_Mobile_Platform_Product_Brief.pdf) |
| Snapdragon 7 Gen 4 | no: "Hardware-accelerated H.265 and VP9 decoder" | [Qualcomm brief](https://www.qualcomm.com/content/dam/qcomm-martech/dm-assets/documents/Snapdragon-7-Gen-4-Mobile-Platform-Product-Brief.pdf) |
| Snapdragon 7+ Gen 3, 7s Gen 3 | no (secondary) | AnandTech [7+ Gen 3](https://www.anandtech.com/show/21316/qualcomm-intros-snapdragon-7-gen-3), [7s Gen 3](https://at-web1.www.anandtech.com/show/21534/qualcomm-adds-snapdragon-7s-gen-3-midtier-snapdragon-gets-cortexa720-treatment) |
| Snapdragon 8 Elite Gen 5, 6- and 4-series | unverified | none |
| Dimensity 8020/8050/8100/8200/8300/8350/8400, 9000/9200/9300/9400/9500 | yes ("AV1" in video playback) | `https://www.mediatek.com/products/smartphones/mediatek-dimensity-<n>` |
| Dimensity 6020, 7020/7025/7050/7200/7300/7350/7400; Helio G81/G85/G88/G99/G100 | no (H.264/HEVC/VP9 only) | the same MediaTek pages, `…/mediatek-helio-<n>` |
| Dimensity 1000+/1080/1200/1300, 6080/6100+/6300/6400 | unverified | page missing or no codec list |
| Exynos 2200 | yes: "the MFC includes a power efficient AV1 decoder" | [Samsung](https://semiconductor.samsung.com/processor/mobile-processor/exynos-2200/) |
| Exynos 850 | no: "HEVC (H.265), H.264, VP9" | [Samsung](https://semiconductor.samsung.com/processor/mobile-processor/exynos-850/) |
| Exynos 2100, 2400–2600, 1280–1680 | unverified (codec table not published) | Samsung product pages |
| Unisoc T606–T9100 | unverified (pages list resolution only) | [Unisoc](https://www.unisoc.com/en/product/SmartPhone) |

### Share of Android 16+ phones (estimate, not measured)

- Counterpoint, Q2 2026 smartphone SoC shipments: MediaTek 31%, Qualcomm 23%, Apple 19%, Unisoc 13%, Samsung 9%, HiSilicon 5% ([Counterpoint](https://www.counterpointresearch.com/en/insights/global-smartphone-apsoc-market-share-quarterly), published 2026-09-09).
- Assumed share of each vendor's shipments with AV1 hardware decode. These are assumptions, not data: Qualcomm 35% (8-series), MediaTek 15–20%, Samsung 25%, Unisoc 0%, Google 100%.
- That gives about **20–25% of new Android phones**.
- The Android 16+ installed base leans towards newer flagships, which receive more OS upgrades. So the estimate is **25–40% of Android 16+ phones**.
- Official version data is stale: Android 16 was on 7.5% of Play devices at 2025-12-01 ([9to5Google](https://9to5google.com/2026/01/30/android-16-is-on-7-5-of-devices-in-latest-distribution-numbers-update/)). NZ was not measured.

**Most Android 16+ phones will take the software path, so that path has to beat today's.** Measured, it does (section 4).

### Runtime detection (`Caps.pickHardware()`)

1. Use `MediaCodecList(ALL_CODECS)` to find a `video/av01` decoder that is `isHardwareAccelerated`, not `isSoftwareOnly`, not an alias, and does not require `FEATURE_SecurePlayback` (`c2.google.av1.decoder.secure` does).
2. Require `AV1ProfileMain8` and `isSizeSupported(512, 512)`. The Pixel's hardware decoder accepts 96–3840 px, up to 16 instances, with performance points 3840×2160@60 and 1920×1088@180.
3. Monochrome, lossless and 4:4:4 support cannot be queried: `CodecProfileLevel` has only the AV1 Main 8 and Main 10 constants.
   - Probe once per `Build.FINGERPRINT` and codec name: decode a bundled colour tile and an alpha tile, and compare a hash of the output with the expected value. AV1 decoding is bit-exact and the converter is deterministic, so the hash is exact.
4. The API says `isHardwareAccelerated` "cannot be tested for correctness". Keep a kill switch and a denylist keyed by codec name and `Build.SOC_MODEL`.
   - Instance counts and performance points only bound the budget. Performance points "assume a single active codec", and a video app may be using the hardware.

## 4. Measurements on the Pixel 9 Pro

### Setup

- **Device:** Pixel 9 Pro (Tensor G4), Android 17 `CP3A.261005.005`, USB-powered, screen on and unlocked, on 2026-11-03.
- **Build:** release spike build: not debuggable, `profileable`, arm64.
- **Runs:** in `BenchActivity`, in the `top-app` cpuset, as for a map in use. An `am instrument` run is in the `foreground` cpuset (cores 0–6). There the platform path measured p50 161 ms, against 155 ms in the Activity.
- **Tiles:** 258 real tiles from the local dev server, release `2026.11-nz9` (`tools/fetch_tiles.py`), 11.7 MB in viewport blocks; 27 tiles (10.5%) have alpha:
  - aerial: 143 tiles, z13–z18, Anchorage and Wellington;
  - Topo50: 76 tiles, z11–z13, Anchorage and Aoraki;
  - satellite: 39 tiles, z8–z12.
- **Latency:** one pass of the 258 tiles as warm-up (excluded), then the timed passes; n is in the table. Latency is wall time from AVIF bytes to a `Bitmap`, the same object MapLibre's `decodeImage` produces.
- **Run-to-run spread:** repeated configurations stayed within about 1 ms at p50 for the session routes: hardware 17.1–17.9 ms over 3 runs, dav1d 62.8–64.1 ms over 4 runs (both counts include the priority-hint runs). The platform ranged 155–166 ms over 4 Activity runs, including the two energy runs.

### Latency and throughput

| Route | n | p50 | p95 | p99 | Tiles/s | App CPU/tile |
| --- | --: | --: | --: | --: | --: | --: |
| Platform `BitmapFactory`, 1 thread | 258 | 155 ms | 239 | 284 | 6.2 | 74 ms |
| Platform, 4 threads | 1032 | 579 ms | 743 | 883 | 6.9 | 76 ms |
| New dav1d codec per tile (as CrabbyAvif) | 258 | 120 ms | 212 | 234 | 7.6 | 70 ms |
| New hardware codec per tile | 258 | 134 ms | 232 | 251 | 7.0 | 83 ms |
| **Hardware session** (alpha on dav1d), 1 thread | 774 | **17.3 ms** | 36 | 45 | **51** | 16 ms |
| Hardware session, alpha on hardware | 774 | 15.0 ms | 21 | 24 | 66 | 14 ms |
| Hardware session, 2 / 4 threads (one session each) | 1548 / 3096 | 14.4 / 12.1 ms | 31 / 30 | 35 / 39 | 125 / 282 | 13 / 10 ms |
| **dav1d session**, 1 thread | 774 | **64 ms** | 111 | 117 | **15** | 24 ms |
| dav1d session, 2 / 4 threads | 1548 / 3096 | 64 / 51 ms | 114 / 102 | 127 / 123 | 31 / 73 | 22 / 17 ms |
| BitmapFactory on a ready BMP only | 774 | 0.6 ms | 1.1 | 2.2 | 1325 | 0.7 ms |

Hardware session stages (p50, one thread): wait for the decoder 6.2 ms, convert 5.6 ms, `BitmapFactory` on the BMP 5.1 ms.
- The BMP step is 0.6 ms when run back-to-back. In the pipeline it is slower, probably because the CPU drops frequency while waiting for the decoder (not verified).
- Without the BMP step (RGBA only), p50 is 10.6 ms.
- For dav1d sessions the decoder wait is 45 ms.

Per-tile codec creation costs 22–24 ms per session (create, configure, start; 285 sessions). The first frame of a new session takes 44–47 ms, against 5–6 ms in a warm session. Stop and release make up most of the remaining ~40 ms (by subtraction, not timed separately). **So even with the hardware decoder, a codec per tile costs about 134 ms.** Setting the platform property alone would not help.

Per layer, the hardware session stays flat at 12–21 ms p50, from 5 KB z18 aerial tiles to 80 KB Topo50 tiles, so its cost is fixed overhead, not bitrate. Layers that are mostly alpha tiles (satellite z8, Topo50 z11) reach 33–36 ms when alpha is decoded in software. dav1d scales with bitrate: 34 ms at z18 aerial, 80 ms at z13–15 aerial, 97 ms at z13 Topo50.

`KEY_PRIORITY` 0 and `KEY_OPERATING_RATE` 240 changed neither decoder (p50 within 1 ms).

### CPU time and energy (provisional)

Method (`tools/energy.py`):
- Perfetto `android.power` records every ODPM rail's cumulative energy every 100 ms. `dumpsys` of the PowerStats HAL failed (`FAILED_TRANSACTION`), and sysfs is not readable.
- The Activity idles 8 s before and after the timed run. Net energy = run-window energy minus the mean idle power of both idle windows × run time.
- The SoC total sums all rails except display, modem, RF, Wi-Fi/BT, camera, fingerprint and Aurora.
- Codec-process CPU comes from `/proc/<pid>/stat` of `media.swcodec` and the Google Codec2 HAL. It covers the warm-up pass too, so it is divided by all tiles decoded.

| Route | Runs | SoC net energy per tile | Run / idle SoC power | CPU per tile: app + codec processes |
| --- | --: | --: | --: | --: |
| Platform | 2 | 28.5, 16.7 mJ | 488 / 324, 455 / 354 mW | 75 + 93 ms (run 2; run 1 lost its codec counters) |
| dav1d session, 1 thread | 2 | 5.2, 5.6 mJ | 425 / 346, 432 / 346 mW | 25 + 43 ms |
| Hardware session, 1 thread | 1 | 8.1 mJ | 716 / 300 mW | 15 + 3.6 ms |
| Hardware session, 4 threads | 1 | 3.3 mJ | 1358 / 406 mW | 10 + 2.9 ms |

How far these support conclusions:
- **The platform path costs the most energy and CPU per tile.**
- **Hardware vs software session energy is not established.** The hardware figure is one run, and its energy is mostly CPU (app conversion and BMP), done in a burst at high frequency. The "multimedia" rail barely moved (≤ 13 mJ per run); which rail powers the AV1 block was not identified.
- The two platform runs differ by 1.7×: run 1 spent more on the mid and big cores. More repetitions are needed.
- **Scale:** 10,000 tiles at the platform's measured cost is 167–285 J. The display rail alone drew 338 mW while showing the benchmark's blank screen, so that energy equals about 8–14 minutes of display. Decode energy is not where the battery goes, even on today's path.

### Memory

- Mid-run PSS: the app 97–107 MB on every route (it holds the 11.7 MB tile set). `media.swcodec` 16 MB with no sessions open, 18–22 MB with dav1d sessions. The Google Codec2 HAL 7–8 MB.
- dmabuf and graphics memory of the hardware sessions was not measured.
- The BMP hand-off adds transient memory per tile in flight: about 1 MiB each for the BMP body, MapLibre's `std::string` copy, its Java `byte[]` copy, the `Bitmap` and the `PremultipliedImage`.
  - The AVIF path has the last two plus about 50 KB.
  - With MapLibre's four workers this is a transient peak of roughly 10–15 MB, not a retained cost (computed, not measured).

### Correctness

`tools/compare.py` compared 76 tiles (aerial z13/z18, Topo50 z11, satellite z8/z10; 20 with alpha) against `avifdec` 1.4.2 / dav1d 1.5.4:

- **Platform:** bit-identical to `-u nearest` on all 76 tiles, colour and alpha.
- **Spike routes** (hardware colour; hardware or dav1d alpha; dav1d colour): RGB within ±1 of the platform (mean error 0.01–0.14), with **alpha exact**. The ±1 is rounding in the spike's fixed-point converter.
- **Hardware vs dav1d** through the same converter: **bit-identical** on all 76 tiles, colour and alpha. The Tensor G4 decodes Bushline's monochrome lossless alpha correctly.
- The dumps were taken before the plane-copy change in `yuv.cpp`. That change copies memory but leaves the arithmetic untouched.

### Not measured

- **Map-level effects:** frame pacing, time until the map is sharp, energy over a real flight. `MapBenchActivity` was built (12-step aerial and Topo50 flights, volatile source, decoding interceptor, frame and idle timing) but never ran, because the phone was handed back. It also measures whether the dav1d sessions' extra CPU affects frames.
- Energy repetitions for the hardware session (run 1 failed), and the four-thread dav1d energy runs (window outside the trace).
- Codec instance limits (`Caps.instances` never ran). Four hardware plus four dav1d sessions did run concurrently in the four-thread runs.
- Hardware-session dmabuf memory; bilinear chroma cost; an ImageReader/`USAGE_CPU_READ_OFTEN` output path; libyuv or NEON conversion.
- Any phone other than the Pixel; Android 16, where the platform has no mutex; the emulator (not evidence here).
- 4:4:4 tiles on device. Here the capability list (no profile above Main 10) and W2's emulator result stand in.

## 5. Recommendation and plan

**Build route C behind a release flag. Every phone gets the session decoder; hardware is used where a per-device probe passes.** The gain is tile latency, about 9× on hardware and 2.4× on dav1d per tile, and throughput, which the Android 17 mutex caps today. Plus a 2.5–9× cut in CPU time. Not battery.

Paths by phone:

| Phone | Colour | Alpha | Final fallback |
| --- | --- | --- | --- |
| Hardware AV1 decoder that passes the probe | 1 hardware session (2 if it measures worth it) | dav1d session; hardware only if the alpha probe passes | platform `BitmapFactory` for that tile |
| No hardware decoder, or the probe fails | 2 dav1d sessions (4 gave 73 tiles/s, but at more CPU) | the same dav1d sessions | platform |
| Container not recognised, codec error, timeout, kill switch | platform | platform | none |

Design:

- **Hand-off:** BMP from the existing `TileInterceptor`, after an installed area or the OkHttp cache supplies the AVIF bytes. Caches keep AVIF.
  - Cost: 0.6–5 ms of `BitmapFactory` per tile plus transient copies.
  - Mark every raster source volatile. Do this for today's AVIF as well, so tiles stop being duplicated in MapLibre's SQLite cache.
  - Later, a small MapLibre patch for raw premultiplied pixels would save the BMP decode and one copy (about 5 ms at p50 and 1 MiB per tile). Do this only if the map flight shows it matters.
- **Lifecycle:** a process-wide `TileDecoder` owns the sessions, each on its own thread; interceptor threads submit and wait.
  - Create sessions lazily, and release them after about 30 s idle, on `onTrimMemory(UI_HIDDEN)` and above, and when the map stops.
  - On a `MediaCodec.CodecException` (including resource reclaim) or a timeout of about 500 ms, release and recreate once, then fall back to the platform for the rest of the process.
  - Keep the timestamp matching and stale-frame drop. Set `importance` or a priority above 0 so a video app takes precedence.
- **Memory:** a session keeps its input and output buffers. Release on trim. Expect a 10–15 MB transient peak (computed).
- **Alpha:** dav1d by default, as CrabbyAvif advises. On the server, keep omitting alpha on opaque tiles: no z15–z18 aerial or z13 Topo50 sample had alpha.
  - The alpha contract is binary 0/255, so a run-length mask would remove the second decode altogether. This is optional; alpha tiles are 10% of the sample.
- **Topo50 4:4:4:** not through MediaCodec; no decoder here offers AV1 above Main 10, and W2 found dav1d outputs 4:2:0 only. Owning the conversion allows **bilinear chroma upsampling**, where the platform uses nearest. `docs/topo50-codec.md` judged 4:2:0 on bilinear desktop decodes, so this matches what the user saw.
  - Next, compare bilinear against nearest and sharp-YUV encoding (libavif `--sharpyuv`) on the existing crops.
  - True 4:4:4 needs bundled dav1d (BSD-2) for Topo50 only, at a CPU cost not measured on a phone.
- **Server:** keep profile 0, 8-bit 4:2:0, one item, no grid, an in-band sequence header and one tile size per layer.

Stages:

1. **Map-flight gate** (Pixel 9 Pro, about half a day). Install the spike, `adb reverse tcp:8088 tcp:8088`, prime the tile cache once, then run `MapBenchActivity` with `route` set to `platform`, `session:c2.google.av1.decoder+c2.android.av1-dav1d.decoder` and `session:c2.android.av1-dav1d.decoder+c2.android.av1-dav1d.decoder`.
   - Run at least three of each, with `tools/energy.py`, and SurfaceFlinger latency as in `docs/performance.md`.
   - **Go if** time-to-idle drops clearly and frame pacing is no worse on the dav1d route.
   - In the same visit, repeat the hardware and four-thread energy runs and run `mode=instances`.
2. **Production decoder** (`tileapi/`, about 600 lines with tests, behind a flag, off by default):
   - port `Avif.kt`, `Codec.kt` and the converter, using libyuv or a NEON loop;
   - the probe, with a cached result, a kill switch and a denylist;
   - volatile sources;
   - host tests for the parser on fixture tiles;
   - a device test comparing output hashes with `avifdec`.
3. **Device matrix:** the Pixel (hardware); one Snapdragon 8 Gen 2+ or Exynos 2200+ Galaxy (hardware, another vendor); one Dimensity 7000-series or Snapdragon 7-series phone (dav1d path), which is the most common case. Check the probe, correctness hashes, map flight and memory on each.
4. **Optional:** MapLibre raw-pixel hand-off; Topo50 bilinear and sharp-YUV evaluation; the server alpha mask.

Risks:
- **Vendor quirks:** CrabbyAvif notes Mediatek NV21/NV12 switching, and that monochrome is unreliable. The probe and the per-tile fallback contain both.
- **Hardware sessions competing with video apps:** handled by reclaim handling and the fallback.
- **Parser scope:** Bushline's own encoder output only; anything else falls back.
- **A future platform fix:** the Skia mutex or CrabbyAvif policy may change. The platform path then improves on its own, and the flag can be turned off.

If the map flight shows no visible change on either session route, stop at stage 1. The microbenchmarks above remain the evidence that decode latency, not rendering, limits how fast tiles appear.
