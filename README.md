# Bushline

An offline-first hiking map for Aotearoa New Zealand: LINZ Topo maps, aerial photos and DOC tracks and huts on a native Android app, served from Bushline's own server. A browser version covers the map, search and DOC pages ([web/README.md](web/README.md)).

![Bushline on OSM with hillshade, Topo50 and aerial photos](docs/screenshots/banner.webp)

| | | | |
| :-: | :-: | :-: | :-: |
| ![Topo50 with a planned route](docs/screenshots/01-topo50-route.webp) | ![Aerial photos with a planned route](docs/screenshots/02-aerial-route.webp) | ![OSM with hillshade around Aoraki](docs/screenshots/03-osm-hillshade.webp) | ![Elevation profile with its marker on the map](docs/screenshots/04-elevation-profile.webp) |
| A route to Mueller Hut on Topo50 | Anchorage to Bark Bay on aerial photos | OSM with hillshade, Aoraki/Mount Cook | Scrubbing the elevation profile |
| ![The Library](docs/screenshots/05-library.webp) | ![Choosing an offline area](docs/screenshots/06-offline-area.webp) | ![A DOC hut page](docs/screenshots/07-hut.webp) | ![Map layers](docs/screenshots/08-layers.webp) |
| The Library | Choosing an offline area | A DOC hut page | Layers, previewed from the current view |

Screenshots taken 2026-11-04 on the Android 16 emulator (Pixel 6a profile), with a benchmark build (release code) streaming from the dev server: release `2026.11-nz9`, and `2026.11-nz10` for shots 3 to 6 and 8, taken after national elevation arrived. Where they show Topo, it is the raster Topo50 the app drew then; it now draws vector Topo. The routes, places and offline area were made in the app by tapping, as a user would; routes then followed DOC tracks only, and DOC pages had no photos or alerts. No position is shown. The heading is the emulator's fixed sensor value, and the status bar is Android's demo mode.

## What it does today

- **Three basemaps:** LINZ Topo, OpenStreetMap vector, and aerial photos over a national 10 m satellite base. Topo is drawn on the phone from LINZ vector data in the style of the printed maps: NZ Topo50 zoomed in, NZ Topo250 zoomed out. The OSM and aerial previews on the Layers page are rendered from the current view; Topo's is a fixed sample, since the snapshot renderer cannot draw it. Hillshade is for OSM only: Topo prints LINZ's own relief shading, and photos have their own light and shade.
- **DOC tracks, huts and campsites, nationally:** 3,257 tracks, 953 huts and 327 campsites from the 2026-11-03 snapshot. They are downloaded once per release and kept offline. Hut and campsite pages give facilities, NZTM and lat/lon. Track pages give length, category and a profile. Every page states the DOC snapshot date.
- **The DOC guide:** DOC's own descriptions, key details and reusable photos for huts, campsites and 1,466 walks (2026-11-26 snapshot), each walk with its line on the map. DOC's current alerts show on the pages they apply to and are refreshed daily, outside releases; each alert shows its age ([doc-guide.md](docs/doc-guide.md)).
- **Plan a route by tapping.** A leg follows the walking network: every road and track LINZ maps, with DOC's names, categories and closures laid over ([NETWORK.md](toporender/NETWORK.md)). Where there is nothing to follow it is a straight dashed line, so it can't be mistaken for a path. Tapping the ruler on the sheet's edge measures a distance.
- **Elevation profiles** for routes, tracks, walks and imports. Scrubbing the chart moves a marker along the line on the map. Gaps stay gaps, and the height datum is stated, never assumed.
- **The Library** holds what you make: Routes, Places and Walks, plus Your layers and Offline maps. Lists can be searched and sorted, and items renamed, shared or deleted with undo.
- **Offline areas:** frame an area on the map and pick layers, each showing its exact size. Downloads run in the background and can be paused and resumed. Updates show their exact transfer size.
- **GPX in and out:** open or share a GPX file into Bushline to preview and save it. Routes and walks export as GPX.
- **Record a walk**, on its own or while following a route or DOC track. Recording runs as a location foreground service, and lost positions stay as gaps.
- **Instruments:** a compass heading tape (map bearing against true north, the phone's heading corrected for magnetic declination), a baseplate scale ruler, and a Position page with grid reference, accuracy and satellites.
- **Your own layers:** an XYZ tile URL, or a photo of a map pinned by its four corners.
- **Credits come from the data:** the line under the map names the sources on screen, and About lists every source and every open-source licence.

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
| Place names | NZ Gazetteer: 45,646 features. Searched on the web; the app does not use it yet | National | CC BY 4.0, Toitū Te Whenua LINZ |

Bushline never bulk-downloads from public OSM tile servers.

## How it is built

| Part | Path | What |
| --- | --- | --- |
| Android app | `androidApp/` | Kotlin, Jetpack Compose and MapLibre Native 13.7.1. minSdk 33 (Android 13), target 37. One map with a bottom sheet of pages; no tabs, no WebView. Topo is a MapLibre custom layer drawn by the native `toporender` renderer inside MapLibre's own frame. |
| Shared module | `shared/` | Kotlin Multiplatform (JVM and Android targets; iOS not yet). Tile API client, offline area planning and downloads, DOC data, route planning, GPX, elevation sampling, tracking and recording. |
| Tile server | `tileserver/` | Rust (Axum), serving PMTiles v3 archives under [tile API v1](docs/tile-api.md): immutable releases with content-addressed objects. Ships as a Docker image. |
| Topo renderer | `toporender/` | Rust. Builds Topo packs from LINZ vector data and draws them on the GPU, for the app and the web. A pack is one immutable file: about 1.5 GB for national Topo50 and 97 MB for Topo250. The app reads it a tile at a time by range request and keeps the tiles it has read on disk. |
| Web app | `web/` | An MVP of the app for browsers (React, MapLibre GL JS), defaulting to the vector Topo50 drawn by `toporender/` in WebAssembly. Served by a Cloudflare Worker that proxies the tile API. See [web/README.md](web/README.md). |
| Data pipelines | `tooling/` | Python builders for aerial and satellite AVIF cells, the lossless Terrain-RGB elevation layer, and DOC snapshots, with inputs pinned in lock files. |

Vector tiles are MVT. Elevation is Terrain-RGB as lossless WebP. Aerial AVIF quality is graded by zoom (q35 at z18 up to q80 at z15 and coarser).

**Measured** on a Pixel 9 Pro with the benchmark build, on 2026-11-03 ([performance.md](docs/performance.md)). This was before GPX import, hillshade, the Library and vector Topo merged, so treat it as a baseline; "Topo50" here is the raster Topo50 the app drew then:
- cold start to first frame 276 ms (median); stored DOC data then takes 3.4–6.6 s to appear, an open follow-up;
- panning and zooming near 120 Hz: map frame p99 8.5 ms on Topo50 and 16.7 ms (two vsyncs) on aerial;
- memory (PSS) 388 MB on Topo50 and 512 MB on aerial.

Also before those merges, but after the bundled demo pack was removed, bundletool estimated a 7.3 MB download for an arm64 phone ([production-plan.md](docs/production-plan.md)). Battery use has not been measured yet.

Later rounds, each with its own method and figures: [vector-topo.md](docs/vector-topo.md) (Topo drawing on a OnePlus 6T), [app-performance.md](docs/app-performance.md), [tile-server-performance.md](docs/tile-server-performance.md) and [web-performance.md](docs/web-performance.md).

## Status and limits

- **Not released.** There is no Play Store release, and no Play upload key has been chosen. Builds and the website point at a development tile server; there is no production server.
- **Not field-tested.** Following, recording and the compass have not been tested on a real walk. GNSS accuracy, compass calibration, screen-off recording and battery use are still to be measured on phones. Don't rely on Bushline as your only means of navigation.
- **Routes don't know about tides, river levels or weather.** A leg avoids tracks DOC had closed when its data was taken, and says so when it uses one. Alerts show on DOC pages, not on a route. Check DOC before you go.
- **Aerial photos cover 99.0% of the land.** Elsewhere you see the 10 m satellite base.
- **National elevation is new.** Its device re-check (coasts, cell joins and the datum split) is still pending.
- **The walking network has gaps.** LINZ maps no town footpaths under 100 m, steps or most park paths, so city legs follow streets. Nothing says whether a farm or forestry track is open to the public, and unbridged river crossings are not marked.
- **Search** in the app covers DOC names, your own things and pasted coordinates. Place names from the NZ Gazetteer are searched on the web only.
- **Offline areas are rectangles.** There is no Wi-Fi-only option yet.
- **Android first.** The web version has no route planning, Library, offline areas, recording, GPX or profiles. There is no iOS app.

## Build and run

You need JDK 21 and the Android SDK (platform 37, build-tools 36). App builds use Bushline's native AVIF decoder by default. First build its pinned MapLibre dependency on Linux x86_64 with Python 3, uv, Git, CMake 3.25+, Ninja, NASM and NDK 28.2.13676358; see the [native build recipe](tooling/maplibre/README.md). CI performs this step too. Dependencies and build outputs stay outside git.

The app reads its tile server from the Gradle property `bushline.apiOrigin`. Keep the real origin out of the repository. Either set `bushline.apiOrigin` in `~/.gradle/gradle.properties`, or keep it as `BUSHLINE_API_ORIGIN` in the ignored `.env` (see `.env.example`) and pass it with `-P`. Gradle does not read `.env` itself.

```sh
export JAVA_HOME=/path/to/jdk-21 ANDROID_HOME=$HOME/Android/Sdk
sdkmanager 'ndk;28.2.13676358'
uv run --no-project --with meson==1.10.2 python3 tooling/maplibre/build.py --jobs 4
rustup target add aarch64-linux-android x86_64-linux-android
tooling/topo/build.sh                     # the vector Topo renderer, see docs/vector-topo.md
set -a; . ./.env; set +a
./gradlew :androidApp:assembleDebug -Pbushline.apiOrigin="$BUSHLINE_API_ORIGIN"
./gradlew :shared:allTests :androidApp:testDebugUnitTest :androidApp:lintDebug   # tests and lint
```

Rerun the native recipe after changing its sources or pins, or after deleting `build/native-maven`; cached native objects make unchanged builds incremental. `-Pbushline.nativeAvif=false` selects upstream MapLibre for controlled comparisons without the native build step; its Android 13 decoder loses alpha on the tested phone.

Without an origin, the app builds but shows no map. Debug builds also accept `http://127.0.0.1:8088` for a local tile server (with `adb reverse tcp:8088 tcp:8088` on an emulator). The server is in `tileserver/`, but its tile store is not in the repository: you build one with the pipelines. See [tile-server.md](docs/tile-server.md).

For signed release and benchmark builds, see [release.md](docs/release.md).

## Documentation

- [alidade-design.md](docs/alidade-design.md): the product model and design decisions
- [production-plan.md](docs/production-plan.md): workstreams and the progress log
- [nationwide-sources.md](docs/nationwide-sources.md) and [coverage-progress.md](docs/coverage-progress.md): data sources, licences and coverage
- [tile-api.md](docs/tile-api.md), [tile-server.md](docs/tile-server.md) and [coverage-pipeline.md](docs/coverage-pipeline.md): the server and the pipelines
- [offline-areas.md](docs/offline-areas.md), [elevation-profiles.md](docs/elevation-profiles.md), [gpx-import.md](docs/gpx-import.md), [library-ia.md](docs/library-ia.md) and [doc-guide.md](docs/doc-guide.md): the features
- [vector-topo.md](docs/vector-topo.md), [toporender/README.md](toporender/README.md) and [toporender/NETWORK.md](toporender/NETWORK.md): the Topo renderer, its packs and the walking network
- [av1-hardware-decoding.md](docs/av1-hardware-decoding.md): the AV1 hardware decoding study and its spike (not built into the app)
- [performance.md](docs/performance.md) and [release.md](docs/release.md): measurements and release builds
- [older-phone-performance.md](docs/older-phone-performance.md): Android 13 optimization and controlled OnePlus measurements; [native AVIF recipe](tooling/maplibre/README.md)
- [imagery-explorer.md](docs/imagery-explorer.md): the temporary comparison of 94 AVIF/WebP encoding modes behind the imagery settings
