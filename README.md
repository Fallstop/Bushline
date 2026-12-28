# Bushline

Bushline is an offline hiking map for Aotearoa New Zealand, built for [Android](#build-and-run) and the [web](web/README.md). Explore LINZ Topo50 and Topo250, plan a walk along mapped paths and roads, then keep the map, search and route on your device.

**Install:** download the Android APK for 64-bit ARM phones running Android 13 or newer from the website's download page or the [releases](https://github.com/Fallstop/Bushline/releases). From build 12 it checks daily for new releases, pre-releases included, downloads updates over unmetered networks and asks before installing. This is a development version that has not yet been field-tested outdoors.

| Explore | Plan | Check the hut | Follow |
| :-: | :-: | :-: | :-: |
| ![The bearing tape, scale and search over Fiordland](docs/screenshots/field/home.webp) | ![A two-point route following roads at Taupō](docs/screenshots/field/plan.webp) | ![Clinton Hut with bunks, altitude and DOC alerts](docs/screenshots/field/clinton-hut.webp) | ![A simulated walk showing distance to the next stop](docs/screenshots/field/follow.webp) |
| **Milford Track** | **Elevation** | **Save an area** | **Offline aerial** |
| ![A DOC walk with its line, time and alerts](docs/screenshots/field/milford.webp) | ![An offline route profile on the Wellington street map](docs/screenshots/field/elevation.webp) | ![A smaller Wellington area reusing layers already on the phone](docs/screenshots/field/offline.webp) | ![Saved aerial photographs with the network turned off](docs/screenshots/field/aerial.webp) |

These are Android emulator captures with the `2026.11-nz17` map release. The location and heading are simulated. Alerts in screenshots reflect the data available during the run.

## Start with the map

- **Find a place.** Search DOC tracks, huts, campsites, guide walks, NZ Gazetteer names or your own Library. Paste a grid reference, latitude and longitude or a shared map link. The ruler shows ground distance. The top tape shows bearing. **Map layers → Map key** explains the instruments and symbols.
- **Plan a route.** Tap the map or search for points. Legs follow the [walking network](toporender/NETWORK.md) by default. Dashed lines join points directly. Move, insert, name or remove points. Switch individual legs, close a loop, reverse direction or pick a destination first. Undo and redo work across edits.
- **Measure.** Tap the ruler or choose Measure. See the total, the last leg and its true bearing. Close a straight outline to measure area. Keep a measurement as a route or take a valid outline into the offline map chooser.
- **Check the walk.** Review the elevation trace, estimated walking time, DOC details, photographs and relevant [alerts](docs/doc-guide.md). Scrub the profile to see the corresponding point on the map. A gap in the line remains a gap.
- **Save a map.** Frame a view, draw a boundary or use a trip. Choose layers and check the transfer estimate. Overlapping areas share data. Check saved maps, repair damaged pieces, pause, resume or remove downloads. Android also supports background transfers and an unmetered connection preference.
- **Walk and record.** Follow in either direction, trim a section, see the distance remaining or record without a route. A pause or loss of position starts a new segment. Android uses a location foreground service. Keep the browser visible while recording on the web.
- **Use the Library.** Organise routes, places, walks and offline maps. Preview GPX files together or [export a collection](docs/field-guide.md#move-trips-to-another-device) as a ZIP. Add an HTTPS XYZ source or line up a photo of a map. Move individual photo corners to refine the fit.

See the [field guide](docs/field-guide.md) for controls, offline behaviour, storage compatibility and troubleshooting.

## Map data and licences

Imagery is re-encoded as AVIF, and elevation as lossless WebP. Topo is drawn by Bushline from LINZ's vector data into packs ([toporender/README.md](toporender/README.md), [TOPO250.md](toporender/TOPO250.md)). Bushline keeps only its own derivatives, not the source files. Details: [nationwide-sources.md](docs/nationwide-sources.md), [coverage-progress.md](docs/coverage-progress.md).

| Layer | Source | Coverage in `2026.11-nz17` | Licence |
| --- | --- | --- | --- |
| Topo | LINZ NZ Topo50 vector data (release 67) and relief shade; NZ Topo250 vector data and relief zoomed out. Drawn by Bushline; not part of the tile release | Topo50 national without the Chatham Islands; Topo250 national with them | CC BY 4.0, Toitū Te Whenua LINZ |
| OSM | Protomaps build of OpenStreetMap | National (Chatham Islands not yet), z0–14 | ODbL, © OpenStreetMap contributors |
| Aerial | LINZ `nz-imagery` surveys, never upsampled; finest level about 0.25 m (z18), coarser surveys stay coarse | 6,109 cells, 99.0% of NZ's land. The rest, mostly Fiordland and the Southern Alps, has no modern or colour survey | CC BY 4.0; the licensor is the council or agency for each survey |
| Satellite | LINZ 10 m mosaic, Sept 2025–April 2026 | National | CC BY 4.0, Planet; contains modified Copernicus Sentinel data 2025–2026 |
| Elevation | LINZ `nz-elevation` LiDAR over the 8 m national DEM | National, 459 cells, z5–13 | CC BY 4.0; the licensor varies by survey |
| DOC | DOC tracks, huts and campsites open data; the guide's text, facts and alerts from DOC's API and website | National | CC BY 4.0, Crown copyright, Department of Conservation. Photos carry their own credit and licence; only reusable ones are kept |
| Walking network | LINZ Topo50 road, track and ferry lines, with DOC tracks laid over. One 18 MB file beside the Topo packs; not part of the tile release | National, without the subantarctic islands | CC BY 4.0, Toitū Te Whenua LINZ and Department of Conservation |
| Place names | NZ Gazetteer with 45,646 features. Searched locally on both platforms | National | CC BY 4.0, Toitū Te Whenua LINZ |

Bushline never bulk-downloads from public OSM tile servers.

## How it is built

| Part | Path | What |
| --- | --- | --- |
| Android app | `androidApp/` | Kotlin, Jetpack Compose and MapLibre Native 13.7.1. minSdk 33 (Android 13), target 37. One map with a bottom sheet of pages; no tabs, no WebView. Topo is a MapLibre custom layer drawn by the native `toporender` renderer inside MapLibre's own frame. |
| Shared module | `shared/` | Kotlin Multiplatform (JVM and Android targets; iOS not yet). Tile API client, offline area planning and downloads, DOC data, route planning, GPX, elevation sampling, tracking and recording. |
| Tile server | `tileserver/` | One program in Blood that publishes PMTiles v3 archives and serves them under [tile API v1](docs/tile-api.md): immutable releases with content-addressed objects. Ships as a Docker image. |
| Topo renderer | `toporender/` | Rust and Blood. Builds Topo packs from LINZ vector data (Rust), draws them on the GPU and finds the way over the walking network, for the app and the web (Blood). A pack is one immutable file: about 1.5 GB for national Topo50 and 97 MB for Topo250. The app reads it a tile at a time by range request and keeps the tiles it has read on disk. |
| Web app | `web/` | React and MapLibre GL JS with WebAssembly for vector Topo and routing. IndexedDB and Cache Storage keep personal and offline data. Served by a Cloudflare Worker that proxies the tile API. See [web/README.md](web/README.md). |
| Pebble | `pebble/` | A topo watchface and a walking app for the Pebble Round 2, in C with a TypeScript phone script. Map tiles come from `toporender/crates/topo-watch`; where the Android app is installed, the walking app takes from it what the phone holds of the map ([docs/pebble-link.md](docs/pebble-link.md)). See [pebble/README.md](pebble/README.md). |
| Data pipelines | `tooling/` | Python builders for aerial and satellite AVIF cells, the lossless Terrain-RGB elevation layer, and DOC snapshots, with inputs pinned in lock files. |

Vector tiles are MVT. Elevation is Terrain-RGB as lossless WebP. Aerial AVIF quality is graded by zoom (q35 at z18 up to q80 at z15 and coarser).

## Performance and storage

[Measurements and methods](docs/field-performance.md) cover startup, scrolling, Topo rendering, route matching, elevation, offline downloads, GPX storage and recording. The runs use a OnePlus 6T, an Android emulator and a desktop browser. The [renderer log](toporender/PERFORMANCE.md) records the trade-offs in the vector drawing core.

For one 2.7 × 3.0 km Wellington area with all five layers, Android kept 25.24 MB of selected payload from 160.29 MB of intersecting archives. These figures depend on the area, layers and release. Run the [tile API](docs/tile-api.md) in this checkout to enable indexed range selection for large imagery windows.

## Status and limits

- These are development builds. This checkout includes no signing key. Bushline is not on Google Play or F-Droid yet; [stores.md](docs/stores.md) says what is ready and what is left.
- Walking, GPS accuracy, magnetic heading, battery endurance and screen-off recording still need an outdoor field trial. Carry an independent means of navigation.
- The LINZ and DOC network has gaps. Street legs can miss short footpaths. A mapped line says nothing about permission, flood levels, tide times, weather or safe crossings. DOC data and cached alerts can be out of date.
- Aerial coverage is 99.0% of the land. Elsewhere the photo basemap uses a 10 m satellite mosaic. Height data has gaps and different vertical datums. The profile reports its source and available coverage.
- Browser storage can be evicted. Export important tracks as GPX. Older Android builds cannot read all newer Library and recording formats. See [storage compatibility](docs/field-guide.md#storage-and-upgrades) before downgrading.
- There is no native iOS client.

## Build and run

You need JDK 21 and the Android SDK (platform 37, build-tools 36). App builds use Bushline's native AVIF decoder by default. First build its pinned MapLibre dependency on Linux x86_64 with Python 3, uv, Git, CMake 3.25+, Ninja and NDK 28.2.13676358; see the [native build recipe](tooling/maplibre/README.md). CI performs this step too. Dependencies and build outputs stay outside git.

The app reads its tile server from the Gradle property `bushline.apiOrigin`. Keep the real origin out of the repository. Either set `bushline.apiOrigin` in `~/.gradle/gradle.properties`, or keep it as `BUSHLINE_API_ORIGIN` in the ignored `.env` (see `.env.example`) and pass it with `-P`. Gradle does not read `.env` itself.

```sh
export JAVA_HOME=/path/to/jdk-21 ANDROID_HOME=$HOME/Android/Sdk
sdkmanager 'ndk;28.2.13676358'
uv run --no-project --with meson==1.10.2 python3 tooling/maplibre/build.py --jobs 4
tooling/topo/build.sh                     # the vector Topo library for arm64, see docs/vector-topo.md
set -a; . ./.env; set +a
./gradlew :androidApp:assembleDebug -Pbushline.apiOrigin="$BUSHLINE_API_ORIGIN"
./gradlew :shared:allTests :androidApp:testDebugUnitTest :androidApp:lintDebug   # tests and lint
```

Rerun the native recipe after changing its sources or pins, or after deleting `build/native-maven`; cached native objects make unchanged builds incremental. `-Pbushline.nativeAvif=false` selects upstream MapLibre for controlled comparisons without the native build step; its Android 13 decoder loses alpha on the tested phone.

The app is for arm64. An emulator on an x86_64 computer needs a system image that translates arm64 code, as Android 16's with Google APIs does: see [On an emulator](docs/vector-topo.md#on-an-emulator).

A fresh install needs an origin for national map data. Debug builds also accept `http://127.0.0.1:8088` for a local tile server (with `adb reverse tcp:8088 tcp:8088` on an emulator). The server is in `tileserver/`, but its tile store is not in the repository: you build one with the pipelines. See [tile-server.md](docs/tile-server.md).

For signed release and benchmark builds, see [release.md](docs/release.md). `-Pbushline.channel` picks GitHub, Google Play or F-Droid, see [stores.md](docs/stores.md).

## Documentation

- [Using Bushline](docs/field-guide.md) and [reproducing the measurements](docs/field-performance.md)
- [alidade-design.md](docs/alidade-design.md): the product model and design decisions
- [production-plan.md](docs/production-plan.md): workstreams and the progress log
- [nationwide-sources.md](docs/nationwide-sources.md) and [coverage-progress.md](docs/coverage-progress.md): data sources, licences and coverage
- [tile-api.md](docs/tile-api.md), [tile-server.md](docs/tile-server.md) and [coverage-pipeline.md](docs/coverage-pipeline.md): the server and the pipelines
- [offline-areas.md](docs/offline-areas.md), [elevation-profiles.md](docs/elevation-profiles.md), [gpx-import.md](docs/gpx-import.md), [library-ia.md](docs/library-ia.md) and [doc-guide.md](docs/doc-guide.md): the features
- [vector-topo.md](docs/vector-topo.md), [toporender/README.md](toporender/README.md) and [toporender/NETWORK.md](toporender/NETWORK.md): the Topo renderer, its packs and the walking network
- [av1-hardware-decoding.md](docs/av1-hardware-decoding.md): the AV1 hardware decoding study and its spike (not built into the app)
- [performance.md](docs/performance.md), [release.md](docs/release.md) and [stores.md](docs/stores.md): measurements, release builds and the app stores
- [older-phone-performance.md](docs/older-phone-performance.md): Android 13 optimization and controlled OnePlus measurements; [native AVIF recipe](tooling/maplibre/README.md)
- [imagery-lab.md](docs/imagery-lab.md): the benchmark of 94 AVIF/WebP encoding modes behind the imagery settings

## Licence

Bushline is free software under the [GNU General Public License, version 3](LICENSE). Map data and bundled fonts and libraries keep their own licences: see [Map data and licences](#map-data-and-licences), `androidApp/src/main/assets/notices/` and `web/public/licences/`.
