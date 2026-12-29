# Release build

Current Android builds target API 37 and support API 33 and above on arm64-v8a. The November device checks below document earlier revisions. See [current measurements](field-performance.md) for the new package and device checks.

## Building

```sh
export JAVA_HOME=$HOME/.local/share/bushline/jdk21 ANDROID_HOME=$HOME/Android/Sdk
./gradlew :androidApp:assembleRelease -Pbushline.channel=github -Pbushline.apiOrigin=https://… -Pbushline.site=https://… -Pbushline.signingFile=/path/outside/repo/signing.properties
./gradlew :androidApp:bundleRelease   -Pbushline.channel=play   -Pbushline.apiOrigin=https://… -Pbushline.site=https://… -Pbushline.signingFile=…   # AAB for Play
```

- `bushline.channel` is `github`, `play` or `fdroid`. A signed release must name it. Only `github` contains the updater and its permission to install apps ([stores.md](stores.md)).

- `bushline.apiOrigin` must be HTTPS for any release or benchmark task. A **signed** release also refuses to build without one, since such an app could not show a live map.
- `bushline.site` is the website's address (`BUSHLINE_WEB_DOMAIN` in `.env`). **Library → About Bushline** links to its privacy policy, as Google Play asks. A signed release refuses to build without it; other builds leave the link out.
- `-Pbushline.allowUnsignedRelease=true` builds an unsigned, uninstallable APK when no signing is configured. CI uses it to prove that R8 and resource shrinking still succeed, with neither a key nor an origin. The flag does not turn signing off: if signing values are present, the build signs and then needs an origin.

## Benchmark build

`./gradlew :androidApp:assembleBenchmark -Pbushline.apiOrigin=https://…` builds release code (R8, shrinking, not debuggable). It is signed with this machine's **debug** key, uses the id `nz.bushline.app.bench` and the version name suffix `-bench`, and installs beside a phone's debug app. It exists for measurements such as cold start and frames on a real phone, and must never be distributed: a real release cannot update it. Its origin follows the release rule (HTTPS only).

**On a phone that holds someone's data**, never uninstall `nz.bushline.app` or clear it. Debug builds go on with `adb install -r`. Since this branch, a normal debug build is versionCode 10000 or more. Installing an older-scheme build (versionCode 1) over it then needs `adb install -r -d`, not an uninstall. To keep a phone replaceable by older-scheme branches, build its debug APK with `-Pbushline.version=0.0.0 -Pbushline.build=1`, as the Pixel measurements did.

## Signing

Signing is read from environment variables first, then from a properties file. Neither is ever committed.

| Environment variable | Properties key |
| --- | --- |
| `BUSHLINE_KEYSTORE` (relative paths resolve against the repository root) | `storeFile` (relative paths resolve against the properties file) |
| `BUSHLINE_KEYSTORE_PASSWORD` | `storePassword` |
| `BUSHLINE_KEY_ALIAS` | `keyAlias` |
| `BUSHLINE_KEY_PASSWORD` | `keyPassword` |

An empty environment variable counts as unset. The default file is `release-signing.properties` at the repository root, which is git-ignored, as are `*.jks`, `*.keystore`, `*.p12` and `*.pfx`. `-Pbushline.signingFile=` points somewhere else. Android Studio's Generate Signed Bundle / APK passes `android.injected.signing.*` properties; those count as configured. If a packaging task (`packageRelease`, `signReleaseBundle`, `packageReleaseUniversalApk`) runs without all four values, the build stops and names the variables to set. A configured keystore path that does not exist is also an error.

The device checks below used a throwaway RSA-3072 key, made with `keytool -genkeypair` outside the repository (subject "Bushline throwaway test key, Not for distribution"). It must never sign anything that is distributed. A real upload key and Play App Signing enrolment are still open.

## Versions

`bushline.version` in `gradle.properties` holds `MAJOR.MINOR.PATCH`. `bushline.build` beside it (0–99) separates builds of the same version. Raise it in the commit that a release is tagged on. `-Pbushline.build=N` overrides it for a trial. The versionCode packs these into two-digit groups: 0.1.0 build 0 is `10000`, 0.1.0 build 3 is `10003`, 1.2.3 is `1020300`. `bushline.versionCode` repeats it for F-Droid, and a unit test compares the two. Minor and patch must stay below 100. Debug builds append `-debug` to the version name, so the Library footer shows which kind is installed.

## R8 and resource shrinking

`isMinifyEnabled` and `isShrinkResources` are on for release, with `proguard-android-optimize.txt` plus `androidApp/proguard-rules.pro`:

- **OkHttp 4.12, kotlinx.serialization 1.12 and coroutines 1.11** ship their R8 rules inside their jars (`META-INF/proguard`, `META-INF/com.android.tools/r8`). Bushline adds nothing for them. PebbleKit Android 2 needs none either: the manifest keeps the listener service, and DataStore, which it uses, brings its own rule. App code parses JSON through generated serializers or `JsonElement`, not reflection.
- **MapLibre Native 13.7.1.** The AAR's consumer rules keep only a handful of classes, but the C++ side (jni.hpp) looks up Java classes, fields, constructors and callbacks by name. Every class it can look up is therefore named in `libmaplibre.so`, so the build reads those names from the library and keeps the classes whole, with what they inherit (task `mapLibreKeepRules`, 78 classes for `13.7.1-bushline.6`, written to `androidApp/build/generated/mapLibreKeepRules/keep.pro`). R8 may shrink the rest of the SDK. Against keeping `org.maplibre.android.**` whole this takes 0.51 MB off the APK (18,262,729 to 17,755,145 B). A new version of the library brings its own names, so there is no list to look after.
- `SourceFile` and `LineNumberTable` are kept so stack traces map back with `build/outputs/mapping/release/mapping.txt`. **Archive that file with every signed APK or AAB, named by versionCode.** Each build writes its own mapping. The `mapping.txt` that CI uploads comes from an unsigned smoke build and is kept for 14 days, so it is not the one for a shipped build. Play also receives the mapping inside an AAB.

Every build contains the libraries for arm64-v8a alone. An emulator needs an image that [translates arm64 code](vector-topo.md#on-an-emulator).

## How the APK is packed

The release APK for `github` and `fdroid` holds its libraries and its dex compressed, since people download that very file, often over mobile data: 8.8 MB in place of 17.8. Android unpacks both when it installs the app, which then takes 7 MB more on the phone and, on an emulator, started as fast ([measured](performance.md#compressed-and-stored-2026-12-29)).

Nothing else is packed so. Google Play compresses what it delivers from the AAB by itself, and debug and benchmark builds of every channel store both, as the Android plugin does unless told otherwise. To measure the form that people get, install a release APK.

The libraries are linked for pages of 16 KB (`max-page-size`), which is what counts once they are unpacked. The other half of that rule, their place in the APK, is about stored libraries only: `zipalign -c -P 16 -v 4` passes the compressed ones as `OK - compressed`.

## Open-source notices

The AboutLibraries Gradle plugin (`com.mikepenz.aboutlibraries.plugin.android` 15.3.0) writes `res/raw/aboutlibraries.json` for each variant from its resolved runtime dependencies. Bushline parses it with its own small reader, `notices/Notices.kt`; there is no runtime dependency. BOM entries are excluded, and a dependency without a declared licence fails the build (`requireLicense`). `strictMode = FAIL` with an allow-list also stops the build when a new dependency brings any licence other than Apache-2.0, BSD-2-Clause, BSD-3-Clause or MPL-2.0, until its notice obligations have been reviewed. BSD and MIT texts in the generated JSON are SPDX templates with `<year> <owner>` placeholders. Before such a licence or library is allowed, its real copyright notice must be vendored under `assets/notices` and listed on the page.

These notices are vendored or written by hand:

- `assets/notices/maplibre-native-android.md`: MapLibre Native's `platform/android/LICENSE.md` at tag `android-v13.7.1`, verbatim. It covers most C++ components inside `libmaplibre.so` (Boost, earcut, geojson-vt, protozero, RapidJSON, FreeType, FSST and others), but not all of them.
- `assets/notices/maplibre-native-components.md` fills the gaps. The library's symbols and C++ namespaces show ICU 61.1, glslang, Vulkan Memory Allocator, Vulkan-Headers, PMTiles (`pmtiles::`), the MapLibre Tile decoder (`mlt::`) and jni.hpp (`jni::`), which upstream's Android notice omits. Their licences were copied from the commits that `android-v13.7.1` pins, followed by the FastPFOR, SIMDe, nlohmann/json and HarfBuzz entries from the root `LICENSES.core.md` at that tag. **When MapLibre is upgraded, refresh both files and check the `.so` for new components** (list the C++ namespaces in its demangled symbols and search its strings for library names, as was done here).
- `assets/notices/maplibre-gestures-android.md`: the gestures library's `LICENSE.md` at tag `0.0.4`, verbatim, for its BSD copyright lines.
- `assets/notices/protobuf.txt`: the `LICENSE` of Protocol Buffers at tag `v28.2`, verbatim. PebbleKit stores a setting with AndroidX DataStore, which contains protobuf-javalite 4.28.2 under another package name (`androidx.datastore:datastore-preferences-external-protobuf` 1.1.7, the one BSD-3-Clause library). The version is in its `RuntimeVersion` class.
- `assets/notices/topo-renderer.txt`: what `libbushline_topo.so` has in it besides Bushline's own code. That is parts of Blood's standard library, with constants from FDLIBM and musl, and functions after FreeBSD's msun (`toporender/blood/net/msun.blood`). **When Blood is upgraded, go through its `THIRD-PARTY-NOTICES.md` again** for parts of the library that the app uses: the names of its functions are in the library under `build/native-topo/symbols`.
- The Public Suffix List, which OkHttp embeds (`okhttp3/internal/publicsuffix`) under MPL-2.0 although its POM says Apache-2.0. The page names it, gives its source address and shows the MPL-2.0 text, which the plugin adds through `additionalLicenses`.
- `assets/glyphs/OFL.txt`: the Noto Sans licence, which already ships next to the glyphs.

The notices are the second half of Library → About Bushline, after the map data sources and licences (see [library-ia.md](library-ia.md)).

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
