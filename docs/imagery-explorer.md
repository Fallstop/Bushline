# Imagery explorer (viewer) handoff

Static, map-led viewer for the [imagery benchmark](imagery-lab.md), built to the [shared contract](imagery-explorer-contract.md). It shows real encoded AVIF/WebP tiles and lossless PNG references at ground scale, alongside their measurements and labelled base-only estimates. Design plan, self-critique and screenshot findings: [`experiments/imagery-explorer/DESIGN.md`](../experiments/imagery-explorer/DESIGN.md).

## What it does

- **Two sides, one ground camera.** A and B can each show any of the 94 modes or the original PNG reference. They are shown as a **wipe** (draggable or keyboard slider) or a **split** with synchronised pan and zoom. Tiles are placed by ground footprint (`tileSize × resolutionM`), so changing pixel spacing or tile size never moves or rescales the ground.
- **Titling strips** (one per side) show the mode and its *measured* size, tile count, encode and decode task sums, and the current device-pixel magnification. They also show live `loading n`, `n failed` and `n wrong format` counts. Activating a strip opens that side's picker: codec, quality (labelled with its own codec scale), pixel spacing, tile size and encoder probe. Each choice shows its measured size for the current scene. Switching codec picks the quality closest in measured size, never the same quality number.
- **Inspection:** `1:1` sets one native pixel per device pixel. **Exact px** switches to nearest-neighbour. **Grid** draws each side's tile boundaries with tile indices. **Jump** centres the benchmark's hotspots at 2× native.
- **Ledger** (Chart / Table / Method):
  - **Chart:** size vs RMSE, encode task sum, decode task sum or batch wall, filtered by pixel spacing and tile size.
  - **Scale-up:** park and illustrative-NZ estimates for A and B.
  - **Table:** all 94 modes, sortable, including EST columns.
  - **Method:** hardware, runtime, whole-run timings, methodology, assumptions, limitations, sources and data notices, plus optional browser decode timing.
- **Honesty rules in the UI:**
  - Estimates carry `EST`, `~` and the data's `baseOnly` scope, plus the observed min–max scene range. That range is labelled "scene variability, not a confidence interval".
  - `processingSeconds` is labelled as measured four-worker wall throughput, including decode, verification, hashing and checkpoints. `encodeTaskSeconds` is labelled as a task sum, not parallel time.
  - NZ is "Illustrative NZ scenario", described as same-sample 268,000 km² scaling, not a representative prediction.
  - Coastal transparency is explained as park-mask exclusion, not missing imagery.
  - RMSE notes say it is same-resolution and excludes pixel-spacing loss.
  - Browser decode timing is tagged `THIS DEVICE`, is not comparable with the benchmark machine, and is never stored or put in the URL.
  - A null measurement shows `—` and sorts last. Nothing is fabricated.
- **Loading:** only tiles intersecting each side's visible clip are fetched, plus a one-tile margin queued after visible tiles. Requests go through a 6-request priority queue (nearest centre first). Tiles that leave view are aborted, and encoded blobs sit in an LRU (96 MB / 600 entries). The tile's container is sniffed: a response whose bytes are not the mode's codec is refused and counted as "wrong format", so a PNG can never stand in for AVIF/WebP. The full benchmark is never preloaded.
- **Failure states:** missing `benchmark.json`, network error, invalid JSON, wrong `schemaVersion` and field-level schema errors each produce a specific message. Tile URL templates must be relative paths inside the bundle. A failed tile is red-hatched with its HTTP error and counted in the strip.
- **URL state:** scene, both modes, layout, wipe, centre, zoom, grid, exact pixels, ledger tab, sort and chart filters are kept in the URL. Unknown ids fall back to defaults.
- **Access:**
  - Keyboard: arrows pan, `+`/`-` zoom, `0` fits, `1` sets native, `G` grid, `X` exact px, `W` wipe/split, `[`/`]` move the wipe, Esc closes. The wipe is a `role=slider`; ledger tabs use arrow keys.
  - Touch: drag, pinch and double-tap.
  - Visible focus rings and 44 px minimum targets. The chart's points are a dense diagram; the table is the accessible equivalent.
  - Reduced motion removes the fly-to and ping animation.
  - Attribution is always visible over the imagery.
- **Layout:** desktop puts A/B strips across the top and the control bar at the bottom; the ledger is a right column. Phone (portrait, tested at 360 × 780) puts A on top and B above the bar. Split stacks and the wipe turns horizontal. The ledger becomes a bottom sheet.

Stack: Vite 8 + TypeScript 7, no runtime framework. Fonts are self-hosted B612 and B612 Mono (OFL) latin subsets. Every source file is under 400 lines.

## Commands

```sh
cd experiments/imagery-explorer
pnpm install
pnpm build          # tsc + vite build + copy/verify data/imagery-lab/public into dist/bench
pnpm test           # uv-run pytest + Playwright (Chromium headless) against dist and the real bundle
pnpm dev            # dev server (needs dist/bench copied or served separately)
uv run --with playwright python tests/shots.py .shots   # desktop 1440×900 and phone 360×780 screenshots
```

`scripts/bundle-data.mjs` copies **only** `benchmark.json` and `assets/**` (json/png/avif/webp). It refuses symlinks, hidden files and other types. It checks every image against `assets/inventory.json` (bytes and SHA-256) and requires every inventory entry to be present. It fails if any dist text file contains a local path (`/home/`, `/Users/`, `file://`, `/tmp/`, `work/`, `provenance/raw`). Finally it verifies fewer than 20,000 files and each below 25 MiB. `BENCH_SRC` overrides the source; `--allow-missing` builds the honest "no benchmark data" state.

Tests fall back to the cached `chromium_headless_shell-1223` when the uv-resolved Playwright's own browser revision is not installed, so they run offline.

## Verified on the actual data (1 November 2026)

- Build used the frozen bundle: `benchmark.json` SHA-256 `649b5006674a3a95629e86390a0be2c34bd04ba105fad671f8de0d32f3a0d62d` (processing wall 145.63 s). 14,397 images matched the inventory. **dist: 14,411 files, 175,933,129 bytes; largest file `bench/assets/inventory.json`, 2,731,560 bytes.** Wrangler counts 14,704 entries, which includes 293 directories.
- `pnpm test`: **32 passed** (`tests/test_imagery.py`, `test_interaction.py`, `test_states.py`), with zero unexpected console errors or warnings in any test. They cover:
  - real AVIF/WebP/PNG requests, sniffed formats and natural sizes;
  - visible-only fetching, and wanted-set replacement on mode change;
  - DOM registration across 0.25/0.5 m and 256–2048 px;
  - **pixel registration**: split view of the original against AVIF q75/256, WebP q90 0.5 m/2048 and the AVIF 4:4:4 probe, with zero best shift;
  - grid cell size equal to ground footprint × zoom;
  - exact pixels;
  - mouse drag, wheel zoom anchored to the cursor, and the split shared camera;
  - keyboard and focus, wipe drag;
  - CDP touch pan and pinch with the stacked layout;
  - 44 px targets at desktop and 360 px, including popovers and the picker;
  - resize;
  - URL round-trip in a fresh context, and stale-URL fallback;
  - codec switch by closest size, and probes;
  - table sort and assignment, chart points and assignment;
  - estimate labels and values against JSON;
  - 404, invalid and schema-error states, unsafe templates and null measurements;
  - failed and substituted tiles;
  - browser decode labelling and output;
  - hotspot jump under reduced motion;
  - dist sanitisation and limits.
- Screenshots (`.shots/`, desktop 1440 × 900 and phone 360 × 780 @2×): fit, hut wipe vs original, forest split at mixed resolution with grid, coast grid with a single 2048 px 0.5 m tile, chart, table, method, pickers and the phone View menu. Console was clean in both runs.
- `wrangler deploy --dry-run --config experiments/imagery-explorer/wrangler.jsonc` (Wrangler 4.156.0) read the assets directory, found no bindings and exited. **Nothing was deployed.**

## Publication (parent)

Pre-publication review corrections: truncated image bodies now become shared tile failures after a browser decode error, with blob resources released and both sides updated. Ledger arrow navigation retains focus on the newly selected tab through rendering. Four regression cases first failed on the prior build; the corrected build passes all 36 browser tests. The rebuilt dist contains 14,411 files / 175,933,496 bytes, with the same frozen benchmark and unchanged image hashes. See [review ledger](imagery-explorer-review.md).

`experiments/imagery-explorer/wrangler.jsonc` describes an assets-only Worker: `bushline-imagery-lab-20261101`, account from `CLOUDFLARE_ACCOUNT_ID`, `workers_dev: true`, `preview_urls: false`, `not_found_handling: none`. It has no script, routes, DNS, R2 or KV. `public/_headers` adds `nosniff`, `no-referrer` and a self-only CSP. It also sets short caching for `bench/` and immutable caching for hashed `app/` assets. To publish after review:

```sh
cd experiments/imagery-explorer && pnpm build && pnpm test
pnpm dlx wrangler@4.156.0 deploy --config wrangler.jsonc
```

## Public deployment — 1 November 2026

Live: https://bushline-imagery-lab-20261101.fallstop.workers.dev/

Worker version: `f5a78115-3dbb-4cc7-b822-a7f628f7b8eb`. Published to the selected Jasper M-W account as an assets-only Worker; no DNS, R2 or KV changes. Wrangler uploaded 9,342 distinct files and reused 5,068 deduplicated assets. The deployment includes the reviewed corrections above.

Public verification passed with the deployed CSP and cache headers: exact HTML and frozen benchmark bytes, nine image SHA-256/size/MIME checks spanning all three scenes and all three formats, and Chromium interactions at 1440×900 and 360×780. Both layouts loaded original/AVIF imagery, changed codec and quality, moved ledger focus with arrow keys, listed 94 modes, assigned a 0.5 m mode from the table, switched to split view and visited forest/coast scenes. No console warnings/errors or failed images. Screenshots and machine-readable evidence are in ignored `.shots/public/`.

Reproduce the bounded public check:

```sh
cd experiments/imagery-explorer
uv run --with playwright python tests/public_smoke.py https://bushline-imagery-lab-20261101.fallstop.workers.dev
```

The HTTP checker identifies itself as `Bushline-Public-Verification/1.0`: Cloudflare rejects Python's default urllib user agent with error 1010. Browser checks use the existing Chromium configuration and the deployed CSP without disabling it.

## Limits and follow-ups

- Rendering uses DOM `<img>` tiles decoded by the browser; it is not the native Android renderer. Browser decode timing is device-specific by design.
- Chart points are mouse/touch targets below 44 px (a dense diagram); keyboard users select modes in the table.
- At fit zoom, a 256 px mode legitimately requests every tile of its scene, because they are all visible. The cache bound still applies.
- Not tested: Safari/Firefox, real phones, and slow networks (headless Chromium on localhost only).
