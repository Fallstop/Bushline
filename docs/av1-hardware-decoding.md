# AV1 hardware decoding for raster tiles

Workstream W6, 2026-11-03. Question from the user: how can Bushline use AV1 hardware decoding on as many phones as possible?
Code: `spikes/av1-hw/` (standalone app `nz.bushline.av1bench`; production rendering is unchanged). Review ledger: [av1-hardware-decoding-review.md](av1-hardware-decoding-review.md).

PLACEHOLDER-SUMMARY

## 1. Today's decode path

Every Bushline raster layer (aerial, satellite, Topo50) is AVIF. A tile goes through these steps:

1. **MapLibre Native 13.7.1** (tag `android-v13.7.1`, commit `4cf121e515d8d065b57cd555a0b231ea27ff0e5d`):
   - `src/mln/tile/raster_tile_worker.cpp`: `RasterTileWorker::parse` calls `decodeImage(*data)` on a background worker.
   - `platform/android/src/image.cpp`: `decodeImage` copies the bytes into a Java `byte[]` and calls `BitmapFactory.decodeByteArray` without options, so the result is ARGB_8888 premultiplied (`platform/android/src/bitmap_factory.cpp`).
   - `Bitmap::GetImage` (`platform/android/src/bitmap.cpp`) then copies the pixels into a `PremultipliedImage`.
   - MapLibre has no format-specific decoder of its own on Android. The background scheduler is a `ThreadPool` of four threads (`src/mln/util/thread_pool.hpp`, `ParallelScheduler(3)` = 1 + 3).
2. **Skia in the Android framework.** `BitmapFactory` uses Skia's decoder registry (`external/skia/src/codec/SkCodec.cpp`).
   - In framework builds (`SK_BUILD_FOR_ANDROID_FRAMEWORK`), AVIF goes to `SkAvifDecoder::CrabbyAvif`. This holds on `android16-release` (`bcb0f77c44783b1800ba37641ba7ecab04f05e07`) and `android17-release` (`508606366e71a3daa933a4e08bc49b84e387ec18`).
   - It is not libavif, which is used only outside the framework, and not `SkHeifDecoder`, which comes later in the list on Android 16 and is absent from this list on 17.
   - `src/codec/SkCrabbyAvifCodec.cpp` says: "Android uses MediaCodec for decoding the underlying image." It converts YUV to RGB with `AVIF_CHROMA_UPSAMPLING_FASTEST`.
   - **Android 17 only:** `onGetPixels` takes a process-wide static mutex, "so that a single app process can only create one MediaCodec instance at a time" (b/447869238). This is not in `android16-release` or `android16-qpr2-release`. On the Pixel (Android 17), MapLibre's four workers therefore decode AVIF one at a time.
3. **CrabbyAvif** (`external/rust/crabbyavif`; `android16-release` `9f3e32a2ffc45466eaed69ad522080cbf67f827b`, `android17-release` `c718caf5bc658d3f806a442666800781c66a5274`), `src/codecs/android_mediacodec.rs`:
   - `get_codec_initializers` tries **`c2.android.av1-dav1d.decoder` by name first**. It moves "any decoder for `video/av01`" to the front only when `prefer_hardware_decoder()` is true.
   - `prefer_hardware_decoder()` requires the system property `media.stagefright.thumbnail.prefer_hw_codecs=true`. The image must also not be an alpha or gain-map item, and must be AV1 profile 0 and 8-bit.
   - The source comment explains the alpha exclusion: monochrome images "using hardware for that is unreliable".
   - On the Pixel 9 Pro the property is unset (`getprop` returns empty), so **hardware is never chosen**.
   - Apps cannot set it. The `media.crabbyavif.debug.decoder` override is also a system property.
   - `src/decoder/mod.rs` `create_codecs` makes one MediaCodec per item: colour, plus one more for alpha. `initialize_impl` configures it with `low-latency` 1 and `importance` 1, calls `AMediaCodec_createCodecByName`, and deletes it when the decode finishes.
4. **Codec2** runs `c2.android.av1-dav1d.decoder` in the `media.swcodec` process, over binder. Every tile creates and destroys at least one Codec2 component. That is the 103 `CCodec: Created component [c2.android.av1-dav1d.decoder]` lines W4 saw in one aerial session.

Colour handling on this path is correct for Bushline's tiles:
- The tiles carry an `nclx` box with primaries 1, transfer 13, matrix 6 (BT.601) and full range. Alpha tiles also carry a monochrome lossless `auxl` item.
- CrabbyAvif lets the `colr` box override what MediaCodec reports for AVIF (`copy_properties_from`).
- Measured on the Pixel: the platform output is **bit-identical to `avifdec -c dav1d -u nearest`** for all 76 sampled tiles, colour and alpha (section 4).

PLACEHOLDER-REST
