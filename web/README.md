# Bushline on the web

Bushline is an installable New Zealand hiking map. It opens on LINZ vector Topo50 and Topo250. Use the bearing tape, ruler and panel to explore, plan, measure, save an offline map and follow a walk. The same panel moves to the side on wide screens. **Map layers → Map key** explains bearings, scale, routes and DOC symbols.

![Desktop route planner showing a route on tracks and roads near Taupō](../docs/screenshots/field/web-plan.webp)

- **Find a place.** Search the NZ Gazetteer, DOC and your own Library. Names work with or without macrons. Paste a latitude and longitude, NZTM reference or supported map link. Share a view or a specific DOC page.
- **Plan and measure.** New legs follow mapped paths and roads. Add points with search, switch individual legs to straight lines, move points, reverse or close a loop. Measure starts with straight lines. Close a simple outline to see its area or use it for an offline map. Review slope and climb on the interactive elevation profile.
- **Keep a trip.** Save a route, place, GPX import or walk locally. Add a map image with adjustable corners or an HTTPS XYZ layer. Follow in either direction, trim a continuous section and see the next stop. Recording needs a visible page and location permission. Pauses and interruptions leave gaps.
- **Go offline.** In **Library → Offline maps**, save the current view, draw up to 64 corners or start from a trip. Check the transfer estimate and choose terrain, streets, satellite or aerial imagery where available. Offline routing uses one shared NZ download. Check and repair an area before leaving coverage. Maps share tiles. Removing one keeps tiles that another still needs.
- **Keep control of your data.** The Library belongs to this browser profile and site. Use **Request persistent storage** in Offline maps if available. Clearing site data removes local copies. Choose **Library → Export GPX files** to save a ZIP of selected groups. Unzip it and use **Import GPX** to preview up to 20 files at a time. Using the browser’s install command alone does not download a map.

<img src="../docs/screenshots/field/web-loop.webp" width="270" alt="On a phone, Measure shows the perimeter, bearing and area of a closed outline over Taupō">

See the [field guide](../docs/field-guide.md) for map limits, controls and recovery. The [measurements](../docs/field-performance.md) include the browser renderer, offline transfers and reference data.

## How it fits together

| Component | Code | Responsibility |
| --- | --- | --- |
| Map | `src/map/controller.ts`, `style.ts`, `tripLayers.ts` | One MapLibre GL JS map. The base style comes from Android’s `alidade.json`. The app draws personal trip layers separately. |
| Vector Topo | `src/map/topoLayer.ts`, `topoAhead.ts`, `topo.worker.ts`, `topoCrew.ts`, `topoLead.ts`, `packIndex.ts` | A custom layer draws the NZTM packs with WebAssembly and WebGL2. Workers fetch and prepare the visible ranges. `index.html` starts them before the app’s code has come. A reduced-detail notice distinguishes a cached overview from the requested sheet. OSM supplies a country view and can fill gaps. Scanned sheets are a separate online choice. |
| Search and DOC | `src/lib/data.worker.ts`, `docTiles.ts`, `guideIndex.ts` | Verify and index each dataset independently. Serve local vector tiles for the overlays, answer queries and resolve detail pages. Late data can appear without moving already browsed results. |
| Trips | `src/planner/`, `src/recording/`, `src/custom/` | Local routing in a worker over the walking network that the Android app uses too, GPX import and export, route editing, elevation, progress, personal layers and a recoverable IndexedDB walk journal. |
| Elevation | `src/map/dem.worker.ts`, `src/planner/terrain.ts` | Keep the original validity mask for profiles and suppress no-data artefacts in the hillshade. |
| Offline | `src/offline/`, `src/map/localTiles.ts`, `public/sw.js` | Verify the app inventory, data and pack ranges. Read selected PMTiles payloads through installed receipts. Check hashes off the main thread. The service worker prefers live pointers with a bounded wait for a saved copy, including on a stalled connection. |
| Interface | `src/ui/`, `src/state/` | React, browser history and gestures, keyboard controls, compact and wide panels. |
| Edge | `worker/index.ts`, `wrangler.jsonc` | A Cloudflare Worker serves built assets and proxies `/v1/` and `/topo/`. It can cache exact unconditional pack ranges and successful immutable responses. Conditional PMTiles ranges use the original validators. |

The [tile API](../docs/tile-api.md) and the pack files must be accessible under the same site. The pack pointers `current.json`, `topo250.json` and `network.json` under `/topo/` identify immutable files. See [the renderer](../toporender/README.md) and [walking network](../toporender/NETWORK.md) for how they are built. The origin and the national data live outside this checkout.

## Develop

Use Node 24, pnpm, and Clang and `wasm-ld` of LLVM 18 or newer, the linker no older than the compiler. The deployed site is built with Ubuntu 26.04’s packages `clang-22` and `lld-22`. `pnpm topo` fetches the pinned Blood compiler unless the same version is on the path. Run these commands here in `web/`.

```sh
pnpm install --frozen-lockfile
pnpm topo         # build the WebAssembly modules: the map, routing and the zstd decoder
pnpm check        # type-check the browser and the edge worker
pnpm test         # local tests, optional national network replay below
pnpm build        # production site and the verified offline inventory
pnpm dev          # development site on 127.0.0.1:8090
```

The dev server reads `BUSHLINE_API_ORIGIN` from the repository’s ignored `.env`. Both builds copy Android’s map glyphs into the ignored `public/glyphs/` and generate a text file of library and font notices from the installed packages. Set `BUSHLINE_SOURCEMAPS=1 pnpm build` to include JavaScript source maps when profiling locally. Use an HTTPS production build or a loopback test origin for the service worker and offline storage. The Vite dev server lacks the release inventory.

The modules are written in Blood: the map in `../toporender/blood/web`, routing in `../toporender/blood/net/web` and the decoder in `../toporender/blood/web/unpack`.

### Browsers

The build target is ES2022. The tile workers are module workers. The renderer needs WebGL2 and WebAssembly SIMD. A browser without SIMD, such as Chrome on a processor without SSE4.1, shows OpenStreetMap and says that it cannot draw Topo. When the renderer’s file cannot be fetched or read, the page shows OpenStreetMap with a button to try again.

### Integration tests

The browser suites use Playwright Core and a built site. They serve local fixtures, including the actual national packs. Set `BUSHLINE_MAP_DATA` to a directory containing `tiles/` and `topo-packs/`. It defaults to `~/.local/share/bushline`. Set `CHROME_BIN` to a Chromium executable when using a system browser. The optional `BUSHLINE_VULKAN=1` selects a hardware Vulkan run. Use the map tooling environment for real DEM samples.

```sh
export BUSHLINE_MAP_DATA="${BUSHLINE_MAP_DATA:-$HOME/.local/share/bushline}"
export BUSHLINE_NETWORK=/path/to/national.tnk
export BUSHLINE_TEST_PYTHON="$PWD/../tooling/maps/.venv/bin/python"
export BUSHLINE_TILES="$BUSHLINE_MAP_DATA/tiles"  # when using a custom root
pnpm test
pnpm test:coverage
pnpm test:map-tiles
pnpm test:terrain ../build/reference-fixture/assets/national-dem
for suite in trips layers draw country reference history recovery start basemaps offline datasets
do
  pnpm "test:$suite" || exit 1
done
```

To check Android’s saved tiles against the same release, run `pnpm test:map-tiles receipt.json record.json` with a paired receipt and area record. Use a small selection with complete street, satellite or aerial tile windows. Set `BUSHLINE_TEST_ORIGIN` to a local tile server to check its address pages as well. With no arguments the test uses a fixed Wellington view.

The UI suites cover both desktop and phone sizes. They test `dist`, or the built site that `BUSHLINE_TEST_DIST` names. `test:offline` removes the HTTP cache and starts in a fresh tab without network access. `test:basemaps` also checks overlapping saves, repair, deletion and offline attribution. `test:datasets` checks that DOC’s data arrives as zstd or gzip and that what a visitor has is not fetched again. Set `BUSHLINE_TEST_EARLIER` to an earlier built site to make the first offline map with that. The [fixture recipes](../docs/field-performance.md#reproducing-the-checks) describe the DEM, DOC and server checks. For measurements use `pnpm bench:topo`, `pnpm bench:doc` or `pnpm bench:search`. The [earlier web performance log](../docs/web-performance.md) describes the load harness.

## Deploy

```sh
pnpm deploy
```

`scripts/deploy.sh` builds, fills the download page (`download.html`) with the newest GitHub release and runs `wrangler deploy`. It takes these from the environment or the ignored `.env`, never from the repository:
- the custom domain (`BUSHLINE_WEB_DOMAIN`)
- the tile server origin (`BUSHLINE_API_ORIGIN`, set as the Worker's `ORIGIN` variable)
- the Cloudflare account (`BUSHLINE_CF_ACCOUNT_ID`)

Pushes to `main` that touch the site, the renderer, the Blood pin or the glyphs deploy automatically, and so does publishing, changing or withdrawing a GitHub release (`.github/workflows/deploy-web.yml`; it can also be run by hand). That workflow reads the same three values from repository secrets, plus `CLOUDFLARE_API_TOKEN`: a token made from Cloudflare's "Edit Cloudflare Workers" template.

### Going back

- **To a version still on Cloudflare**, here in `web/`: `pnpm exec wrangler versions list` shows the last ten, and `pnpm exec wrangler rollback VERSION_ID` serves one of them again at once. Set `CLOUDFLARE_ACCOUNT_ID` for them if the login has several accounts.
- **To an earlier commit:** check it out and run `pnpm install --frozen-lockfile` and `pnpm deploy` there. `c307eef` is the last commit that can also build the site with the earlier renderer, which was written in Rust. Its README says how.

Either lasts until the next deploy from `main`, so revert the cause there too. Maps saved for offline use work through the change: a saved copy of the site keeps its own renderer until the map is saved again.

## Licences

Map data is credited in the map view and in About. Vector packs contain Nimbus Sans outlines from URW++ Core 35 under the [SIL Open Font License](public/licences/nimbus-sans-ofl.txt). The GPX worker uses [saxes](public/licences/saxes.txt) and [xmlchars](public/licences/xmlchars.txt).
