# Older-phone performance

2026-11-07. Tested on OnePlus 6T (ONEPLUS A6013), Android 13/API33, at 60 Hz.
Android 13 is now the minimum; target SDK remains 37. The native AVIF decoder is
the default. Source encoding, resolution, dates and quality settings are unchanged.

## Final measured comparison

The baseline snapshot contains only Android 13 compatibility changes. The final
optimized app includes the UI/tile changes and libavif/dav1d/libyuv decoder.
Both instrumented benchmark builds use the exact same probe source and generated
test API keep rules, current DOC from release `2026.11-nz12`, retained caches,
one warm-up menu pair and four measured pairs. Both probes passed all 32 phases.

| Measurement | Baseline | Final optimized |
| --- | ---: | ---: |
| Open layers: median of four per-transition p90 HWUI durations | 135.47 ms | 24.43 ms |
| Close layers: same metric | 72.49 ms | 29.93 ms |
| Aerial z17.5, first visit in run: camera to idle | 1,117 ms | 518 ms |
| Aerial z17.5, repeated view: camera to idle | 1,114 ms | 351 ms |
| Aerial repeated pan 0: camera to idle | 3,014 ms | 1,035 ms |
| Aerial repeated pan 1: camera to idle | 1,981 ms | 729 ms |

Every listed aerial phase had zero HTTP network/cache reads in both runs.
These are retained-cache results, not cold network loads. Pans include a 700 ms
camera animation. Native map idle also counts empty/missing tiles, so it does
not independently prove every visible texture arrived. Pixel correctness is
checked separately with fixed offline fixtures.

The optimized run preceded the final baseline. Both were charging at 100%, with
thermal status 0; battery temperatures were 27.6°C optimized and 27.5°C baseline.
This is one paired run, not a population-wide estimate. HWUI durations are not
Android's jank classification and do not measure the map SurfaceView directly.
Some frame times still exceed the 16.7 ms budget. Cached Topo50 idle was largely
unchanged in earlier comparisons. No cold-start texture-completion or battery
improvement is claimed.

Earlier controlled debug and platform-only benchmark comparisons independently
showed the menu improvement. Their raw results remain available; the table above
uses the final build and final matching baseline. Detailed FrameMetrics showed
little layout/measurement cost; animation, drawing and GPU work were larger.

## Native decoding

Both Android AVIF APIs dropped alpha on this phone: BitmapFactory and software
ImageDecoder returned an opaque coverage-edge bitmap. The platform fixture probe
measured about 55 ms median decode time across six tiles ×5; this is a different
measurement from the renderer timings above.

The pinned native build keeps upstream MapLibre's Vulkan renderer and Java API.
Libavif/dav1d decode straight into its premultiplied image allocation; libyuv
accelerates colour conversion while retaining explicit bilinear sampling.
There is no PNG intermediate or server re-encoding. Each decoder uses one codec
thread because MapLibre already has a tile-worker pool.

DEBUG phase profiling identified RGBA conversion as 78% of summed decode time.
For the same 25 fixture-sized samples and camera sequence in debug apps:

| Native timing, median | Scalar conversion | Accelerated conversion |
| --- | ---: | ---: |
| RGBA conversion | 13.98 ms | 1.31 ms |
| Total decode | 18.86 ms | 3.97 ms |

These are wall-clock samples under renderer load; component medians are not additive.
Timing is off by default and performs no clock calls when disabled.

All three unchanged rendered tests passed on the OnePlus/API33 and Android 16
x86_64 emulator: aerial coverage alpha/colour, Topo50 desktop PNG colour references,
and parent/child fallback through z17.5. The fallback test hides each layer in turn
to prove both the finest child and its coarser underlay contribute. No oracle
tolerances were relaxed for acceleration.

## Application changes

Layers previews share one serialized native snapshotter per page, defer native
work until after the transition, prepare pruned styles off Main and retain up to
2 MiB of preview bitmaps across reopening. Cancellation discards interrupted native
instances; memory/configuration callbacks evict cached bitmaps safely.

Camera moves skip bounds projections only needed at idle. Overlay geometry is
memoized by its actual inputs. Sheet insets reach MapLibre after motion settles.
Coverage facts/credits reuse exact cell bounds, totals and source IDs prepared
off Main, bounded to sixteen layer identities from one release.

The aerial fallback starts at the finest main-source boundary (17.5 for 512 px
tiles/maxzoom18), avoiding duplicate decode/upload below that level while keeping
the coarser underlay where required. Source zoom ranges are preserved.

Tile HTTP dispatch is bounded at twelve calls. PMTiles leaves load on demand with
sixteen directories/8,192 entries retained per archive; the archive-index cache
holds 32 archives. Four metadata workers fetch independent layers, retaining atomic
hash verification. Fresh metadata reuses its already verified graph.

Installed-area recovery overlaps release discovery, but tile requests still wait
for verification, preserving installed-first correctness. Android 13 downloads use
ordinary network-constrained resumable jobs; Android 14+ keeps user-initiated jobs.

## Build, review and validation

See the [native build recipe](../tooling/maplibre/README.md) and
[review ledger](reviews/older-phone-performance.md). Source revisions, dirty trees,
decoder-overlay identity and Java/native renderer agreement are checked before
packaging. Alternate cached libyuv sources are rejected. Exact codec/converter
notices are exposed in About. CI prepares both ABIs before app builds; CI itself
has not run for these uncommitted changes.

Final checks passed: 280 shared test executions, 216 Android host tests, lint,
ordinary benchmark assembly, unsigned release APK and AAB assembly. Both ABI pixel
suites and both final interaction probes passed. All review loops ended cleanly.

Instrumented benchmark builds preserve test-used APIs; ordinary builds do not
include those keep rules or the test loopback exception. Compose fixture tests use
debug because cross-APK subclasses conflict with R8-finalized host methods.

The final ordinary benchmark APK was installed on the OnePlus and its installed
SHA-256 matched the validated artifact. ELF Build IDs and 16 KiB ELF/ZIP alignment
were checked. APKs, raw logs, source/rule snapshots and hashes are kept locally in
ignored `build/performance`; `final/Bushline-optimized.apk` is the installed build.
