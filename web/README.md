# Bushline on the web

An MVP of the Bushline app for browsers, defaulting to the **vector Topo50**
basemap: LINZ's vector Topo50 data drawn live by toporender (`../toporender`),
matched to the printed sheets and sharp at any zoom.

What it does:

- **Four basemaps:** vector Topo (default), the scanned Topo50 sheets, OpenStreetMap and aerial photos.
  - Vector Topo falls back to the scanned sheets where its pack has no tiles, and when the map is zoomed out past the pack's coarsest overview level.
  - Hill shading is drawn as in the app.
- **DOC tracks, huts and campsites**, with their pages: facilities, details, nearby places, coordinates and notes.
  - The DOC guide (`docs/doc-guide.md`) adds DOC's own descriptions, photos and current alerts to hut and campsite pages, DOC walks to search and track pages, and a page for each walk. It downloads after DOC, off the main thread; photos load on demand.
- **Search** over DOC names, NZ Gazetteer place names (macrons folded) and pasted coordinates (lat/lon or NZTM).
- **The app's shell:**
  - the bezel (map bearing) with compass and layers islands
  - the bottom sheet with its ruler handle and three detents, which becomes a left column on wide screens
  - the credit line, built from the sources in view
  - locate

Not here yet: route planning, the Library, offline areas, recording, GPX, elevation profiles, your own layers.

## How it fits together

| Part | Path | What |
| --- | --- | --- |
| Map | `src/map/controller.ts`, `style.ts` | One MapLibre GL JS map. The style is the Android app's template (`androidApp/src/main/assets/style/alidade.json`), wired to the current tile release as `AlidadeStyle`/`LayerSources`/`ReliefStyle` do there. |
| Vector Topo | `src/map/topoLayer.ts`, `topo.worker.ts` | A MapLibre custom layer. `toporender/crates/topo-web` (WebAssembly, wgpu on WebGL2) draws the pack into its own canvas with MapLibre's camera in the same frame. Each NZTM tile is placed into Web Mercator by a second-order fit, under 0.05 px off. The layer composites that canvas between the scanned sheets and the overlays. Tiles stream by HTTP range request and are decoded and meshed in Web Workers. `topoBoot.ts` starts the renderer and pack headers downloading before the map exists; `packCache.ts` keeps every range fetched in the Cache API, so a return visit downloads none of them and can start offline. |
| Data | `src/lib/data.worker.ts` | Downloads, verifies (SHA-256, as `docs/tile-api.md` requires), inflates and indexes the `doc`, `doc-guide` (`src/lib/guideIndex.ts`) and `places` datasets off the main thread. Hands the map slim copies; answers searches and detail lookups. |
| Elevation | `src/map/symbols.ts` | `demfill://` rewrites no-data pixels to 0 m before MapLibre's hillshade sees them (tile API, "Elevation"). |
| UI | `src/ui/` | React, styled from the app's design tokens (`androidApp/.../theme/Theme.kt`): colours, type scale, radii, icons. |
| Edge | `worker/index.ts`, `wrangler.jsonc` | Cloudflare Worker with static assets. It proxies `/v1/*` (tile API) and `/topo/*` (vector packs) to the tile server, so the site uses one origin and the server needs no CORS. Immutable tile routes, and each byte range of a pack, are cached at the edge. |
| Return visits | `public/sw.js` | A service worker: the page and the mutable pointers (the release, the two packs) network first, the last good copy offline. Everything else goes around it. |

The vector pack is published on the tile server under `/topo/`.
- `current.json` names the current immutable `.tpk` file.
- The "data steward" pipeline (`toporender`) builds and publishes packs.
- On the development server, a static file server alongside the tile server handles `/topo/`; it is configured outside the repository.

## Develop

Needs Node 22+, pnpm, Rust with the `wasm32-unknown-unknown` target, and `wasm-bindgen-cli` matching the `wasm-bindgen` crate.

```sh
pnpm install
pnpm topo        # build the vector Topo renderer to src/topo/pkg (ignored)
pnpm dev         # http://127.0.0.1:8090, proxying /v1 and /topo to BUSHLINE_API_ORIGIN
pnpm check       # TypeScript
pnpm test        # unit tests (node --test): walk geometry, alert age, live alerts
node scripts/bench.mjs --url http://localhost:4173   # load and frame timings; see ../docs/web-performance.md
```

The dev server reads `BUSHLINE_API_ORIGIN` from the repository's ignored `.env`. `pnpm dev` and `pnpm build` copy the Android app's map glyphs into `public/glyphs` (ignored).

Add `?gpu=webgpu` to draw the vector Topo with WebGPU instead of WebGL2. In testing, Chrome dropped MapLibre's WebGL context when a WebGPU device started beside it, so WebGL2 is the default.

## Deploy

```sh
pnpm deploy
```

`scripts/deploy.sh` builds and runs `wrangler deploy`. It takes these from the environment or the ignored `.env`, never from the repository:
- the custom domain (`BUSHLINE_WEB_DOMAIN`)
- the tile server origin (`BUSHLINE_API_ORIGIN`, set as the Worker's `ORIGIN` variable)
- the Cloudflare account (`BUSHLINE_CF_ACCOUNT_ID`)

Pushes to `main` that touch the site, the renderer crates or the glyphs deploy automatically (`.github/workflows/deploy-web.yml`; it can also be run by hand). That workflow reads the same three values from repository secrets, plus `CLOUDFLARE_API_TOKEN`: a token made from Cloudflare's "Edit Cloudflare Workers" template.

## Licences

Map data is credited on the map and in About. The vector Topo packs carry glyph outlines of Nimbus Sans (URW++ Core 35, Version 2.00), used under the SIL Open Font License 1.1: About names it and links the licence (`public/licences/nimbus-sans-ofl.txt`). See "Type licence" in `toporender/README.md`.
