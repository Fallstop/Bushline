# Bushline's MapLibre Android build

This build makes five changes to MapLibre Native 13.7.1. They cover native AVIF decoding,
the host for the vector Topo layer ([Vector Topo host](#vector-topo-host)), a performance fix
([paint buffers](#paint-buffers)), cache invalidation for [local vector sources](#local-vector-sources)
and [terrain shading](#terrain-shading).

The Android 13 OnePlus A6013 platform decoder drops AVIF alpha: both
`BitmapFactory` and software `ImageDecoder` return an opaque bitmap for the
published aerial coverage-edge fixture. This fork replaces only AVIF decoding
inside MapLibre Native 13.7.1. Other image formats retain the upstream path.
It is the default dependency for all app build types.

`image.cpp` replaces upstream `platform/android/src/image.cpp`. libavif parses
the container and dav1d decodes colour and alpha. libyuv 1924 accelerates the
explicit bilinear YUV-to-RGBA conversion, retaining premultiplied alpha and
libavif's scalar fallback for unsupported conversions. RGBA conversion writes directly
into MapLibre's premultiplied image allocation, without an Android Bitmap,
PNG intermediate, or recompression. The server and offline archives stay AVIF.
Each tile uses one codec thread because MapLibre already has four worker threads.
The direct path accepts SDR sRGB/unspecified CICP, no ICC/Exif/XMP, and no image
transforms, matching the published tile pipeline. Other AVIF metadata retains
Android's existing decoder rather than being silently ignored; on Android 13
that fallback retains the platform's alpha limitation.
Decoded dimensions are limited to 4096 and 16 million pixels; encoded input is
limited to 32 MiB. Animated AVIF is not a map-tile format and is rejected.

## Vector Topo host

`topo_host.cpp` is compiled into MapLibre's core. It implements a custom layer host that forwards
MapLibre's callbacks to the app's Topo layer (`toporender/blood/app`) together with what the
public custom-layer parameters leave out: the Vulkan instance, the graphics queue family and the
framebuffer's size. The renderer finds it by name (`bushline_topo_host_new`), so `version-script.in`
(MapLibre's, with that one symbol added) exports it. One line of MapLibre itself is edited, by `build.py`:
the Vulkan instance asks for API 1.1 instead of 1.0, which the renderer, sharing MapLibre's device,
requires and Android 13 guarantees. `build.py` refuses a tree where that line has changed, and packaging
checks the symbol is exported. See [vector-topo.md](../../docs/vector-topo.md).

## Paint buffers

`build.py` removes one line of `src/mln/renderer/paint_property_binder.hpp`. MapLibre 13.7.1 marks every
fill and line layer's paint vertex data as modified on every frame, when it sets pattern parameters,
although that call writes no vertex data (upstream removed the line afterwards, in maplibre-native #4765). Each such buffer was then made and compared again every frame: over a
third of the render thread while panning on a OnePlus 6T ([app-performance.md](../../docs/app-performance.md)).
Buffers are still marked when their data is written.

## Local vector sources

Each DOC data release supplies new custom vector sources for tracks, huts and campsites.
In 13.7.1 the renderer compared only the zoom range and whether each source had a loader.
When a replacement arrived within a frame, old tiles could remain visible and requests
could still go to the old provider. The recipe treats a different immutable source
implementation as a change. This clears the affected tile pyramid exactly when a new
provider is installed. Camera movement and visibility changes reuse the same implementation.

`DocOfflineRenderTest` repeatedly removes and restores a track with no network or
published basemap. The optional upstream comparison build keeps the file-backed DOC
path because it lacks this fix.

## Terrain shading

Mapbox Terrain-RGB uses the opaque colour (1, 134, 160) for 0 m. Android can
premultiply an alpha-zero mask down to RGB zero, a height of −10,000 m.
The patch in `src/mln/geometry/dem_data.cpp` substitutes that sea-level colour
for non-opaque pixels in the existing row copy, before the one-pixel border
is made. Opaque pixels and the Terrarium path are unchanged. This avoids a
second WebP decode, a full ARGB copy and a PNG compression pass in the
OkHttp client. It applies to hillshade only. The profile reader sees the original
WebP with its gaps. The stock SDK path retains `DemFillInterceptor`.

`ReliefPerformanceTest` compares the final Vulkan output to the earlier fill,
including two cell joins and a negative control with a deliberately wrong coast.
See [national terrain checks](../../docs/elevation-profiles.md#national-terrain-checks).

## Linking

MapLibre itself already compiles for size and links with `--gc-sections`, `--icf=all` and link-time
optimisation. The recipe adds two flags for the linker, which change how the library is written and not
its code: every instruction is the same but for the addresses in it, and so is what it exports.

- `--pack-dyn-relocs=relr` keeps the 24,314 relative relocations as a bitmap: 4,072 bytes in place of
  583,536. Android reads this form from version 11 on, and the app needs 13.
- `-O2`, the linker's own level, stores strings that end alike once: 12 KB less, and 59 KB less when compressed.

| `libmaplibre.so`, stripped | Bytes | Deflated |
| --- | --- | --- |
| Without them | 10,202,296 | 4,444,904 |
| `--pack-dyn-relocs=relr` | 9,622,960 | 4,388,983 |
| and `-O2` | 9,610,912 | 4,329,795 |

Not taken: `--pack-dyn-relocs=android+relr`, which also packs the 38 relocations that are left, is 592 bytes
smaller but 224 larger when compressed. `--icf=safe` in place of MapLibre's `all` makes the library 116 KB larger.

## Build

The build recipe currently requires a Linux x86_64 host, Python 3, uv, Git,
CMake 3.25+, Ninja and Android SDK NDK 28.2.13676358. The command below
uses uv to supply exactly Meson 1.10.2 without installing packages into system Python.
On Debian/Ubuntu, install the host tools with
`sudo apt-get install cmake ninja-build`. No source or output directory
belongs in git; codec and renderer dependencies go under
`~/.cache/bushline-native-avif` by default.

```sh
sdkmanager 'ndk;28.2.13676358'
uv run --no-project --with meson==1.10.2 python3 tooling/maplibre/build.py --jobs 4
./gradlew :androidApp:assembleBenchmark
```

Pass the tile API origin through the existing ignored configuration as usual.
The build script accepts `--sdk` and `--cache`, and builds for arm64-v8a alone, as the
app does. Run it before the first app build, after changing
the recipe or pins, and after deleting `build/native-maven`. Cached source and
build directories support incremental builds, from any checkout: the CMake project
is copied into the cache (`recipe/`), because a build directory is tied to its source path. The recipe does not run application
Gradle tasks. CI installs the same NDK and Meson version and builds with
two jobs before its app tasks; local builds accept one to four jobs.

Enable decoder timing with
`adb shell setprop log.tag.BushlineAvif DEBUG`; `BushlineAvif` logcat lines then
report total milliseconds, dimensions, input bytes and `parse`, `av1`, `prepare`,
and `rgba` phase milliseconds without URLs. Parse includes decoder setup; prepare
includes output allocation. Timing is off by default and makes no clock calls
while disabled.

`pins.json` records immutable source commits and upstream AAR/POM checksums.
The script verifies each input. MapLibre's Android-required submodules are
checked out at the commits recorded by the pinned renderer tree. The fork
retains the upstream AAR's classes, resources, manifest, consumer rules and
transitive Maven dependencies; it replaces its JNI libraries with the
new build. The local module is
`nz.bushline.native:maplibre-android:13.7.1-bushline.6`, under the ignored
`build/native-maven` directory. Sixteen-KiB ELF page alignment is explicit.
The native build retains the upstream artifact's Vulkan renderer. Packaging
checks the Java renderer strategy and the library's backend symbols together;
mixing Vulkan Java surfaces with an OpenGL native renderer crashes before decoding.

`-Pbushline.nativeAvif=false` selects upstream MapLibre for controlled comparisons.
This comparison option does not need the local native dependency. Do not interpret
a successful upstream AVIF decode as proof that alpha works. The native path has
passed rendered Topo50 colour, aerial coverage-edge/colour and finest-zoom fallback
checks on the Android 13 OnePlus A6013 (arm64) and an Android 16 x86_64 emulator.
See [older-phone measurements](../../docs/older-phone-performance.md) for conditions
and remaining limitations. Device timing, cache state and build type must accompany
any speed comparison. The subsequent libyuv acceleration requires the same checks
again before its results can be treated as validated; no oracle thresholds change.

## Device validation

Build debug app/test APKs with the default native dependency for rendered correctness
checks. Opt into `NativeAvifRenderTest` and `AerialFallbackRenderTest` with instrumentation
argument `nativeAvifValidation=true`. Both assert that the native build was selected.
The first checks rendered alpha/colour against independent desktop references; the
second checks the production fallback across zoom 17.5 and isolates both layers to
prove that the finest child and its coarser underlay draw. `Topo50AvifTest` uses its
independent desktop PNG oracle when the native dependency is selected.

Use `-Pbushline.testBuildType=benchmark` for the release-optimized
`MapInteractionPerformanceTest` probe. Its generated test API keeps preserve R8
optimization. Compose fixture tests must use debug: their cross-APK subclasses can
override methods R8 finalized in the host APK. The benchmark instrumentation mode
adds a loopback-only network exception; ordinary benchmark and release builds keep
the HTTPS-only policy. A performance probe passing does not validate fixture pixels.

## Licences

MapLibre retains its existing BSD-2-Clause notices. libavif 1.4.2, dav1d 1.5.3 and
libyuv 1924 (commit `644251f252a84bf8ce91ff0aca86a9b16b069ab8`)
permit source and binary redistribution, including modified versions, with the
required notices. `androidApp/src/main/assets/notices/native-avif.md` introduces the pinned
upstream licence texts in `libavif.txt`, `dav1d.txt` and `libyuv.txt`, including
libavif's third-party clauses and libyuv's patent grant. The fork's About screen exposes these files when
`BuildConfig.NATIVE_AVIF` is true.
No map/data-provider terms change.
