# Release build

Workstream W4, 2026-11-03. How a minified, signed Bushline release is configured and built, and what was checked on a device. Measured sizes and timings are in [performance.md](performance.md).

## Building

```sh
export JAVA_HOME=$HOME/.local/share/bushline/jdk21 ANDROID_HOME=$HOME/Android/Sdk
./gradlew :androidApp:assembleRelease -Pbushline.apiOrigin=https://… -Pbushline.signingFile=/path/outside/repo/signing.properties
./gradlew :androidApp:bundleRelease   -Pbushline.apiOrigin=https://… -Pbushline.signingFile=…   # AAB for Play
```

- `bushline.apiOrigin` must be HTTPS for any release task. A **signed** release also refuses to build without one, since such an app could not show a live map.
- `-Pbushline.allowUnsignedRelease=true` builds an unsigned, uninstallable APK. CI uses it to prove that R8 and resource shrinking still succeed. It needs neither a key nor an origin.

## Signing

Signing is read from environment variables first, then from a properties file. Neither is ever committed.

| Environment variable | Properties key |
| --- | --- |
| `BUSHLINE_KEYSTORE` | `storeFile` (relative paths resolve against the properties file) |
| `BUSHLINE_KEYSTORE_PASSWORD` | `storePassword` |
| `BUSHLINE_KEY_ALIAS` | `keyAlias` |
| `BUSHLINE_KEY_PASSWORD` | `keyPassword` |

The default file is `release-signing.properties` at the repository root, which is git-ignored, as are `*.jks` and `*.keystore`. `-Pbushline.signingFile=` points somewhere else. If a packaging task (`packageRelease`, `signReleaseBundle`, `packageReleaseUniversalApk`) runs without all four values, the build stops and names the variables to set. A configured keystore path that does not exist is also an error.

The device checks below used a throwaway RSA-3072 key, made with `keytool -genkeypair` outside the repository (subject "Bushline throwaway test key, Not for distribution"). It must never sign anything that is distributed. A real upload key and Play App Signing enrolment are still open.

## Versions

`bushline.version` in `gradle.properties` holds `MAJOR.MINOR.PATCH`. `-Pbushline.build=N` (0–99, default 0) separates builds of the same version. The versionCode packs these into two-digit groups: 0.1.0 build 0 is `10000`, 0.1.0 build 3 is `10003`, 1.2.3 is `1020300`. Minor and patch must stay below 100. Debug builds append `-debug` to the version name, so the Library footer shows which kind is installed.

## R8 and resource shrinking

`isMinifyEnabled` and `isShrinkResources` are on for release, with `proguard-android-optimize.txt` plus `androidApp/proguard-rules.pro`:

- **OkHttp 4.12, kotlinx.serialization 1.12 and coroutines 1.11** ship their R8 rules inside their jars (`META-INF/proguard`, `META-INF/com.android.tools/r8`). Bushline adds nothing for them. App code parses JSON through generated serializers or `JsonElement`, not reflection.
- **MapLibre Native 13.7.1.** The AAR's consumer rules keep only a handful of classes, but the C++ side (jni.hpp) looks up Java classes, fields, constructors and callbacks by name. Bushline keeps `org.maplibre.android.**` whole. It costs 0.57 MB of dex (3.55 MB against 2.98 MB with only the library's own rules, measured on this build). A narrower rule set would need every JNI path exercised, including rare error callbacks, and a crash there would only show up in the field.
- `SourceFile` and `LineNumberTable` are kept so stack traces map back with `build/outputs/mapping/release/mapping.txt`. CI uploads that file with each run.

Release APKs carry no 32-bit x86 renderer (`abiFilters` arm64-v8a, armeabi-v7a, x86_64). No Android 16 device is 32-bit x86, and the library is 13.4 MB.

## Open-source notices

The AboutLibraries Gradle plugin (`com.mikepenz.aboutlibraries.plugin.android` 15.3.0) writes `res/raw/aboutlibraries.json` for each variant from its resolved runtime dependencies. Bushline parses it with its own small reader, `notices/Notices.kt`; there is no runtime dependency. BOM entries are excluded. `strictMode = FAIL` with an allow-list (Apache-2.0, BSD-2-Clause, BSD-3-Clause, MIT) stops the build when a new dependency brings any other licence, until its notice obligations have been reviewed.

Two notices are not Gradle dependencies and are shipped as assets:

- `assets/notices/maplibre-native-android.md`: MapLibre Native's `platform/android/LICENSE.md` at tag `android-v13.7.1`, verbatim. It covers the C++ components inside `libmaplibre.so` (Boost, earcut, geojson-vt, protozero, RapidJSON, FreeType, FSST and others). Replace it when MapLibre is upgraded.
- `assets/glyphs/OFL.txt`: the Noto Sans licence, which already ships next to the glyphs.

The page is Library → Open-source notices. Data-source credits remain on the separate Sources & licences page.

## Icon and splash

The launcher icon is adaptive: a bark-ink peak on paper `#faf9f7`, ruled at its bushline by a red-ochre `#b5432a` baseplate edge, with graduations hanging below it like the ruler on the sheet. The monochrome layer for themed icons is the same peak, with the bushline as a gap. The splash is the same mark on paper.

## Device verification (2026-11-03)

Signed minified release on AVD `Bushline_Release` (Pixel 6a profile, Android 16, x86_64, SwiftShader), built against the dev tile server:

- The Topo50 map renders, and national Topo50 streams outside the bundled pack (Nelson).
- Aerial and OSM basemaps render from the server.
- Hut and track pages open.
- A followed-section recording starts as a location foreground service and ends ("Done", service gone).
- The Library opens, as do the notices page and its expandable MapLibre Native text.
- No crash or R8-related exception in the app's logcat.
