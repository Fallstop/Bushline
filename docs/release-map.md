# Release-backed map (W2)

These are the original November integration notes. For current pack selection, recovery, local datasets and saved areas see the [field guide](field-guide.md), [tile API](tile-api.md) and [measurements](field-performance.md).

Workstream W2 of [production-plan.md](production-plan.md), 2026-11-03. The map, shell and pages now draw only from the verified tile release (`graph.tiles.release`) and the DOC snapshot (`graph.doc`). The shell no longer threads `PackState` through the sheet, and the bundled `ImageryRepository` imagery is no longer drawn or described. The only remaining pack readers are W3's Offline maps page and W1's demo bridge in `AppGraph`.

## What the map is built from

- **Style.** `AlidadeStyle.build` reads `assets/style/alidade.json`. `LayerSources.wireStyle` then binds the release's layers to the style sources: `osm` → `vector` (Protomaps 4.15.2 only), `topo50` → `topo`, `aerial` → `imagery` (plus `imagery-fallback`, one zoom lower), `satellite` → `satellite`. Every layer whose source the release does not serve is dropped. A partial release draws what it has, and no release gives a style with paper, DOC data and the user's overlays only.
- **Network guard.** After building, the style may reference only `<origin>/v1/r/…` tile routes, `asset://` glyphs and the DOC files it was given. Anything else, including a sprite, fails the build. The user's own XYZ layers are added at runtime and go through the HTTP client's host allow-list, as before.
- **When it is built.** `TileRuntime.loaded` turns true once the persisted release has been read. `ShellViewModel.mapRelease` combines that flag with the release, so the style is built once on a cold start, from persisted metadata when offline. A refresh that verifies the same release (same layer hashes) does not rebuild it.
- **No release.** The map shows its paper with DOC data, and a card says "No map on this phone yet". It explains either that Bushline downloads its map the first time it is online (with Try again), or that the build has no server configured.
- **Area outlines** (W3's `available` source) are ruled in bark ink `#2a211b` with 3-2 dashes over a paper casing, instead of fix-blue dashes.
- **Glyphs.** National names need more than the fixture did. Noto Sans Regular, Medium and Italic now also ship ranges 512–767 and 768–1023, from the same pinned `protomaps/basemaps-assets@028c18f` (its 0–255 files are byte-identical to the bundled ones; SIL OFL 1.1).

## DOC on the map

- `graph.doc` (W1's `DocRepository`) is the only DOC source. MapLibre reads **slim copies** written by `DocMapFiles` into `cacheDir/doc-map/<hash of format, revision and path>/`: geometry, `assetId` and `name`, plus for tracks a drawing `class` (`walk`, `tramp` or `route`) and `closed` when DOC lists the track as closed, with coordinates rounded to 1e-6°. The format number in the hash means copies written by an older build are rewritten, never drawn without their class. They are rewritten only when the revision changes, and set on the live style's GeoJSON sources, so DOC arriving after the style does not reload it.
- Tracks are drawn from z9 (one solid hairline per track below z11.5, then solid, dashed or dotted by DOC category), huts from z9, campsites from z10, track labels from z12.5, hut labels from z11 and campsite labels from z12. The cartography and its reasons are in [alidade-design.md](alidade-design.md#track-cartography).
- **Campsites** use a new mark in the existing identity: a tent ruled in bark ink on paper with a white edge (`DocSymbols`, drawn at runtime, so there is still no sprite). It sits beside the hut's solid ink dot and under it where both share a site. In lists the tent icon is `Icons.Tent`. Huts and campsites share one page. A campsite's header shows its category and site count. DOC's web characteristics (access, dogs, landscape, passes, activities) appear in words, and facilities appear as flags. Site counts of 0, which is how DOC records unknown counts, are not shown.
- **Demo data** is labelled wherever DOC data appears: "(demo data)" in the credit line, a red flag on track, hut and campsite pages, "DOC · demo data" over search results and nearby lists, the Layers section title and a note on About Bushline.
- **Attribution.** The credit line says "DOC". About Bushline → Map data and licences shows the snapshot's full attribution string and the snapshot date. Track, hut and campsite pages show only "DOC open data as of <date>", not the full string.
- **Readers moved to `graph.doc`.** These are taps, track/hut/campsite pages, search, nearby lists, pin names, route snapping and naming (`PlanMath`), section picking and following. Section definitions are keyed on `DocSnapshot.revision`. The route graph is built off the main thread and only once a plan starts. Legs are routed in the background through one cache (`PlanLegs`) shared by the map and the Plan page.

## Truth from metadata

- **Credit line** (`MapCredits.line`). For the shown basemap, it names the licensors of the sources of the cells intersecting the view, for each release layer that draws at this zoom. A raster draws once the rounded zoom reaches its minzoom. Example: "Aerial: Tasman District Council CC BY 4.0 · Satellite: Planet CC BY 4.0 · © OpenStreetMap contributors · DOC". Topo50 drops out below z7.5. "Toitū Te Whenua Land Information New Zealand" is shortened to "Toitū Te Whenua LINZ" there only.
- **Map data and licences** (the first half of About Bushline since W7). This page shows the release ID and publication date, then every layer with its TileJSON attribution, the shown basemap's layers first. For layers with more than three sources, it gives the sources in view with title, licensors and producers, capture dates, true source resolution, edition, licence and changes, then a count of the rest. DOC follows; Noto Sans and MapLibre are credited under Open-source software, the second half of the page.
- **Layers page** (`LayerFacts`). Under the three previews, two lines describe the selected basemap from metadata:
  - Topo50: "445 NZ Topo50 sheets, 1:50,000 · from zoom 8", with the sheets in view.
  - OSM: the OpenStreetMap replication date.
  - Aerial: "Aerial photos in 1,284 map cells (up to 65,300 km²) from 78 surveys; 10 m satellite, Sep 2025 – Apr 2026 elsewhere", with the survey title, true resolution and capture dates in view, or "Zoom in for aerial photos" below z11.5. The area is the sum of whole-cell areas, so it is an upper bound that includes sea, and it is labelled "up to".
- **Previews** are MapLibre snapshots of the current view, zoomed out by the screen-to-preview width ratio so they show what the map shows. The aerial preview at low zoom is the satellite base.

## Camera

- With no saved camera, the map frames the North, South and Stewart islands. If precise location is already granted, it also starts locating and centres on the first fix. The pack-bounds camera is gone.
- The chosen basemap is now remembered with the camera.
- Topo zoom stops at 15. Topo50's finest tiles are z13 from a 4.2 m scan, and z16 was an 8× blur. Aerial stays at 17.5 and OSM at 16.5. Over a survey that stops at z16 (Southland 2005–2011 0.75 m, Doubtful Sound), z17–17.4 shows that photo over-zoomed, not the satellite base.

## Visual fixes (each verified on Bushline_Test)

| Fault | Cause | Fix |
| --- | --- | --- |
| Dark-navy squares along coasts on the satellite base | The z8 satellite cells and their overview hold sea pixels only near land; elsewhere the lighter OSM ocean showed | In Aerial, OSM ocean polygons are drawn over the satellite base in its sea colour `#061a2c` (sampled from tiles), and the background matches. Aerial photos still draw on top |
| Topo50/OSM water seam | Topo50 sea `#cee8f4` (sampled) against OSM water `#a9cfe1` | In Topo, background and OSM water use the Topo50 sea colour |
| Unlabelled Topo below z8 | Vector labels were hidden in Topo | `topo-place-label` shows OSM place names until z7.5, where Topo50 takes over. Place labels are ranked by population and use variable anchors, so Wellington is no longer lost to Blenheim at national zoom |
| National motorways missing | The road filters lacked Protomaps' `highway` kind | `highway` joins the major-road styling |
| Huts crowding national views | Huts and campsites were drawn at every zoom | They start at z9 |
| Blank layer previews | The preview showed the view at zoom −1, often only sea | Previews frame the whole view |

## Measurements

Emulator `Bushline_Test` (Android 16, x86_64), not a phone. National DOC files are W1's `2026-11-03` snapshot: 3,257 tracks, 953 huts, 327 campsites; tracks 9,495,243 bytes. The method is `DocScaleTest` (`androidTest`, skipped unless the files are copied into `files/doc-national/`). It parses with `DocFeatures` as `DocRepository` does, then loads each tracks file as a GeoJSON source and waits for MapLibre to go idle at z5.5 and z10. Three runs each:

| What | Result |
| --- | --- |
| DOC parse (tracks, huts, campsites) | 865–1,187 ms; Java heap +12.2–12.5 MB retained |
| Writing slim copies | 362–421 ms (1.66–1.85 s before dropping `String.format`); tracks copy 3,808,390 bytes |
| MapLibre, full tracks file: style to idle | 1,346–1,710 ms; native heap **+333 MB** |
| MapLibre, slim copy: style to idle | 646–697 ms; native heap **+43.7 MB** |
| Idle after moving to z5.5 / z10 | about 0.9–1.0 s either way |
| Style build (`AlidadeStyle.build` with the `nz7` release) | 29–287 ms across 12 launches, 14.2–14.4 KB of JSON |
| Route graph over all tracks (139,887 vertices) | 922–1,545 ms on `Dispatchers.Default`, built only once a plan starts |
| Planning 9 legs along a 393-vertex track (`DocScaleTest.measurePlanning`) | before review round 3: 3.4–3.7 s, run twice per tap on the main thread; now 22–55 ms off it, one added point ≤ 7 ms |
| Snapping one tap to the national tracks | 129–226 ms against every line; ≤ 1.3 ms against the lines whose bounds are near |
| Whole app at Tongariro z10.5, Topo (`dumpsys meminfo` PSS) | 176–215 MB without national DOC; 302–325 MB with it through slim copies; 621–642 MB when MapLibre read the full records |

Through the real release path (`2026.11-nz8`, dataset descriptor `293aa0d2…`, a debug build with the dev origin):
- **First launch:** the bundled demo showed first. National DOC (3,257 tracks, 953 huts, 327 campsites, `demo = false`) was on the map 15.7 s after process start, including the dataset download.
- **Next three launches:** from the stored snapshot, ready 3.4–6.6 s after process start.
- **Memory:** PSS at Tongariro z10.5 was 246–288 MB over four launches.

These times are from `DocRepository` publishing to the slim copies being set on the map. The parse share is in the table above; the rest is W1's file verification and app start.

The full-record PSS row was measured with an earlier debug side-load of the same national data (3,264 tracks from the raw DOC pages, 10.9 MB in total). That loader was removed when W1 merged.

**Decision:** the map keeps reading slim copies. Simplifying geometry is not needed: geojson-vt already simplifies per zoom, and pan and zoom times are the same for both files. Another source type, such as vector tiles of DOC data, is not justified by these numbers. Revisit it if a phone shows otherwise.

## Files touched outside W2's ownership

- `tileapi/TileRuntime.kt`: adds `loaded` (true once persisted metadata has been read) and logs an unreadable snapshot instead of throwing.
- W3's files, at the merge of `bb9eba6`: W3's `LibraryPage` was kept, minus its unused `PackState` parameter. `BushlineScreen` passes W3's `areaOutlines` to the map. `available-edge` was restyled and gained `available-casing`.
- `shared/plan/RoutePlanner.kt`: `leg` takes an optional `candidates` function (review round 3).
- `AppGraph.kt`: no change after the merge with W1.
- Tests: `AvifRenderProofTest` draws the bundled imagery pack in its own style, since the app map no longer does. `OfflineMapSmokeTest` now checks the no-release map: the notice, plus DOC rendering offline from local files. `TrackingServiceTest` takes its track from `graph.doc`.

## Open issues

- **Device-only.** All numbers are from an emulator. Phone memory, the AVIF decode cost of satellite and aerial, and frame times are unmeasured.
- **Phone numbers.** The national DOC load and memory still need measuring on the Pixel 9 Pro, which W4 holds for its baselines.
- **The credit line ellipsizes** when several surveys are in view. The full list is one tap away on About Bushline.
- **Live tile cache offline.** The airplane-mode cold start drew Topo50 from MapLibre's evictable live cache, not from installed areas, and installed areas are W3's. The style itself was built from persisted metadata, as required.
- **Bundled imagery.** `ImageryRepository` still starts in `AppGraph` (its tests use it). It is no longer drawn or described, and W3/W4 can drop it with the pack. *Superseded 2026-11-03: removed with the demo pack; see [offline-areas.md](offline-areas.md#demo-pack-retirement-2026-11-03-branch-t3retire-pack-from-main-3a9c39f).*
