# Release-build review ledger (W4)

Section review for branch `t3/release-build`. Reviewers read `git diff origin/main...HEAD` and never edit. Per the lead's 2026-11-03 update, each round is a fresh delegate on Claude Opus 5.5 at high effort (not GPT-6.1 Sol). The loop stops on a round with no valid findings, or after four rounds.

## Round 1

| # | Finding | Severity | Verdict | Action |
| --- | --- | --- | --- | --- |
| 1 | OkHttp embeds the Public Suffix List (MPL-2.0) but its POM says Apache-2.0, so no notice is shown | Medium | Valid (APK has `okhttp3/internal/publicsuffix/NOTICE`) | Notices page entry with source address and MPL-2.0 text, via `additionalLicenses`. Documented in release.md. |
| 2 | BSD/MIT JSON texts are SPDX templates with `<year> <owner>`; the gestures library's copyright line was missing; the allow-list gave false assurance | Medium/low | Valid | Vendored the gestures `LICENSE.md` (tag 0.0.4). Allow-list cut to Apache-2.0, BSD-2-Clause and MPL-2.0. The rule for vendoring copyright lines is documented. |
| 3 | The CI `mapping.txt` is not the shipped build's mapping | Low | Valid | release.md: archive the mapping with every signed build, by versionCode. |
| 4 | Signing edge cases: relative env path base, empty env var shadowing the file, `allowUnsignedRelease` with signing env set | Low | Valid | Blank env vars count as unset. `BUSHLINE_KEYSTORE` resolves against the repository root. Docs describe all three. |
| 5 | `.gitignore` misses `*.p12` and `*.pfx` | Low | Valid | Added. |
| 6 | The 76 KB MapLibre notice was one `Text`, with raw markdown links | Low | Valid | One `Text` per paragraph, links shown as "name (url)", hard wraps reflowed, rule lines dropped. Expanding it on the emulator: worst frame 50 ms of 120 (SwiftShader). Unit tests added. |
| 7 | R8 turns `it::class.simpleName` fallbacks into obfuscated names (`ImageryRepository.kt:72`, `FixtureInstaller.kt:29`) | Low | Valid, but outside W4's files | Reported to the lead for the owners (imagery and `pack/*`, which W3 is retiring). Resolved: both files removed on `t3/retire-pack`. |
| — | Libraries without a licence would vanish from the grouped page | Latent | Valid | `requireLicense = true` fails the build instead. |

## Round 2

| # | Finding | Severity | Verdict | Action |
| --- | --- | --- | --- | --- |
| 1 | `libmaplibre.so` contains ICU, glslang, Vulkan Memory Allocator and Vulkan-Headers code that MapLibre's Android notice omits | Medium | Valid (`ubidi_*_61`, `glslang`, `VmaBlockMetadata` and `vk::Device` strings in the arm64 library). The root `LICENSES.core.md` also lists FastPFOR, SIMDe, nlohmann/json and HarfBuzz. | New `assets/notices/maplibre-native-components.md` with those licences, taken from the commits `android-v13.7.1` pins. Listed on the page. release.md says how to refresh it on upgrade. |
| 2 | "Full AOT is the upper bound" is reasoning, not measurement; the `speed-profile` row included earlier JIT samples | Low | Valid | performance.md reworded: no gain shown on this setup, the question stays open for a phone run, and the profile state is stated. |
| 3 | Android Studio's injected signing properties were treated as "not configured" | Low | Valid | `android.injected.signing.store.file` counts as configured; such builds still need an HTTPS origin. Checked with a dry run. |

## Round 3

This round reviewed the benchmark build type, the two-ABI filter, the AAB step in CI and the phone baselines.

| # | Finding | Severity | Verdict | Action |
| --- | --- | --- | --- | --- |
| 1 | The 208–210 ms `libmaplibre.so` load is an emulator figure but sat in the phone section next to the phone's 276 ms | Low/medium | Valid | Labelled as emulator debug (185–210 ms across both sessions), with the phone comparison removed. |
| 2 | The HTTPS-origin check ignored `benchmark` tasks, so `http://127.0.0.1:8088` could build a non-debuggable app that blocks cleartext | Low | Valid | `Benchmark` tasks are checked too. Confirmed with a dry run: benchmark with a loopback origin fails, debug still builds. |
| 3 | The benchmark build type was undocumented in release.md | Low | Valid | Section added: how to build it, debug key, `.bench` id, never distribute. |
| 4 | Stale "see the caveat below" in the emulator section | Low | Valid | Restated in place. |
| 5 | The phone's versionCode 1 debug build was not reproducible from the docs; the downgrade path was undocumented | Low | Valid | Exact properties documented. release.md says to use `adb install -r -d`, never uninstall, on a phone with user data. |

## Round 4

| # | Finding | Severity | Verdict | Action |
| --- | --- | --- | --- | --- |
| 1 | `libmaplibre.so` contains the `pmtiles::` (Protomaps PMTiles, BSD-3-Clause) and `mlt::` (MapLibre Tile decoder) namespaces, with no notice | Medium | Valid | Licences added from the commits `android-v13.7.1` pins: PMTiles `e232df5`, maplibre-tile-spec `751ebb1` (MIT OR Apache-2.0). While checking the reviewer's namespace list, `jni::` turned out to be mapbox/jni.hpp (ISC), a separate repository with no notice, so its licence was added too (`57ca9ed`). The upgrade check in release.md now lists the library's C++ namespaces. |
| 2 | The ABI size history mixed APK sizes from before and after the merges with a 9.6 MB difference | Low | Valid | Reworded: 9.61 MB is the removed 32-bit ARM library, and the two APK sizes straddle the merges. |

This is the fourth and last round under the loop's cap. Round 4 still had valid findings, so the loop ended at the cap rather than on a clean round. Every finding was fixed or handed to its owner.
