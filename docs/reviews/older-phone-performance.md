# Older-phone optimization review ledger

2026-11-07. Scope: Android 13 compatibility and application map-loading performance.

## Section 1: tile loading, metadata and compatibility

Sloop round 1, GPT-6.1 Sol High: LGTM, no concrete findings.
Reviewed bounded HTTP concurrency, lazy PMTiles directories, archive-index retention,
parallel metadata loading with atomic verification, and Android 13 job API guards.
Reviewer reported 17 targeted tests passing and lint with zero errors. No edits by reviewer.
No declined or deferred code findings.

At this section boundary, device validation was pending. The baseline APK (HEAD plus minSdk and guarded job
compatibility changes) installed and launched on OnePlus A6013 / Android 13. The
device hub failed two screenshot attempts despite refreshing device discovery.
Later instrumentation results are recorded below and in the performance report.

## Validation before UI integration

`:shared:allTests :androidApp:testDebugUnitTest` passed: 280 shared test results
(includes platform executions) and 207 Android host tests, zero failures/errors.
These counts precede the Astra UI changes and are not device measurements.

The user explicitly replaced Opus with Astra for UI optimization in this task;
the general repository preference for future UI work remains unchanged.

## Section 2: Astra UI and renderer integration

Sloop round 1, GPT-6.1 Sol High: LGTM, no concrete findings. Checked snapshotter
reuse/cancellation against the pinned SDK/native implementation, bounded bitmap
cache, sheet-settle insets, Compose memoization keys, and aerial layer minzoom.
No declined/deferred review findings; reviewers made no edits.

The integration run caught a new hillshade test using a release fixture without
DEM data. Fixed the test fixture and reran checks. Preview completion is posted
until after MapSnapshotter resets its callbacks; interrupted instances are discarded.

## Remaining performance validation

- Device before/after startup, layer-sheet frame times, and unloaded-area panning.
- Aerial fallback first activation at the finest zoom (parent tiles remain enabled).
- Tune the bounded HTTP concurrency using phone measurements, not assumed speedup.
- Installed-area recovery still verifies objects before releasing tile requests.
  Removing that gate needs staged verification that preserves installed-first
  correctness; no unsafe timeout/bypass was introduced.
- This first pass required no renderer fork or encoding changes. Iteration 3 adds
  a decoder fork after device tests exposed the platform's AVIF alpha failure.

## Final integrated checks

After all fixes, `:shared:allTests :androidApp:testDebugUnitTest :androidApp:lintDebug
:androidApp:assembleBenchmark` passed. Shared test results: 280; Android host tests:
210; zero failures/errors. Both sloop sections stopped at LGTM in their first round.
At this boundary, device interaction had stopped after the repeated Device Hub
failure. Later iterations use project instrumentation directly. Changes are uncommitted.

## Iteration 2: startup overlap and cache reuse

Sloop round 1: LGTM, no concrete findings on installed-first safety, recovery races,
error lifecycle or cache validity. Covers independent area recovery, reuse of the
verified metadata graph, prepared preview style cache and memory-pressure eviction.
No reviewer edits or declined findings.

On OnePlus A6013 / API 33, the existing AVIF decode fixture failed alpha validation:
BitmapFactory returned no transparent pixels. A separate getPixels-based probe
confirmed both BitmapFactory and software ImageDecoder return ARGB_8888 with
hasAlpha=false for the corner fixture. This is not a pixel-buffer interpretation
artifact. Preview cache device checks passed (two tests).

A real map interaction probe passed, but its first run began while DOC was still
loading, so its timing is exploratory rather than a controlled comparison.

## Iteration 3: native AVIF fork — round 1

Two P2 findings accepted after checking correctness, reachability, scope,
proportionality and risk. Both affect validation of the explicitly authorized fork
and have local fixes:

- Fixed: native-render test could pass using the platform decoder on newer phones.
  It now asserts `BuildConfig.NATIVE_AVIF` before testing.
- Fixed: source pins checked only git HEAD, allowing modified cached source files.
  The recipe rejects tracked/untracked changes except its deliberate decoder overlay,
  both before source use and before packaging. A temporary-repository check confirmed
  dirty tracked source rejection. Stale unused cache submodules also need cleanup.

Re-check and device native validation remain pending.

### Native round 2

Accepted P2: benchmark native fixture validation was blocked by the production
HTTPS-only network policy. Added a loopback-only resource override included solely
when `bushline.testBuildType=benchmark`; ordinary benchmark and release builds keep
the main policy. API-origin validation remains HTTPS-only for benchmark/release.
This is a local test configuration fix; no deployment or service changes.

After the server restart no build processes remained. Native compilation resumed
from cached objects using the latest recipe. Its source-tree validation passed after
deinitializing stale unused submodules. Device validation and final re-check remain.

### Native runtime build correction

The first x86_64 runtime check caught a native/Java renderer mismatch: the pinned
upstream AAR uses Vulkan, while the first native recipe built OpenGL. A symbolicated
SIGFPE identified a GL buffer-alignment calculation with no GL context. The recipe
now builds Vulkan, preserving the upstream renderer, and packaging checks the Java
renderer strategy against native backend symbols. The rejected build is not valid
performance or decoder-correctness evidence. Both ABIs must be rebuilt and retested.

### Native round 3

Sloop, GPT-6.1 Sol High: LGTM. Rechecked the resolved native findings, Vulkan
backend packaging guard, independent desktop oracle hashes, codec notices, and
the explicit benchmark instrumentation configuration. No remaining review findings.
The loop stops after three native rounds; runtime correctness remains a separate gate.

Benchmark instrumentation now generates targeted host API keep rules from test
bytecode using AGP's pinned R8 TraceReferences. This resolves missing shared classes
without disabling optimization or changing ordinary release/benchmark builds.
Comparisons use the same generated rules for baseline and optimized apps; they
are instrumented release-mode results, not byte-identical production builds.

## Iteration 4: prepared coverage facts

Sloop round 1, GPT-6.1 Sol High: LGTM. Checked release/index cache invalidation,
synchronization, exact geometry, source ordering and attribution preservation.
No reviewer edits or declined/deferred findings. Coverage bounds and area totals
are prepared off Main during style construction and retained in a bounded cache;
map quality and source metadata are unchanged. Android host tests passed with
the new projection-equivalence and boundary regression checks.

## Iteration 5: finest-level fallback regression

Sloop round 1, GPT-6.1 Sol High: LGTM. The offline regression uses hash-verified
AVIF fixtures and desktop colour expectations at z17.4 and z17.6. Hiding each
production layer separately proves child imagery, parent underlay, alpha coverage
and inactivity below the threshold. No reviewer edits or remaining findings.
Runtime execution is a separate gate.

All three native rendered checks subsequently passed on OnePlus A6013/API33
and Android 16 x86_64: aerial alpha/colour, Topo50 desktop colours, and the
finest-level fallback transition. The APKs' ELF Build IDs matched the corrected
Vulkan libraries before installation. The native release-mode interaction probe
also passed all 32 phases. Captures and binary fingerprints remain in ignored
`build/performance/native-vulkan`.

Integrated platform checks after the harness and coverage changes passed:
280 shared test executions, 216 Android host tests, lint and ordinary benchmark
assembly. The matched instrumented release-mode menu probes also passed; see the
[performance report](../older-phone-performance.md) for conditions and limits.
Compose fixture tests use debug because R8 can finalize host methods overridden
only in their separate test APK. No benchmark-fixture success is claimed.

## Native default and accelerated conversion

Native default/CI/phase-timing section: sloop round 1, GPT-6.1 Sol High, LGTM.
Both-ABI native preparation now precedes app builds in CI; explicit platform
comparison remains available. DEBUG-disabled phase profiling makes no clock calls.

Measured conversion cost justified pinned libyuv acceleration while retaining
bilinear sampling, premultiplied alpha and unchanged test thresholds. The exact
libyuv licence and patent notice are exposed in About.

Libyuv review round 1 found P2: libavif's gitignored `ext/libyuv` could override
the separately pinned checkout. Accepted after checking correctness, reachable
cache reuse, provenance scope, a local fix and unchanged runtime semantics.
CMake now rejects the alternate directory before configuration, and Python rejects
it before source use and packaging. An isolated git fixture proved rejection even
when the alternate is ignored. The full recipe reran with both fingerprints current.

Libyuv round 2: LGTM; no remaining findings. All review loops stopped cleanly.
Accelerated runtime validation is separate from this static review.

The accelerated build subsequently passed all three unchanged rendering tests on
both supported ABIs. Matched fixture-sized phone samples reduced median conversion
time from 13.98 to 1.31 ms and total decode from 18.86 to 3.97 ms. The final native
interaction probe passed all 32 phases. Final default-native host tests and lint
passed, as did ordinary benchmark, unsigned release APK and release bundle builds.
The ordinary benchmark APK preserves the HTTPS-only policy, bundles exact notices,
targets minSdk33 and passes ELF/ZIP 16KiB alignment checks. CI itself has not run.
