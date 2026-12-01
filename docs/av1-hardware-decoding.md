# AV1 hardware decoding for raster tiles

Workstream W6, 2026-11-03. The user asked for "a deep dive into how we can use AV1 hardware decoding on as many phones as possible".

- Spike: `spikes/av1-hw/` is a standalone app, `nz.bushline.av1bench`. Production rendering is unchanged.
- Measurements: `spikes/av1-hw/measurements/`.
- Review ledger: [av1-hardware-decoding-review.md](av1-hardware-decoding-review.md).
- Every web source was accessed on 2026-11-03.

**Read this as history (note added 2026-12-01).** Two things changed after the report, before it was merged:
- The app no longer decodes through `BitmapFactory`. Since 2026-11-07 MapLibre decodes AVIF itself with libavif, dav1d and libyuv ([older-phone-performance.md](older-phone-performance.md)), so "today's decode path" below is the old one and its 155 ms per tile is not the current figure.
- Topo is drawn from vector packs ([vector-topo.md](vector-topo.md)), so only aerial and satellite tiles are AVIF.

The hardware MediaCodec route (sections 2 to 5) has not been built or re-measured against the libavif path.

## Summary

1. **Today the hardware decoder is never used, and the decoder is not the bottleneck.**
   - MapLibre hands every tile to `BitmapFactory`, and Android's Skia passes AVIF to CrabbyAvif. CrabbyAvif creates a new `c2.android.av1-dav1d.decoder` for every image, two for tiles with alpha.
   - It picks hardware only if a system property is set, which apps cannot do.
   - Android 17 lets one process decode only one AVIF at a time.
   - On the Pixel 9 Pro a tile costs **p50 155 ms, at 6.2 tiles/s**. Four threads reach only **6.9 tiles/s**. Creating and tearing down a codec per tile accounts for about half of that: a per-tile dav1d codec measured 120 ms against 64 ms for a kept session.
2. **Owning the decode fixed this on the Pixel 9 Pro (Android 17), with or without hardware.** Mid-range phones and Android 16, where the platform has no mutex, are untested (stage 1):
   - The app parses the AVIF container, feeds AV1 to **long-lived** MediaCodec sessions, converts YUV to BGRA in native code, and hands MapLibre an uncompressed BMP.
   - On the Tensor G4 hardware decoder: **p50 17 ms per tile and 51 tiles/s** on one thread; **282 tiles/s** with four hardware sessions (each with a dav1d alpha session).
   - On the platform's software dav1d, kept alive: **p50 64 ms and 15 tiles/s**; **73 tiles/s** with four sessions.
   - Output is within ±1 of the platform on 76 tiles. Alpha is exact, and hardware and software outputs are bit-identical. These dumps predate the final converter's plane copy; a host test shows the copy changes no output.
   - These single-thread latencies depend on CPU frequency: with 4 threads both routes got faster per tile. The deciding number is latency in a loaded map, from the map flight.
3. **CPU time per tile** (app plus codec processes): about 168 ms on the platform path, 68 ms for a dav1d session, 19 ms for a hardware session.
   - **Energy is provisional and baseline-limited.** The idle power before and after a run differed by up to about 150 mW, and per-tile energy depends on which window is subtracted.
   - Ranges: platform 11.5–34.3 mJ per tile (2 runs); dav1d session 1.3–9.6 mJ (2 runs); hardware session 5.8–8.1 mJ (2 runs).
   - The platform path costs the most under every baseline. Hardware against dav1d is unresolved.
   - At up to 2.5 tiles/s (W4's panning session), today's path spends roughly 30–85 mW on decoding while the map moves. The display rail drew 338 mW on a blank screen.
   - So the battery gain while panning is modest and unquantified, and nothing changes while the map is still. **The firm case is tile latency and CPU time.**
4. **Hardware AV1 decode is estimated in about a fifth of new Android phones, and plausibly a quarter to a third of the Android 16+ installed base.** The installed-base figure is a judgement, not a calculation.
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
| D. Bundled dav1d in the app (in-process) | **Unmeasured alternative for the software tier.** It avoids binder, Codec2 buffer handling and `media.swcodec` scheduling (the dav1d sessions ran mostly on little cores, with a 45 ms decoder wait), and it can decode 4:4:4. It costs APK size and native code to maintain (BSD-2 licence). |
| E. MapLibre patch: raw-pixel hand-off or a decode hook | A later optimisation of route C. It saves the BMP step and one copy, at the cost of a fork. |

How the spike implements route C:

1. **Container** (`Avif.kt`, about 150 lines):
   - Reads `pitm`, `iinf`, `iloc` (method 0/1), `iprp`/`ipma`, the `auxl` alpha reference, `av1C` (passed as `csd-0`), `ispe` and `nclx`.
   - Bushline tiles have one item, no grid and an in-band sequence header (the `av1C` has no config OBUs). Every sampled colour item is profile 0, `seq_level_idx` 1, 4:2:0; the alpha items are monochrome.
   - The spike rejects the colour item unless it is profile 0, 8-bit and 4:2:0. It rejects the alpha item unless it is monochrome, 8-bit and the same size. It also rejects transform properties (`irot`, `imir`, `clap`, `lsel`, `a1op`). A session is recreated if the tile size changes.
   - In `MapBenchActivity`, a parse or codec failure returns the original AVIF, so that tile takes the platform path.
   - Production needs more: an allowlist of essential properties; checks on the sequence header against `av1C`; sessions keyed by size and `av1C`; fuzzing of the parser on malformed input (stage 2).
2. **Sessions** (`Codec.kt`): one `MediaCodec` for colour and one for alpha. Each is configured once for 512×512 `video/av01` with YUV420Flexible output in ByteBuffer mode and fed one tile per input buffer, with increasing timestamps.
   - Each tile is a key frame with its own sequence header, so consecutive tiles form a valid stream. No flush or reconfigure is needed.
   - **Pitfall:** without `KEY_LOW_LATENCY`, the dav1d component holds frames until more input arrives. The first run timed out, and late frames could have been matched to the wrong tile.
   - Set low latency wherever `FEATURE_LowLatency` is advertised, and match each output to its input by timestamp. The spike drops and counts stale frames; there were none in the final runs.
   - The Pixel's hardware decoder doesn't advertise low latency, but returns each frame without more input. Other vendors' decoders may hold frames. The probe has to record whether each frame comes out with no further input; if not, try `KEY_LOW_LATENCY` regardless, then end-of-stream plus `flush()` per tile, before giving up on hardware for that phone.
3. **Conversion** (`yuv.cpp`): fixed-point BT.601 or BT.709, full or limited range, nearest or bilinear chroma, with the alpha plane merged in.
   - **Pitfall:** reading the hardware decoder's output buffer pixel by pixel cost **about 50 ms per tile**. The pre-fix run is committed as `prefix-session-hw-rgba`, with conversion p50 50.7 ms. The memory behaves as if uncached for the CPU, which is an inference.
   - Copying each plane with `memcpy` first brought conversion to **5–6 ms**.
   - `tools/yuv_test.cpp` checks on the host, under AddressSanitizer, that the copy path gives the same output as direct reads. It covers 864 cases: I420, NV12 and NV21; odd sizes; padded strides; with and without alpha; both chroma modes.
4. **Hand-off:** the interceptor returns a 32-bit top-down BMP with a 122-byte header. `BitmapFactory` decodes it as a copy.
   - The tile source must be marked volatile (`Source.setVolatile(true)`, present in 13.7.1). Otherwise MapLibre's SQLite ambient cache stores a 1 MiB BMP per tile (`platform/default/src/mln/storage/database_file_source.cpp`: `if (res.storagePolicy == Resource::StoragePolicy::Volatile) return;`).
   - Today the AVIF tiles also land in that cache, on top of the app's 128 MiB OkHttp cache.
   - **Volatile also skips the read side** (`database_file_source.cpp` line 26 does not look volatile resources up in the database). Today, a tile browsed live can still render offline from MapLibre's ambient cache, because `TileInterceptor` throws for non-installed tiles when offline. After the change it cannot. That matches the documented rule that cached live responses are no offline guarantee (`docs/tile-client.md`), but users will see it in a hiking app. **It needs an explicit product decision.**

## 3. Which phones have AV1 hardware decode

### What Android requires

- **Every handheld must decode AV1, in software if need be.** The [Android 16 CDD](https://source.android.com/docs/compatibility/16/android-16-cdd) §2.2.2 lists "[5.3/H-0-6] AV1" with no profile or hardware qualifier. The same requirement is in the [Android 14](https://source.android.com/docs/compatibility/14/android-14-cdd) and [17](https://source.android.com/docs/compatibility/17/android-17-cdd) CDDs. `c2.android.av1-dav1d.decoder` meets it.
- **A hardware decoder is required only for Media Performance Class 33 and up.** "[5.1/H-1-14] MUST support AV1 hardware decoder Main 10, Level 4.1"; MPC 34+ adds film grain ([Android 17 MPC](https://source.android.com/docs/compatibility/17/mpc), [performance class](https://developer.android.com/topic/performance/performance-class)).
  - MPC is declared mostly by flagships. The Pixel 9 Pro reports `MEDIA_PERFORMANCE_CLASS` 35.
  - MPC 33+ also requires six concurrent 1080p hardware video decoder sessions "in any codec combination" [5.1/H-1-2]. This is not six AV1 sessions.

### SoC families

"Yes" or "no" is given only where a vendor or AOSP source states the codec list; secondary sources are labelled.

| Family | AV1 hardware decode | Source |
| --- | --- | --- |
| Tensor G1, G2, G3, G4 (Pixel 6–9) | yes, `c2.google.av1.decoder`, ≤ 3840×2160 | AOSP `device/google/{gs101,gs201,zuma,zumapro}/media_codecs_bo_c2.xml` (main `fd8ae4a`, `0e10376`, `ed3585c`, `54b152e`); the Pixel 9 Pro's `/vendor/etc/media_codecs_c2.xml` |
| Tensor G5 | unverified (no public device tree) | none |
| Snapdragon 8 Elite | yes: "Hardware-accelerated H.265, VP9, AV1 decoder" | [Qualcomm brief 87-83196-1](https://docs.qualcomm.com/doc/87-83196-1/87-83196-1_REV_A_Snapdragon_8_Elite_Mobile_Platform_Product_Brief.pdf) (the copy served was Rev D) |
| Snapdragon 8s Gen 3 | yes: "native decode support VP9 and AV1", 4K60 | [Qualcomm brief 87-73942-1](https://docs.qualcomm.com/bundle/publicresource/87-73942-1_REV_C_Snapdragon-8s-Gen-3-Mobile-Platform-Product-Brief.pdf) (served Rev D) |
| Snapdragon 8 Gen 2, 8 Gen 3 | yes (secondary) | [Android Authority](https://www.androidauthority.com/qualcomm-snapdragon-8-gen-2-av1-3111579/) launch coverage |
| Snapdragon 8 Gen 1 and older | no (secondary) | [Notebookcheck](https://www.notebookcheck.net/Qualcomm-Snapdragon-8-series-chipsets-will-not-support-the-AV1-codec-until-2023.601863.0.html) |
| Snapdragon 7 Gen 3 | no: "native decode support VP9, H.264, H.265" | [Qualcomm brief 87-73943-1](https://docs.qualcomm.com/doc/87-73943-1/87-73943-1_REV_D_Snapdragon_7__Gen_3_Mobile_Platform_Product_Brief.pdf) (served Rev E) |
| Snapdragon 7 Gen 4 | no: "Hardware-accelerated H.265 and VP9 decoder" | [Qualcomm brief 87-90458-1 Rev A](https://www.qualcomm.com/content/dam/qcomm-martech/dm-assets/documents/Snapdragon-7-Gen-4-Mobile-Platform-Product-Brief.pdf) |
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

- Counterpoint, Q2 2026 smartphone SoC shipments: MediaTek 31%, Qualcomm 23%, Apple 19%, Unisoc 13%, Samsung 9%, HiSilicon 5%, others 1% (these sum to 101% from rounding) ([Counterpoint](https://www.counterpointresearch.com/en/insights/global-smartphone-apsoc-market-share-quarterly), published 2026-09-09).
- Assumed share of each vendor's shipments with AV1 hardware decode. These are assumptions, not data:
  - Qualcomm 35%: 8 Gen 2 and later, 8s Gen 3, 8 Elite. The 8 Gen 1 and older and the 7, 6 and 4 series count as none.
  - MediaTek 15–20%: Dimensity 8000 and 9000 series.
  - Samsung 25%: the Exynos 2200, plus the 2400–2600, which are assumed but unverified.
  - Unisoc 0%.
  - Others (1%, including Google Tensor) 0–100%.
- HiSilicon is excluded: its phones mostly run HarmonyOS.
- Then (23×0.35 + 31×0.15–0.20 + 9×0.25 + 0–1) / (31 + 23 + 13 + 9 + 1) gives about **19–23% of new Android phones**.
- The Android 16+ installed base leans towards newer flagships, which receive more OS upgrades. Our judgement, not computed, is **plausibly a quarter to a third of Android 16+ phones**.
- Official version data is stale: Android 16 was on 7.5% of Play devices at 2025-12-01 ([9to5Google](https://9to5google.com/2026/01/30/android-16-is-on-7-5-of-devices-in-latest-distribution-numbers-update/)). NZ was not measured.

**Most Android 16+ phones will take the software path, so that path has to beat today's.** On the Pixel 9 Pro it does (section 4). On a mid-range phone, and on Android 16 without the mutex, it has not been measured; that is stage 1.

### Runtime detection (`Caps.pickHardware()`)

1. Use `MediaCodecList(ALL_CODECS)` to find a `video/av01` decoder that is `isHardwareAccelerated`, not `isSoftwareOnly`, not an alias, and does not require `FEATURE_SecurePlayback` (`c2.google.av1.decoder.secure` does).
2. Require `AV1ProfileMain8` and `isSizeSupported(512, 512)`. The Pixel's hardware decoder accepts 96–3840 px, up to 16 instances, with performance points 3840×2160@60 and 1920×1088@180.
3. Monochrome, lossless and 4:4:4 support cannot be queried: `CodecProfileLevel` has only the AV1 Main 8 and Main 10 constants.
   - Probe once per `Build.FINGERPRINT` and codec name: decode bundled tiles and compare a hash of each output with the expected value. AV1 decoding is bit-exact and the converter is deterministic, so the hash is exact.
   - Use one tile per encoder configuration: aerial at each quality (q35, q50, q65, q80), Topo50 q75, satellite, and a lossless monochrome alpha item. Use the largest-bitrate tile of each layer.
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
- **Run-to-run spread** (p50 across runs, from the committed data):
  - Hardware session: 17.1–18.4 ms over 5 runs, including the priority-hint run and both energy runs.
  - dav1d session: 62.8–64.6 ms over 6 runs.
  - Platform: 154.9–166.4 ms over 3 single-thread Activity runs (the decode run and the two energy runs).
  - The two per-tile codec routes ran only once each with the final converter. An earlier per-tile dav1d run measured 150 ms against the final 120 ms, so their spread is unknown.
  - Two runs in these ranges are not in the committed decode summaries: the hardware energy run `e1-session-hw` (18.4 ms; its latency is in the energy block) and `session-sw` (63.4 ms). `session-sw` ran with the final converter, straight after the plane-copy fix.
- **Run settings** were not written into the result files of these runs; `runSettings` in the measurements file records them from the command log. Later spike builds record them.

### Latency and throughput

| Route | n | p50 | p95 | p99 | Tiles/s | App CPU/tile |
| --- | --: | --: | --: | --: | --: | --: |
| Platform `BitmapFactory`, 1 thread | 258 | 155 ms | 239 | 284 | 6.2 | 74 ms |
| Platform, 4 threads | 1032 | 579 ms | 743 | 883 | 6.9 | 76 ms |
| New dav1d codec per tile (as CrabbyAvif) | 258 | 120 ms | 212 | 234 | 7.6 | 70 ms |
| New hardware codec per tile | 258 | 134 ms | 232 | 251 | 7.0 | 83 ms |
| **Hardware session** (alpha on dav1d), 1 thread | 774 | **17.3 ms** | 36 | 45 | **51** | 16 ms |
| Hardware session, alpha on hardware | 774 | 15.0 ms | 21 | 24 | 66 | 14 ms |
| Hardware session, 2 / 4 threads (one hardware and one dav1d alpha session each) | 1548 / 3096 | 14.4 / 12.1 ms | 31 / 30 | 35 / 39 | 125 / 282 | 13 / 10 ms |
| **dav1d session**, 1 thread | 774 | **64 ms** | 111 | 117 | **15** | 24 ms |
| dav1d session, 2 / 4 threads | 1548 / 3096 | 64 / 51 ms | 114 / 102 | 127 / 123 | 31 / 73 | 22 / 17 ms |
| BitmapFactory on a ready BMP only | 774 | 0.6 ms | 1.1 | 2.2 | 1325 | 0.7 ms |

Hardware session stages (p50, one thread): wait for the decoder 6.2 ms, convert 5.6 ms, `BitmapFactory` on the BMP 5.1 ms.
- The BMP step is 0.6 ms when run back-to-back. In the pipeline it is slower, probably because the CPU drops frequency while waiting for the decoder (not verified).
- Without the BMP step (RGBA only), p50 is 10.6 ms.
- For dav1d sessions the decoder wait is 45 ms.

Configure and start cost 22–24 ms per session (285 sessions). Creation (`createByCodecName`) fell outside that timer in these runs, so it is in the remainder; the spike now times it.
- **Hardware:** a new session's first frame waits 47 ms, against 6.2 ms in a warm session.
- **dav1d:** no first-frame penalty (44 ms new, 45 ms warm), so its per-tile overhead is creation and teardown.
- Creation, stop and release together make up the remaining ~40 ms of the hardware per-tile mean, by subtraction. They were not timed separately.
- The stage means in these runs include the warm-up pass: 50% of decodes in the per-tile runs, 25% in the session runs. Later builds clear them after warm-up.
- **So even with the hardware decoder, a codec per tile costs about 134 ms.** Setting the platform property alone would not help.

The per-tile routes approximate CrabbyAvif; they are not a replica:
- The spike sets no `importance`.
- It sets low latency only where it is advertised, so not on the hardware decoder. CrabbyAvif always sets it.
- It uses the Java MediaCodec API and its own converter, where CrabbyAvif uses libyuv.

The session routes' timings also leave out three costs:
- parsing the container and copying extents, done once at load;
- the 1 MiB `copyOf()` an interceptor needs to hand the BMP on;
- the extra copies of a 1 MiB body further down the chain (Okio buffer, MapLibre's `bytes()`, `std::string`, JNI `byte[]`), against about 50 KB each for AVIF (see Memory).

Each is a memcpy-scale cost, but none is in the table.

Alpha is fully decoded before colour is queued, so the alpha-heavy layer figures (33–36 ms) are an upper bound. Production can overlap the two decoders.

The platform row is the only direct measurement of today's path.

Per layer, the single-thread hardware session stays flat at 15.7–20.0 ms p50 (12.1–20.9 ms with alpha also on hardware), from 5 KB z18 aerial tiles to 80 KB Topo50 tiles, so its cost is fixed overhead, not bitrate. Layers that are mostly alpha tiles (satellite z8, Topo50 z11) reach 33–36 ms when alpha is decoded in software. dav1d scales with bitrate: 34 ms at z18 aerial, 80 ms at z13–15 aerial, 97 ms at z13 Topo50.

p50 stayed within 1 ms under these hints, from the command log:
- dav1d with `KEY_PRIORITY` 0;
- dav1d with `KEY_PRIORITY` 0 plus `KEY_OPERATING_RATE` 240;
- hardware with both.

`KEY_PRIORITY` 1 and `importance` were not measured.

### CPU time and energy (provisional)

Method (`tools/energy.py`):
- Perfetto `android.power` records every ODPM rail's cumulative energy every 100 ms. `dumpsys` of the PowerStats HAL failed (`FAILED_TRANSACTION`), and sysfs is not readable.
- The Activity idles 8 s before and after the timed run. Net energy = run-window energy minus idle power × run time. It is reported against the window before the run, the one after it, and their mean (`energy.py --reanalyse`).
  - The windows disagree by up to about 150 mW (479 / 333 mW in the four-thread hardware run), from CPU activity that persisted through a whole window. In the dav1d runs `cpu.little` was about 118 mW before and 58 mW after. The cause (ART compilation, adb or dumpsys work) was not identified.
- The SoC total sums all rails except display, modem, RF, Wi-Fi/BT, camera, fingerprint and Aurora.
- Codec-process CPU comes from `/proc/<pid>/stat` of `media.swcodec` and the Google Codec2 HAL. It covers the warm-up pass too, so it is divided by timed plus warm-up tiles.

| Route | Runs | SoC net mJ/tile, baseline before / mean / after | SoC run power; idle before / after | CPU per tile: app + codec processes |
| --- | --: | --: | --: | --: |
| Platform | 2 | 22.7 / 28.5 / 34.3; 21.9 / 16.7 / 11.5 | 488; 357 / 290 mW. 455; 323 / 386 mW | 75 + 93 ms (run 2; run 1 lost its codec counters to a wrong process name) |
| dav1d session, 1 thread | 2 | 1.3 / 5.2 / 9.1; 1.6 / 5.6 / 9.6 | 425; 405 / 287 mW. 432; 407 / 285 mW | 25 + 43 ms |
| Hardware session, 1 thread | 2 | 5.8 / 6.4 / 7.0; 8.1 / 8.1 / 8.1 | 655; 365 / 306 mW. 716; 301 / 299 mW | 15 + 3.5 ms (run 2; run 1's collection crashed after the trace was complete) |
| Hardware session, 4 threads | 1 | 3.1 / 3.3 / 3.6 | 1358; 479 / 333 mW | 10 + 2.9 ms |

How far these support conclusions:
- **The platform path costs the most energy and CPU per tile under every baseline**, but only just: its lowest figure is 11.5 mJ against dav1d's highest, 9.6.
- **Hardware against dav1d is not established.** The hardware session's 5.8–8.1 mJ overlaps dav1d's 1.3–9.6 mJ. Its energy is mostly CPU (app conversion and BMP), done in a burst at high frequency. The "multimedia" rail barely moved (within ±15 mJ per run); the rail that powers the AV1 block was not identified.
- **CPU time per tile is the firmer result:** about 168, 68 and 19 ms.
- **Scale:**
  - W4's aerial session created 103 decoder instances in about 40 s of gestures (`docs/performance.md`). That is about 2.5 tiles/s at most, since alpha tiles take two instances.
  - At that rate today's path spends about 30–85 mW on decode while the map moves. The display rail drew 338 mW on the benchmark's blank screen, at unrecorded brightness, and SoC idle power was 285–480 mW.
  - So the session routes could save roughly 5–80 mW while panning and nothing while the map is still. That is a real but modest battery effect, which the map flight must quantify.

### Memory

- PSS was sampled 14 s after launch. For the slower routes that falls in the warm-up pass, and for the hardware route near the end of the idle window before the run. `energy.py` now samples PSS after the run ends.
  - App: 97–107 MB on every route. It holds the 11.7 MB tile set, and those runs had `largeHeap`, since removed.
  - `media.swcodec`: 16 MB during the platform run and 16–22 MB with dav1d sessions.
  - Google Codec2 HAL: 7–8 MB.
- dmabuf and graphics memory of the hardware sessions was not measured.
- The BMP hand-off copies about 1 MiB per tile at each of these steps:
  1. the interceptor's `copyOf`;
  2. the Okio `Buffer` behind `toResponseBody`;
  3. MapLibre's `responseBody.bytes()` (`HttpRequestImpl.onResponse`, `android-v13.7.1`);
  4. the `std::string`;
  5. `image.cpp`'s JNI `byte[]`;
  6. the `Bitmap`;
  7. the `PremultipliedImage`.
- That is about 7 MiB per tile, against about 2 MiB on the AVIF path (the last two steps, plus about 50 KB each for the others).
- The peak scales with responses in flight: those OkHttp is delivering plus those MapLibre has queued but not yet parsed. MapLibre's four workers bound only the last stage.
- At four to ten tiles in flight that is roughly 20–50 MB extra transient (computed, not measured), plus GC churn from 1 MiB `byte[]`s. The map flight must check PSS and GC.

### Correctness

`tools/compare.py` compared 76 tiles (aerial z13/z18, Topo50 z11, satellite z8/z10; 20 with alpha) against `avifdec` 1.4.2 / dav1d 1.5.4:

- **Platform:** bit-identical to `-u nearest` on all 76 tiles, colour and alpha.
- **Spike routes** (hardware colour; hardware or dav1d alpha; dav1d colour): RGB within ±1 of the platform (mean error 0.01–0.14), with **alpha exact**. The ±1 is rounding in the spike's fixed-point converter.
- **Hardware vs dav1d** through the same converter: **bit-identical** on all 76 tiles, colour and alpha. `compare.py` now reports byte equality for every pair of routes: 76/76 for all session-route pairs (`identical` in the correctness file). The Tensor G4 decodes Bushline's monochrome lossless alpha correctly.
- The dumps were taken before the plane-copy change in `yuv.cpp`. The arithmetic is unchanged, and `tools/yuv_test.cpp` shows the new addressing matches direct reads. A device dump with the final build is still owed (stage 1).

### Not measured

- **Map-level effects:** frame pacing, time until the map is sharp, energy over a real flight. `MapBenchActivity` was built (aerial and Topo50 flights of 12 camera positions, i.e. 11 timed steps; volatile source; decoding interceptor; frame and idle timing) but never ran, because the phone was handed back. It also measures whether the dav1d sessions' extra CPU affects frames.
- Energy: more than two runs of any route; the four-thread dav1d runs (window outside the trace); codec CPU and PSS for hardware run 1.
- Process CPU covers the app and the two codec services. Kernel workers, interrupts and the GPU driver are not counted.
- Codec instance limits (`Caps.instances` never ran). Four hardware plus four dav1d sessions did run concurrently in the four-thread runs.
- `KEY_PRIORITY` 1 and `importance`; a correctness dump with the final converter; interceptor-side handling of cancelled requests (built into `MapBenchActivity`, not measured).
- Hardware-session dmabuf memory; bilinear chroma cost; an ImageReader/`USAGE_CPU_READ_OFTEN` output path; libyuv or NEON conversion.
- Any phone other than the Pixel; Android 16, where the platform has no mutex; the emulator (not evidence here).
- 4:4:4 tiles on device. Instead: the platform's `C2SoftDav1dDec.cpp` (`frameworks/av` `android17-release` `475269e`) accepts `PROFILE_AV1_0` and `PROFILE_AV1_1`, but converts I444 output with `convertPlanar8ToYV12`, i.e. to 4:2:0. Neither decoder lists `COLOR_FormatYUV444Flexible`, and W2's emulator test agrees.
- The spike's bilinear chroma path: neither its cost nor its output was checked on device.

## 5. Recommendation and plan

**Build route C behind a release flag. Phones get the session decoder where stage 1 and the device matrix show it beats the platform. Hardware is used where a per-device probe passes.** The gains:
- tile latency, about 9× on hardware and 2.4× on dav1d per tile at single-thread benchmark clocks;
- throughput, which the Android 17 mutex caps today;
- a 2.5–9× cut in CPU time per tile.

Any battery gain is modest and still to be measured.

Paths by phone:

| Phone | Colour | Alpha | Final fallback |
| --- | --- | --- | --- |
| Hardware AV1 decoder that passes the probe | 1 hardware session (2 if it measures worth it) | dav1d session; hardware only if the alpha probe passes | platform `BitmapFactory` for that tile |
| No hardware decoder, or the probe fails | dav1d sessions: either 2 shared colour+alpha sessions (2 instances) or 2 colour plus 2 alpha (4 instances), whichever stage 1 shows works. These are the two configurations MapBench can run. Four single-thread routes reached 73 tiles/s with lower app CPU per tile (24 → 17 ms); codec CPU at four threads was not collected. | the same sessions (shared), or the alpha session | platform |
| A device class where the session route does not beat the platform (stage 1's Android 16 run, or the matrix) | platform, by allowlist per OS version and SoC class | platform | none |
| Container not recognised, codec error, timeout, kill switch | platform | platform | none |

Design:

- **Hand-off:** BMP from the existing `TileInterceptor`, after an installed area or the OkHttp cache supplies the AVIF bytes. Caches keep AVIF.
  - Cost: 0.6–5 ms of `BitmapFactory` per tile plus transient copies.
  - Mark every raster source volatile, subject to the offline-rendering decision above. That also stops today's AVIF being duplicated in MapLibre's SQLite cache.
  - Later, a MapLibre patch for raw premultiplied pixels could save the BMP decode (about 5 ms at p50) and most of the copy chain: a raw buffer in place of the Okio, `bytes()`, `std::string` and JNI copies, up to about 4–5 MiB per tile. The app uses the prebuilt MapLibre AAR, so this means building MapLibre Native from source for each ABI, and carrying and rebasing a fork on every SDK upgrade. Do this only if the map flight shows it matters.
- **Lifecycle:** a process-wide `TileDecoder` owns the sessions, each on its own thread; interceptor threads submit and wait.
  - Create sessions lazily, and release them after about 30 s idle, on `onTrimMemory(UI_HIDDEN)` and above, and when the map stops.
  - On a codec error or a timeout, release and recreate that session, falling back to the platform for the tiles in hand. Error types and timeouts are below.
  - Keep the timestamp matching and stale-frame drop.
  - `KEY_IMPORTANCE` only ranks codecs within Bushline. Give the alpha and extra sessions lower importance so those are reclaimed first. `KEY_PRIORITY` 1 is a best-effort hint.
  - Between apps, reclaim follows process priority. The real mitigations are releasing on `UI_HIDDEN` and handling reclaim.
  - **Errors:** treat `MediaCodec.CodecException`, and the `IllegalStateException` that follows a media server death, as session loss.
  - Back off per session rather than disabling for the whole process.
  - Set the timeout per device class from measured p99 (the Pixel's dav1d p99 is 117–123 ms). A fixed 500 ms could trip constantly on a slow phone and silently route everything to the platform. Count fallbacks so the probe and map flight can see them.
  - **Binder:** Android 17's Skia mutex exists because many MediaCodec instances in one process caused "binder starvation" (b/447869238). Cap total codec instances at 2–4, counting alpha sessions; stage 1 picks the number. Include that cap in the device matrix.
  - **OkHttp dispatcher:** decoding inside the interceptor holds a dispatcher slot. Bushline's `tileHttpClient` (`TileHttp.kt`) replaces MapLibre's client and sets no dispatcher, so production already runs at OkHttp's default of 5 requests per host, and so does MapBench. MapLibre's own default client sets 20 (`HttpRequestImpl`, 10 on older SDK levels). Size the dispatcher, or decode after the response so cache misses do not queue behind decode waits. Add a live-network flight, since MapBench reads a file cache only.
  - **Cancelled requests:** check `call.isCanceled()` before decoding and serve the newest requests first. Today the platform decodes only tiles that are delivered, while an interceptor decodes every response it sends. Without this check, a shared session would spend time on tiles MapLibre has already dropped while panning.
- **Memory:** a session keeps its input and output buffers; release them on trim. Expect a 20–50 MB extra transient peak, depending on requests in flight (computed). Cap requests in flight to the decoder, and reuse output arrays where OkHttp allows.
- **Alpha:** dav1d by default, as CrabbyAvif advises. On the server, keep omitting alpha on opaque tiles: no z15–z18 aerial or z13 Topo50 sample had alpha.
  - The alpha contract is binary 0/255, so a run-length mask would remove the second decode altogether. This is optional; alpha tiles are 10% of the sample.
- **Topo50 4:4:4:** not through MediaCodec. The platform dav1d component accepts profile 1 but outputs 4:2:0, and the hardware decoder lists only Main profiles.
  - Owning the conversion allows **bilinear chroma upsampling**, where the platform uses nearest. `docs/topo50-codec.md` judged 4:2:0 on bilinear desktop decodes, so bilinear matches what the user chose from.
  - **But the publishing gate checks a faithful nearest-chroma decode** (RMSE 0, `Topo50AvifTest`). Switching changes that expectation.
  - Decide the chroma mode per layer: nearest for aerial and satellite unless a comparison favours bilinear; bilinear for Topo50 if the comparison below confirms it. Update the gate and test with the switch.
  - Before switching: dump `bilinear=true` on a device, compare with `avifdec -u bilinear`, and compare against nearest and sharp-YUV encoding (libavif `--sharpyuv`) on the existing crops.
  - True 4:4:4 needs an in-process dav1d (route D), at a CPU cost not measured on a phone. If route D wins the software-tier comparison, 4:4:4 Topo50 comes with it.
- **Server:** keep profile 0, 8-bit 4:2:0, one item, no grid, an in-band sequence header and one tile size per layer.

Stages:

1. **Map-flight gate** (Pixel 9 Pro, about half a day). Install the spike, `adb reverse tcp:8088 tcp:8088`, and prime the tile cache once per layer. Then fly **aerial and Topo50** with `MapBenchActivity`, setting `route` to `platform`, `session:c2.google.av1.decoder+c2.android.av1-dav1d.decoder` and `session:c2.android.av1-dav1d.decoder+c2.android.av1-dav1d.decoder`.
   - For the dav1d route, run both `--es sessions 2 --es shareAlpha true` (two shared instances) and `--es sessions 2` (two colour plus two alpha). Sharing alternates 4:2:0 and 4:0:0 sequence headers in one Codec2 session, which is unexercised.
   - MapBench reports per step:
     - `afterAnimationMs`: idle time minus the end of the fixed 1.5 s animation, i.e. the wait for tiles;
     - `toIdleMs`: from the start of the animation.
   - Frame gaps and MapLibre's encode and render times are taken only while the camera moves. Waits for tiles after it are reported separately as `postAnimationGaps`.
   - A tile is counted when its call is still live at hand-off, since OkHttp drops responses to cancelled calls. That holds on every route. A call cancelled after hand-off can still be counted. Timeouts, fallbacks, stale frames, peak PSS and heap (sampled every 0.5 s), ART GC counts and times, and the display refresh rate are recorded too.
   - Run at least three of each with `AV1_ACTIVITY=MapBenchActivity tools/energy.py`. Collect SurfaceFlinger latency (as in `docs/performance.md`) in separate flights, because polling `dumpsys` inside an energy window adds power. Check that `refreshHz` is 120 in every run, or compare like with like. Compare routes on `socNetMj` per flight and on tiles served. A timed run must report `fetchedFromServer` 0.
   - **Go if**, across 3 runs per route with non-overlapping ranges:
     - `afterAnimationMs` p50 drops by at least 30% on the dav1d route;
     - the share of animation frames over 16.7 ms (MapBench and SurfaceFlinger) is no higher than on the platform;
     - peak app PSS during the flight (`pssMaxKb`) is within 50 MB of the platform's (the computed copy chain is 20–50 MB), and GC time (`gc`) is no more than double the platform's;
     - there are no timeouts or fallbacks.

     The thresholds are proposals for the lead to adjust.
   - In the same visit:
     - repeat the energy runs with a longer settle time and both baselines;
     - run `mode=instances` and a `mode=dump` correctness check with the final converter;
     - measure `KEY_PRIORITY` 1 and `importance`.
   - **Also before stage 2:** run the same flights on one Android 16 mid-range phone (Dimensity 7000-series or Snapdragon 7-series), with the same go criteria.
     - That is the path most phones take, and Android 16 lets the platform use all four MapLibre workers, so its gain there is unknown.
     - If it fails there, that device class stays on the platform (the allowlist row above), and the case for stage 2 rests on the classes that pass.
     - `energy.py` stops with an error if the phone exposes no power rails to Perfetto, and it finds the vendor Codec2 HAL by name (`*media.c2*`).
     - So energy may be Pixel-only; latency, CPU and frame data are not.

2. **Production decoder** (`tileapi/`, behind a flag, off by default). A guess at the size is 1,500–2,500 lines with tests: the spike's decode code alone is about 600, before lifecycle, the probe, fallback and backoff, cancellation, dispatcher sizing, fuzzing and tests. Contents:
   - port `Avif.kt` (with the stricter validation above), `Codec.kt` and the converter, using libyuv or a NEON loop;
   - colour checks: require `nclx` (or read `color_range` from the sequence header), allow only matrix 1 or 6, and check alpha-item properties. The spike now does all three;
   - the probe, with a cached result, a kill switch and a denylist;
   - volatile sources;
   - host tests for the parser on fixture tiles;
   - a device test comparing output hashes with `avifdec`.
3. **Device matrix**, which is a go/no-go before the flag is enabled:
   - the Pixel (hardware);
   - one Snapdragon 8 Gen 2+ or Exynos 2200+ Galaxy (hardware, another vendor);
   - the mid-range phone from stage 1 (the dav1d path).

   Check the probe, correctness hashes, map flight and memory on each.
4. **Optional:**
   - in-process dav1d (route D) against the MediaCodec dav1d session for the software tier;
   - MapLibre raw-pixel hand-off;
   - Topo50 bilinear and sharp-YUV evaluation;
   - the server alpha mask.

Risks:
- **Vendor quirks:** CrabbyAvif notes Mediatek NV21/NV12 switching, and that monochrome is unreliable. The probe and the per-tile fallback contain both.
- **Hardware sessions competing with video apps:** handled by reclaim handling and the fallback.
- **Parser scope:** Bushline's own encoder output only; anything else falls back.
- **A future platform fix:** the Skia mutex or CrabbyAvif policy may change. The platform path then improves on its own, and the flag can be turned off.

If the map flight shows no visible change on either session route, stop at stage 1. That would mean decode is not what limits how fast tiles appear in a real map, whatever the microbenchmarks show.
