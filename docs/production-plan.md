# From prototype to production

Lead plan, started 2026-11-03. It records the workstreams, who owns which files, and the cross-workstream contracts. Each workstream keeps its measured results and review ledger in its own doc.

## Where the app stands (2026-11-03)

- The dev server's release `2026.11-nz7` holds national OSM vector, national Topo50 (z8–13), national 10 m satellite and aerial imagery for about 23% of NZ. The live map already streams these.
- Everything else still hangs off the bundled **Anchorage demo pack**. `InstalledPack` supplies the style's local vector/topo files, the DOC tracks and huts (23 tracks and one hut nationally), hut and track pages, route snapping, the starting camera and the Offline maps page ("1 on this device · 8.7 MB"). The bundled pack and imagery push the debug APK to about 100 MB.
- The Layers page describes aerial imagery as "6.5 km² around Anchorage" and the credit line names Tasman District Council nationally. Neither comes from the release metadata.
- There are visual faults:
  - The satellite base shows blocky dark-sea squares along coasts.
  - Topo50 sea and OSM water are different blues, which leaves seams where sheets end.
  - The aerial layer preview is blank at low zoom.
- CI on `main` has been red since 2026-11-01: `astral-sh/setup-uv@v10` does not exist.

## Workstreams, phase 1

| Workstream | Branch | Owns | Device |
| --- | --- | --- | --- |
| W1 DOC national data | `t3/doc-national` | DOC snapshot tooling, the tile API dataset extension (contract, server, client parsing and storage), `app/doc/DocRepository`, `shared/doc/*` | none (host tests, local server) |
| W2 Release-backed map | `t3/release-map` | `map/*`, `assets/style/*`, `tileapi/LayerSources.kt`, `shell/*`, the Layers, credits, track, hut and place pages, `PlanMath` | `Bushline_Test` |
| W3 Offline areas | `t3/offline-areas` | Offline maps page (`PacksPanel`, `PackRows` and their replacements), area selection, area download UX on `AreaStore`; retiring `pack/*` and the bundled fixture once W2 has merged | `Bushline_DevServer` |
| W4 Release readiness | `t3/release-build` | Gradle release build (R8, resource shrinking, signing from ignored local config), launcher icon and splash, CI, StrictMode, measured startup, frame, memory and APK-size baselines | its own AVD, only when needed |

The lead merges branches into `main` in order (W4, W1, W2, W3), resolves conflicts and pushes. Workstreams commit only on their own branch.

### Seam between W1 and W2

`nz.bushline.app.doc.DocSnapshot` and `AppGraph.doc: StateFlow<DocSnapshot?>` are the only DOC interface the map and pages may use. Until W1 lands, `AppGraph` bridges the bundled pack into it with `demo = true`. W1 replaces that bridge with the national snapshot. W2 moves every `pack.tracks` / `pack.huts` reader onto `graph.doc`.

### DOC dataset contract (W1)

- The national DOC tracks (3,264), huts (963) and campsites (328) as of 2026-11-03 total about 140,000 track vertices, or about 7 MB of raw GeoJSON. The whole set is downloaded once per release and kept offline. It is not tiled.
- Source: the public ArcGIS FeatureServers `DOC_Tracks_Open_Data`, `DOC_Huts_Open_Data` and `DOC_Campsites_Open_Data`, fetched into dated, pinned snapshots. Features are normalised to the schema `tooling/maps/doc.py` already writes, so `DocFeatures` parses fixture and national data alike.
- Licence: CC BY 4.0, as recorded in `nationwide-sources.md` (release gate: the item's old 3.0 badge).
- Transport: an additive tile API extension. A release can list datasets, each a verified JSON descriptor with content-addressed objects. Clients built before the extension must keep verifying releases that carry it.

## Progress log

- 2026-11-03: W1 merged (`eb801c9`).
  - The steward published `2026.11-nz8` with the DOC dataset (descriptor `293aa0d2…`), with aerial at about 30.5% of NZ.
- 2026-11-03: W3 merged (`bb9eba6`).
  - Retiring the demo pack waited for W2's merge; done on `t3/retire-pack` ([offline-areas.md](offline-areas.md#demo-pack-retirement-2026-11-03-branch-t3retire-pack-from-main-3a9c39f)).
  - Open follow-up for W3: area progress is shown twice while downloading.
- 2026-11-03: W2 merged (`3a9c39f`).
  - The style comes from the release alone, DOC data comes from `graph.doc` (with campsites), and text and credits come from metadata.
  - Visual fixes: sea colours, low-zoom place names.
  - Measured on the emulator: slim DOC copies cut map load from 1.35–1.71 s to 0.65–0.70 s, and native heap from +333 MB to +44 MB.
  - Open follow-up: later launches take 3.4–6.6 s to show stored DOC data, against about 1 s of parsing.
- 2026-11-03: W3 is retiring the demo pack on top of W2. W5 (GPX import) started.
- 2026-11-03: W4 merged (PR #1, `4dadc36`).
  - CI is green again.
  - Release build: R8, signing from local config, a `benchmark` build type, arm64-v8a and x86_64 only.
  - Also an icon and splash, open-source notices, and StrictMode in debug builds.
  - Pixel 9 Pro: cold start 276 ms. Map frame p99 8.5 ms on Topo50 and 16.7 ms on aerial. PSS 388 MB on Topo50 and 512 MB on aerial; memory is the next performance target. arm64 download 20.9 MB.
- 2026-11-03: W2 started `t3/offline-idle`, after W3 found the map never goes idle once a release is stored. It checks retries and battery offline, and recovery when the network returns.
- 2026-11-03: W3's demo-pack retirement merged (`a9410eb`).
  - The arm64 download is 7.3 MB, down from 20.9 MB. The release APK is 31.5 MB unsigned.
- 2026-11-03: started three workstreams:
  - W6: AV1 hardware decoding deep dive, on the user's Pixel.
  - W7: Library and navigation information architecture. User feedback: "Library" held only utilities and two licence pages, while saved items and layers were hard to find.
  - W8: elevation hillshade and profiles, on the `nz9` sample. National `nz10` is building.
- 2026-11-03: W5 merged (`41457b7`): GPX import.
  - Open with, share to, or pick a file, then preview and save. Tracks become Routes with imported legs. Waypoints become Places. Timed tracks keep their times and are never faked as Walks.
  - The parser is hardened: no DTDs, plus size and point limits.
  - Also fixes framing app-wide: frames now fit inside the sheet padding.
- 2026-11-04: W8 merged (`10f4363`): elevation.
  - Hillshade on OSM (on) and Topo50 (lighter), never on aerial. Offline areas can include an Elevation chip.
  - Terrain profiles for tracks, routes, walks, imports and following. Gaps stay gaps; NZVD2016 is shown only where the data is LiDAR-only, and "unverified" over the 8 m base.
  - Waiting on the national re-check in `nz10`.
- Open follow-ups, for a later polish and performance pass:
  - Online tiles barely reach the HTTP cache (696 KB after several profiles).
  - Plan-mode taps lag on the emulator.
  - CompassHub logs about 20 warnings a second.
  - PSS is 388–512 MB on the Pixel.
  - Stored DOC data takes 3.4–6.6 s to show on later launches.
  - The aerial edge-registration and memory proofs lost when the fixture went need replacing.
  - W6's AV1 hardware decoding: a build plan is pending its report.
- 2026-11-04: W2's offline-idle fix merged (`1717e40`).
  - A map at rest offline makes 8 interceptor calls in the first minute, then none.
  - Tiles reload about 2.4 s after the network returns.
- 2026-11-04: W7 merged (`c56a617`): Library is now Yours (routes, places, walks) plus Maps (your layers, offline), with About Bushline replacing two licence pages.
- 2026-11-04: started W9 (polish and performance: the open follow-ups above, plus three device tests failing since W8) and W10 (README and screenshots).
- 2026-11-04: W10 merged (`d1b5421`): production README with 8 real screenshots and a banner.
- 2026-11-04: W9 merged (`dd4c610`).
  - Three stale device tests fixed; the full suite passes (56).
  - Plan taps land in 17–144 ms instead of 312–567 ms, and fast taps are no longer lost.
  - Hut taps snap to a track within 75 m, and junctions now join track lines as well as vertices (510 more joins).
  - Stored DOC appears with the style. The route graph is released after planning (−31 MB).
  - The aerial proofs are restored from a 11 KB committed fixture.
- 2026-11-04: the steward's national elevation (`2026.11-nz10`) and its builder are on main (`030f349`).
- 2026-11-04: started W11 (first run, edge states and accessibility).
- 2026-11-03: elevation decided: layer `elevation`, z5–13 (about 7 m).
  - Sources: 1 m LiDAR read from its 4 m overview, over the national 8 m contour DEM, in LINZ's priority order.
  - Encoding: Mapbox Terrain-RGB as lossless WebP. Sea and no-data have alpha 0.
  - Metadata: a new optional `bushline.dem` field. Vertical datum is recorded per source, and only where verified.
  - The steward measures a four-cell sample before the full build.
- 2026-11-03: the user's Pixel 9 Pro (Android 17) is connected for real-device evidence.
  - Rules: never uninstall or clear the app; release-like builds use an `applicationIdSuffix`.

## Handoff (2026-11-04)

Done and merged: W1–W5 and W7–W10, plus W2's offline-idle fix. They cover:
- national DOC data;
- a map built from the release;
- offline areas;
- release build and CI;
- GPX import;
- the Library;
- elevation hillshade and profiles;
- polish and performance;
- the README.
Phase 2's elevation, GPX import and README items are complete.

Still running when the lead session paused:
- W11 (first run, edge states and accessibility) was merged at `e92ac41` after four review rounds. A live TalkBack pass on a phone is still open.
- W6 `slop/av1-hardware-decoding`: the AV1 hardware decoding report.
  - On the Pixel 9 Pro: a long-lived hardware MediaCodec decodes in 17 ms per tile (p50), against 155 ms for the platform AVIF path; app-owned dav1d takes 64 ms.
  - Merge its doc and spike, then turn its staged plan into a workstream.
- The data steward, long-lived:
  - all three aerial tiers plus the colour 2004–05 Kahurangi survey are published in `2026.11-nz15` (2026-11-10, 99.0% of NZ's land measured against aerial alpha). The remaining 2,715 km², mostly Fiordland and the Southern Alps, has no modern or colour aerial survey and falls back to the 10 m satellite layer;
  - `elevation` cell size measured and kept at z10. Smaller cells only help together with an app change that fetches a DEM area's low-zoom tiles by tile URL instead of the whole overview; see coverage-progress.md, "Elevation cell size";
  - the NZ Gazetteer `places` dataset is published in `2026.11-nz12` (45,646 features after a nine-round review; schema and rules in gazetteer.md);
  - elevation review finding #29 (alpha-0 no-data drew false hillshade cliffs) was confirmed on the emulator on 2026-11-10 and fixed in the app (`DemFillInterceptor`); its cost on a phone is still to be measured.

Next, in priority order:
1. App-owned AV1 decoding, following W6's plan, with hardware where available and dav1d otherwise. Needs phone runs.
2. Offline search over Gazetteer place names (`places`, published since `2026.11-nz12`) and DOC names.
3. Phone confirmation of W9's memory, startup and tile-cache numbers, and the AV1 map-flight test. Needs the user's Pixel.
4. Smaller elevation cells: an app change to fetch DEM overview tiles per area, then the steward's z12 re-cut (measured in coverage-progress.md).
5. Snapping to OSM paths through a server routing graph.
6. Production hosting and a Play release. These need the user's decisions on host, domain, signing and store listing.

## Update (2026-12-01)

The list above is superseded. Since the handoff:
- Topo is drawn from vector packs in the app and on the web ([vector-topo.md](vector-topo.md)), so item 1 now concerns aerial and satellite tiles only. W6's report and spike are merged ([av1-hardware-decoding.md](av1-hardware-decoding.md), with a note on what it predates); the app-owned MediaCodec decoder is not built.
- Item 5 was done another way: legs follow a walking network built from LINZ roads and tracks with DOC laid over ([NETWORK.md](../toporender/NETWORK.md)), not OSM.
- The DOC guide (descriptions, photos, walks, live alerts) and the website ([web/README.md](../web/README.md)) were added.
- Aerial reaches 99.0% of land. The live release is `2026.11-nz17`.

Still open from the list: place-name search in the app (item 2; the web has it), phone confirmation of W9's numbers and the TalkBack pass (item 3), smaller elevation cells (item 4), production hosting and a Play release (item 6).

The user's verdict on 2026-12-01 is that the app is not close to polished. They like the ruler and the bearing tape, and named three faults: the options at the bottom of the home sheet are ugly and not useful, information is badly presented and prioritised, and pages carry a lot of text nobody needs. A design pass on that comes before any release work.

## December 2026 update

The [field guide](field-guide.md) describes the implemented controls. Android now has offline NZ place names. Home keeps the compass, tape and scale, with labelled actions for planning, recording, measuring and the Library. Track and hut details lead with the information needed to plan a visit. GPX exchange, route editing, following, recording, terrain, personal layers and saved areas work on both platforms. Android and web each have a recovery path for interrupted downloads.

The [device and browser checks](field-performance.md) cover the new storage and rendering paths. An emulator TalkBack focus check is complete. Spoken feedback, a physical walk, sustained GPS and battery testing, production hosting and a signed Play release remain open. Earlier lists record their dates and may describe superseded behaviour.
