# Offline areas

Workstream W3, branch `t3/offline-areas`, started 2026-11-03. Replaces the pack catalogue on the Offline maps page with areas on the unified tile API. Review ledger: [offline-areas-review.md](offline-areas-review.md).

## What the user sees

- **Offline maps** (Library → Offline maps). The Peek holds the page title with a count and size, the running download with its Pause control, and **Download an area**. Below it: *Areas on this phone* (each row shows the ring's shape as its mark, the name, size and layers, and an *Update · 12 MB* flag when one is offered), *Always offline* (DOC tracks and huts from W1's `DocRepository`: "National, kept offline", its stored size and DOC snapshot date, with those file sizes counted in the storage total; while only the bundled demo is present it says so), and *Storage* (Bushline's bytes against free space, with unfinished downloads called out). While this page, the area page or the chooser is open, area outlines are drawn on the map. They are not a map overlay the user has to manage (design decision 9).
- **Download an area** (the chooser). A frame over the map is the selection. It starts as "this view", the map visible between the top buttons and the sheet. It follows that view while the sheet rests at Peek. Dragging a corner, or raising the sheet, fixes it. Moving or zooming the map under the frame changes the area; only the four corners take touches. The frame shows its size (e.g. "3.4 × 4.7 km"). The Peek holds the default name, layer chips with their exact size each, and **Download 145.2 MB** with the free space. OSM is always included. A layer with no cells in the area reads "none here" and cannot be chosen. At Half the page adds a name field, the dedupe note ("19 MB of this is already on this phone"), a line on background downloads and mobile data, and a closed **What's in this area** row with a fact per layer. For aerial the facts are the share of the area inside aerial cells ("covers up to 80% of the area"), the true survey resolution ("0.25 m", or a range such as "0.075–0.25 m") and the capture years. Chosen layer chips are outlined, so only the Download button is filled.
- **Area page**: name (edited in place, like places), size and layers, *Show on map*, delete with an inline confirmation stating what it frees, an *Update* section with the exact transfer size when a newer release changes the area's archives, and facts: per-layer details, size and the part shared with other areas, release and publication date, and dimensions.
- **Notification** while downloading: name, "87.2 MB of 145.2 MB", a progress bar and **Pause**. Tapping it opens the app.

Default names come from what is in the area. The first choice is a DOC track with at least half its vertices inside, using national DOC data only (demo data never names a download). Otherwise it is the Topo50 sheet under the centre, from LINZ's 24 × 36 km NZTM sheet grid and the titles in the release's topo50 sources (e.g. "Tōtaranui"). The last fallback is "Area at …". Names are made unique with a number.

## How it works

- `shared/offline`: `AreaQuotes.quote` plans each layer separately for its bytes, download bytes after installed-hash dedupe, cell count and coverage share. Coverage is the ring clipped against each cell in Web Mercator (Sutherland–Hodgman), so it is an upper bound for imagery whose cells are partly surveyed. It also plans the selected layers together through `AreaPlanner` for the exact total and download. Sources are read from each layer's `bushline.sources`, filtered to the cells' `sourceIds`. `AreaNames` and `AreaGeometry` hold the naming and the ring size and outline helpers.
- `offline/OfflineAreas` (one per process, in `AppGraph`): a single worker thread for every `DownloadStore` call, and a separate transfer thread, because `installBlocking` holds the store's monitor for a whole transfer. While a transfer runs, nothing on the worker touches the store. A delete or discard pauses the running transfer, does its work and lets the queue resume.
- **Records** (`tile-api/area-info/<id>.json`, atomic writes): name, ring, layers, creation time, a revision counter, `wanted` and `updateRequested`. The store's receipt remains the truth for objects and metadata. `wanted` survives process death, which separates a user pause from a system stop.
- **Prepare, then transfer.** Confirming a new area or an update runs `AreaStore.install` with a check that stops immediately. This creates a durable PAUSED store job with the exact objects, after the store's space check and before any network. The transfer then resumes that job's own manifest, never a re-plan, so a release refresh cannot change the bytes of an immutable revision. Revisions are `<release>.<n>`.
- **Background**: on Android 14+, one user-initiated data transfer job (`AreaTransferJob`, `RUN_USER_INITIATED_JOBS`, any network), scheduled while the app is visible: on confirm, on resume, and on every activity start while anything is wanted. It calls `setNotification`, which is updated at most twice a second, and `updateTransferredNetworkBytes`. When the system stops it (network lost, quota), it pauses the transfer and asks to be rescheduled. The area stays wanted, so the next run resumes from the store's journal. A network `IOException` finishes the job with reschedule. Other failures (space, verification, a 404 for a dropped release) stop the area and show a reason with Retry and Discard. Android 13 uses an ordinary network-constrained job with the same durable pause/resume path; Android may defer it or stop it at the ordinary job time limit. Its progress notification is shown when notifications are permitted, while in-app progress remains available either way.
- **Updates**: when the verified release differs from an area's receipt, the area is re-planned against the new release with the installed hashes and its own previous hashes. An offer appears only if the archive set differs. A new release name over identical archives renders identically and is not offered. The old revision stays installed and in use until the new one verifies (the store's failed-update retention).
- **Progress** counts only durable bytes. Archives already installed by other areas are subtracted from both done and total, so "of 145.2 MB" is what this download fetches.

## Vector Topo in areas (2026-11-17, branch `t3/vector-topo-app`)

The Topo basemap is now the vector Topo, drawn on the phone from two packs (Topo50 and Topo250, `topo/TopoPacks`). Areas take it in place of the raster `topo50` release layer, which is no longer offered, quoted, downloaded or counted. The evidence above predates this and describes the raster Topo50.

- **Choosing**: a *Topo* chip appears whenever the packs are known. Its size is exact: the byte lengths of every tile of both packs, on every level, that touches the frame's bounding box (`TopoNative.tilesIn` on each pack's header), less blocks already kept for other areas. It is in the Download total, the free-space check and the "already on this phone" note.
- **Kept blocks** (`topo/TopoPins`, `no_backup/topo-pins`, never evicted): `packs/<pack>/b/<level>/<x>_<y>` per block, with the pack's header and pointer beside them. Each area lists its tiles in `areas/<id>.have` (finished) and `areas/<id>.next` (planned, not finished). A block stays while any area lists it; deleting, discarding or finishing an update removes what nothing lists, and a pack nobody lists goes with its header. The map reads kept blocks first, then the evictable cache, then the network.
- **Downloading** runs in the same job and transfer as the area's archives: prepare writes the `.next` list (with its space check) next to the paused store job, then the transfer fetches the Topo blocks first and the archives last, so the area reads as downloading until both are done. Missing tiles that sit end to end in the pack file share one `Range` request, up to 4 MiB. Each block is written to a temp file, synced and renamed; its only check is its length (packs have no per-tile hashes) plus the renderer's own validation. Pause, resume after process death (blocks on disk are not fetched again), progress, failures and Retry/Discard are the area's usual ones; a server 404 for a pack reads like one for an archive.
- **Updates**: when a newer pack is published, areas holding an older one are offered an update. Tiles cannot be matched across packs, so its size is the whole Topo of the area (less blocks already kept for that pack), and the area page says so. The old pack's blocks stay, and keep drawing, until the new ones are all in.
- **Offline drawing of an older pack**: the renderer takes one pack per slot. While the server is out of reach (three failed requests in a row, cleared by any response or when the network returns), a slot whose newest pack no area keeps draws the newest pack an area does keep. Limitation: if one area has been updated to the new pack and another has not, only the updated one draws offline.
- **Areas made with the raster Topo50**: their records now read `topo` instead of `topo50`. Their other layers keep working. They are offered an update ("Topo is now drawn on the phone, so this area needs it downloaded again"). Their raster Topo50 archives stay on disk until the area is updated to a newer release or deleted; a same-release Topo-only update does not remove them.
- Not yet measured on a device; covered by `TopoPinsTest` (pin, share, unpin, resume, short response, pack replacement, batching) and `AreaTopoTest` (quote, offer, offline pack choice, chooser without the raster Topo50).

## Changes outside W3's files (for W2)

Each is a few lines:

- `shell/ShellState.kt`: `Route.NewArea`, `Route.Area(id)`; NewArea defaults to Peek.
- `shell/SheetPages.kt`: the three Offline routes map to `OfflinePage`, `NewAreaPage`, `AreaPage`.
- `shell/ShellLayout.kt`: draws `AreaFrame` over the map on `Route.NewArea`, like `AlignOverlay`.
- `shell/BushlineScreen.kt`: `MapOverlayData.available` now carries area outlines (`areaOutlines(route)`) instead of catalogue pack outlines. The existing `available-edge` style layer draws them as blue dashes; W2 may restyle it (ink would suit Kōkōwai better than fix blue).
- `panels/LibraryPage.kt`: the Offline maps row reads area count and bytes.
- `AppGraph.kt`: `val offline` and `offline.start()`. `AndroidManifest.xml`: the permission, job service and pause receiver.
- Camera and projection are read only through the existing `MapBridge.fromScreen` hook. `MapHost` is unchanged.

## Evidence (2026-11-03, `Bushline_DevServer`, Android 16, release `2026.11-nz7`)

Screenshots are in `/tmp/w3shots/` on the dev machine, not committed.

- **Real download**: a 3.4 × 4.7 km frame near Tonga Quarry, Abel Tasman. Quote 145.2 MB: Topo50 12.3 MB, aerial 121.3 MB, satellite 3.3 MB, OSM 8.2 MB, including the three national overviews. Nine archives installed; their file sizes sum to the quote.
- **Backgrounding**: after Home, the notification advanced from 23.4 to 44.5 MB over about 20 s (one observation, about 1 MB/s, while the dev server's uplink is shared with the coverage worker; not a throughput claim). `dumpsys jobscheduler` showed the user-initiated job with `HAS_FOREGROUND_EXEMPTION`.
- **Pause and resume across backgrounding and process death**: Pause tapped in the notification with the app in the background. The notification went, the store job was PAUSED, and a 21.6 MB journalled partial remained. `am kill` removed the process. On reopening, the page showed "Paused · 88.9 MB of 145.2 MB". Resume continued the same partial (23.1 MB a few seconds later, not restarted) and installed the area.
- **Cold start offline**: Wi-Fi and mobile data off, force-stop, live tile cache directory deleted. Topo50 at about z14 and aerial at about z15 rendered inside the area; `cache/live-tiles` was not recreated.
- **Delete**: the inline confirmation said "Frees 145.2 MB". Afterwards `objects/`, `active/` and `area-info/` were empty.
- **After the four review rounds, on `2026.11-nz8`** (the first release with W1's DOC dataset): a Topo50 + OSM area near Torrent Bay, quoted at 20.6 MB with Aerial and Satellite turned off, downloaded and installed. Its default name came from a national DOC track ("Anchorage Track Junc To Torrent Bay"). The page showed "DOC tracks and huts: National, kept offline · 11.2 MB · from DOC 2026-11-03", and storage read 33.2 MB used (the area, the DOC files and metadata).
- **Update diff**: not constructible on the device without a second release. `AreaUpdateTest` publishes r2 with one changed cell per layer. The offer equals the three changed archives' bytes and counts three changed files. Applying it fetches exactly those three objects and keeps r1 installed until r2 verifies.

## Tests

- Host: `./gradlew :shared:allTests :androidApp:testDebugUnitTest :androidApp:lintDebug :androidApp:assembleDebug`. After the review fixes and the rebase onto W1: shared JVM 89/89 and Android JVM 159/159 pass; lint has no errors. New tests: `AreaTest` (quotes, coverage, dedupe, sources, resolution and years, ring size, sheet codes, naming) and `AreaUpdateTest` (update diff and transfer, records).
- Device, final run after the review fixes: all 25 tests of the six classes below pass, `AvifRenderProofTest` included.
- Device, earlier runs, targeted classes: `LiveChromeTest` (rewritten offline-page test, new frame test), `ChromeSemanticsTest`, `TileAreaRenderTest`, `TileHttpHookTest`, `OfflineMapSmokeTest` and `AvifRenderProofTest` pass, with two exceptions:
  - `OfflineMapSmokeTest` failed once with a saved camera left at Abel Tasman by manual testing. It passes on a clean install.
  - `AvifRenderProofTest.transparentOutsideCoverageAndEdgesRegistered` failed twice straight after a reinstall ("east: edge blurred over 14 px"), then passed twice. Main passed once. It is reported as a possible cold-start timing flake, not as proven unrelated.
- `PackDownloadEndToEndTest` and `LoopbackPackServer` were removed with the catalogue UI they drove.

## Open issues


- Resuming re-hashes archives already fetched for that job (the store's conservative design). A long aerial download that is paused often pays this each time.
- Downloads use any network. There is no Wi-Fi-only choice yet.
- The job is not persisted across reboots: after a restart, downloads continue when Bushline is next opened (the chooser says so).
- The worker waits for `TileRuntime.areas` with no timeout. If the area store cannot open, the page stays at "Checking…".
- Area selection is a screen rectangle (a rotated map gives a rotated quad). There is no free polygon.
- The demo pack is retired: see [the retirement section](#demo-pack-retirement-2026-11-03-branch-t3retire-pack-from-main-3a9c39f).

## Demo pack retirement (2026-11-03, branch `t3/retire-pack` from main `3a9c39f`)

- **Removed from production:**
  - The whole app `pack` package: `PackRepository`, `FixtureInstaller`, `InstalledPack`, `PackCoverage`, `RenderBinding`, `MapPackHandle`, `PackServer` and `LibraryState`.
  - The catalogue state and actions in `LiveUi` and `LiveActions`.
  - The bundled imagery path: `ImageryRepository`, `ImageryManifest`, `ImageryBinding` and `AvifSupport`.
  - The Gradle tasks `stageAnchorageFixture` and `stageNativeImagery`, with their `androidComponents` hook and the `pmtiles` no-compress setting.
- **Kept:** `PmTilesIndex`, which the tile client uses. The shared `pack`/`download` models stay because `DownloadStore`'s historical tests still use them.
- **DOC:** `DocRepository` publishes only the national snapshot, so with no release ever fetched there is no DOC data. `DocSnapshot.demo` and every "demo data" label are gone. The credit line still says "DOC" whenever DOC data is shown.
- **Upgrade:** `RetiredPack.clean`, run on IO at start, deletes `no_backup/pack-store`, `files/packs` and `files/imagery`, and the saved `source` preference. It leaves the saved camera, offline areas and release metadata alone. `RetiredPackTest` proves this on a device.
- **Offline maps page:** the downloading area's progress and controls appear once, in the page's Peek. Its list row keeps its normal facts.
- **Tests moved or retired:**
  - `TileAreaRenderTest` now uses a committed LINZ Topo50 AVIF tile from androidTest assets, compared as a block mean.
  - Chrome tests build DOC data directly (`TestDoc.kt`).
  - `AvifRenderProofTest`, `ImageryMemoryTest` and `ImageryDecodeCostTest` were removed. They need the 5.3 MB bundled Anchorage aerial pack, an uncommitted build input. AVIF decoding and rendering stay proven by `Topo50AvifTest` and `TileAreaRenderTest`; the aerial edge-registration and memory measurements are not re-proven.
  - The unit tests of the removed code went with it.
- **After rebasing onto W4's release build (main `4dadc36`), measured 2026-11-03.** Release builds are unsigned without an origin. The benchmark build has the dev origin and the debug key. The download size is from bundletool 1.18.3 with W4's device spec: arm64-v8a, en-NZ, 480 dpi, SDK 36.

  | Artefact | main `4dadc36` | this branch | change |
  | --- | ---: | ---: | ---: |
  | Release APK (unsigned) | 45,398,855 B | 31,498,375 B | −13,900,480 B |
  | Benchmark APK | 45,423,439 B | 31,506,575 B | −13,916,864 B |
  | Release AAB (unsigned) | 28,936,332 B | 15,293,469 B | −13,642,863 B |
  | **arm64 download from the AAB** | 20,921,497 B | **7,304,766 B** | −13,616,731 B |
  | Debug APK (no origin) | 77,436,503 B | 63,363,407 B | −14,073,096 B |

  CI no longer restores the fixture. The shared `RealFixtureTest` therefore skips there; it still runs where `data/anchorage/objects` is present.
  W4's StrictMode finding about `InstalledPack.bytesOnDisk` being read during composition is gone with the pack. The DOC size on Offline maps is read on `Dispatchers.IO`.
- **APK, debug, no origin, measured before W4 merged:** 100,356,816 bytes on main `3a9c39f`, 86,267,340 after: −14,089,476 bytes (−14.0%). The earlier 99,557,965 baseline was from main before W2.
- **Upgrade on a device** (`Bushline_Test`, 2026-11-03, driven through instrumentation and adb only, because the agent-device UI session was held elsewhere):
  - Main's build with the origin ran first and created `files/packs` (8.6 MB), `files/imagery` (5.2 MB), `no_backup/pack-store` and `no_backup/tile-api`.
  - This branch was then installed over it with data kept. After its first start, `packs`, `imagery` and `pack-store` were gone. `library`, `recordings`, `user-layers`, `tile-api` (with the national DOC dataset) and the saved camera remained.
  - A second round from main's build reproduced the same result.
- **Fresh install** (no origin) and **installed-area cold render**: `OfflineMapSmokeTest`, `TileAreaRenderTest` and `Topo50AvifTest` pass on a clean install.
- **Pre-existing on main, not caused by this branch:** on a device that has stored a release and the national DOC dataset, `OfflineMapSmokeTest` fails with "map never became idle". This happens with the network off or on, and main's own build and test fail the same way on that device.
