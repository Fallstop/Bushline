# Offline areas

Start with the [field guide](field-guide.md#prepare-for-going-offline) for the current controls and the [device measurements](field-performance.md#offline-maps) for storage and repair results.

## Current offline areas

Choose **Library → Offline maps**. Frame the visible map, draw an outline, use a measured loop or start from a trip. Change layers before committing. The chooser shows coverage and the additional bytes on this device. Android can restrict transfers to unmetered networks. The browser needs an active tab to download and can request persistent storage.

### Planning and transfer

Android estimates intersecting archives immediately. After a short pause it refines small selections from immutable tile lengths and hashes. A window of up to 96 addresses can use tile HEADs. Larger windows use the [BTI1 tile address pages](tile-api.md#tile-address-pages), capped at 2,048 addresses for aerial, 512 for other layers and 96 page requests per window. A failed or unsupported lookup leaves the archive estimate in place. The browser reads PMTiles directories directly.

The Android receipt records parent, offset and length for indexed slices as well as the expected tile hash. Adjacent missing slices share a range request. The transfer checks the archive validator, response interval and each tile digest before committing. A batch can combine up to 256 tiles and 256 KiB. Larger tiles travel separately. BTP1 files store the parts and a checked directory with one sync per group. Each part still has its own identity. Releasing an area compacts partially retained pages without dropping live readers. Existing single-object files remain usable.

### Integrity and recovery

**Check map files** reads the bytes again. A damaged part can be replaced individually. Topo50 and Topo250 ranges have a separate checked BPN2 pin list. Older text lists remain readable. A broken list can be rebuilt from the verified local blocks. The browser checks its saved files, directory and application inventory. It retains valid pieces when repair or an update stops.

A transfer that had work left at process exit can resume when Bushline is reopened. A paused transfer waits for Resume. Offline maps share unchanged files, so removing one area may recover fewer bytes than its displayed size. An online XYZ layer is outside the saved area.

## Earlier implementation notes

The November and early December entries below record earlier releases and the original transfer protocol. Current behaviour is described above.

### Original chooser

The Offline maps page, the area page and the download line were redesigned on 2026-12-01; where this section and [Areas on the map, and a download you can watch](#areas-on-the-map-and-a-download-you-can-watch-2026-12-01) differ, the later one holds.

- **Offline maps** (Library → Offline maps). The Peek holds the page title with a count and size, the running download with its Pause control, and **Download an area**. Below it: *Areas on this phone* (each row shows the ring's shape as its mark, the name, size and layers, and an *Update · 12 MB* flag when one is offered), *Always offline* (DOC tracks and huts from W1's `DocRepository`: "National, kept offline", its stored size and DOC snapshot date, with those file sizes counted in the storage total; while only the bundled demo is present it says so), and *Storage* (Bushline's bytes against free space, with unfinished downloads called out). While this page, the area page or the chooser is open, area outlines are drawn on the map. They are not a map overlay the user has to manage (design decision 9).
- **Download an area** (the chooser). A frame over the map is the selection. It starts as "this view", the map visible between the top buttons and the sheet. It follows that view while the sheet rests at Peek. Dragging a corner, or raising the sheet, fixes it. Moving or zooming the map under the frame changes the area; only the four corners take touches. The frame shows its size (e.g. "3.4 × 4.7 km"). The Peek holds the default name, layer chips with their exact size each, and **Download 145.2 MB** with the free space. OSM is always included. A layer with no cells in the area reads "none here" and cannot be chosen. At Half the page adds a name field, the dedupe note ("19 MB of this is already on this phone"), a line on background downloads and mobile data, and a closed **What's in this area** row with a fact per layer. For aerial the facts are the share of the area inside aerial cells ("covers up to 80% of the area"), the true survey resolution ("0.25 m", or a range such as "0.075–0.25 m") and the capture years. Chosen layer chips are outlined, so only the Download button is filled.
- **Area page**: name (edited in place, like places), size and layers, *Show on map*, delete with an inline confirmation stating what it frees, an *Update* section with the exact transfer size when a newer release changes the area's archives, and facts: per-layer details, size and the part shared with other areas, release and publication date, and dimensions.
- **Notification** while downloading: name, "87.2 MB of 145.2 MB", a progress bar and **Pause**. Tapping it opens the app.

Default names come from what is in the area. The first choice is a DOC track with at least half its vertices inside, using national DOC data only (demo data never names a download). Otherwise it is the Topo50 sheet under the centre, from LINZ's 24 × 36 km NZTM sheet grid and the titles in the release's topo50 sources (e.g. "Tōtaranui"). The last fallback is "Area at …". Names are made unique with a number.

### Original storage and scheduler

- `shared/offline`: `AreaQuotes.quote` plans each layer separately for its bytes, download bytes after installed-hash dedupe, cell count and coverage share. Coverage is the ring clipped against each cell in Web Mercator (Sutherland–Hodgman), so it is an upper bound for imagery whose cells are partly surveyed. It also plans the selected layers together through `AreaPlanner` for the exact total and download. Sources are read from each layer's `bushline.sources`, filtered to the cells' `sourceIds`. `AreaNames` and `AreaGeometry` hold the naming and the ring size and outline helpers.
- `offline/OfflineAreas` (one per process, in `AppGraph`): a single worker thread for every `DownloadStore` call, and a separate transfer thread, because `installBlocking` holds the store's monitor for a whole transfer. While a transfer runs, nothing on the worker touches the store. A delete or discard pauses the running transfer, does its work and lets the queue resume.
- **Records** (`tile-api/area-info/<id>.json`, atomic writes): name, ring, layers, creation time, a revision counter, `wanted` and `updateRequested`. The store's receipt remains the truth for objects and metadata. `wanted` survives process death, which separates a user pause from a system stop.
- **Prepare, then transfer.** Confirming a new area or an update runs `AreaStore.install` with a check that stops immediately. This creates a durable PAUSED store job with the exact objects, after the store's space check and before any network. The transfer then resumes that job's own manifest, never a re-plan, so a release refresh cannot change the bytes of an immutable revision. Revisions are `<release>.<n>`.
- **Background**: on Android 14+, one user-initiated data transfer job (`AreaTransferJob`, `RUN_USER_INITIATED_JOBS`, any network), scheduled while the app is visible: on confirm, on resume, and on every activity start while anything is wanted. It calls `setNotification`, which is updated at most twice a second, and `updateTransferredNetworkBytes`. When the system stops it (network lost, quota), it pauses the transfer and asks to be rescheduled. The area stays wanted, so the next run resumes from the store's journal. A network `IOException` finishes the job with reschedule. Other failures (space, verification, a 404 for a dropped release) stop the area and show a reason with Retry and Discard. Android 13 uses an ordinary network-constrained job with the same durable pause/resume path; Android may defer it or stop it at the ordinary job time limit. Its progress notification is shown when notifications are permitted, while in-app progress remains available either way.
- **Updates**: when the verified release differs from an area's receipt, the area is re-planned against the new release with the installed hashes and its own previous hashes. An offer appears only if the archive set differs. A new release name over identical archives renders identically and is not offered. The old revision stays installed and in use until the new one verifies (the store's failed-update retention).
- **Progress** counts only durable bytes. Archives already installed by other areas are subtracted from both done and total, so "of 145.2 MB" is what this download fetches.

## Areas on the map, and a download you can watch (2026-12-01)

Branch `slop/offline-area-download-visualizer`, on top of the instrument-map redesign. Screenshots are on the dev machine, not committed.

**The map is the list.** While Offline maps, an area page or the chooser is open, every area is drawn on the map (`map/AreaOverlay.kt`, GeoJSON from `map/AreaFeatures.kt`): its ring with a white casing, a calm ink tone once it is ready, and its name, with the state under it when it is not simply ready ("42%", "Paused", "No connection", "Queued", "Didn't finish"). Tapping inside a ring opens that area (`MapTap.Area`); on the chooser, taps on rings are ignored. Opening Offline maps frames every area once; coming back from one of its own pages leaves the map alone. Opening an area frames it, so "Show on map" is now a small icon at the end.

**The list.** Each row is the area's name and its size, or its state while it is not ready, plus an update offer. Two looks behind `debug.bushline.areas` (debug builds only): `a` (default) leads each row with a picture of the place, the plain map with hill shading and the ring on it, rendered once by `MapSnapshotter` from what is on the phone and cached in `cache/area-pictures` per area and map version (`map/AreaPictures.kt`; aerial photos were tried and read as dark green squares at 56 dp); `b` leads with a key, every area as a small frame with this one in ink, as the map arranges them. "Always on this phone" is gone: the DOC data is a stretch on the storage rule, and "they work without signal", "Maps for places without signal" and similar lines are cut.

**Storage** is a rule graduated like the scale ruler (`panels/StorageRule.kt`): one stretch per area (what only it keeps), then what areas share, the DOC tracks and huts, and anything unfinished downloads hold, with majors every 1, 2 or 5 × 10ⁿ MB and the free space said after it.

**The area page** leads with the map (it frames the area) and two readings on the graduated rule: the bytes on the phone and the ground in km². "In this area" keeps one short line per layer (scale, resolution and years, a coverage shortfall only when there is one) and the map version date. Rename, Delete and the frame icon sit quietly at the end; the name field appears only after Rename. The size shared with other areas and the release id are gone from the page; Delete still says what it frees.

**The chooser**: when everything in the frame is already on the phone the button reads "Keep this area" instead of "Download 0 B". The background-download note is cut to "Uses mobile data when Wi-Fi is off."

### What a download really makes durable

- **Archives** (one per layer cell, or a layer's national overview) are fetched one after another, each journalled at every 1 MiB with an fsync. `DownloadStore.durableBytes` and the transfer's progress events give durable bytes per object. Cells are big: aerial cells are z12 (about 7.4 km across in Nelson), OSM and elevation z10 (about 30 km), satellite z8. A valley-sized area is one to four aerial cells and one cell of each other layer.
- **Inside a cell archive** the tiles are laid out by the PMTiles directory, which sits at the front of the file. Once the header and directories are within the durable prefix, every tile's byte range is known, so a square of the cell is truly in once the durable prefix passes the last byte of every tile inside it (and of the coarser tiles stored before them). `offline/ArchiveSquares.kt` reads the partial file's directory once per cell (read-only, `DownloadStore.partialFile`), and after that each update is a comparison against the durable offset. With clustered archives the deepest zoom holds about three quarters of the bytes, so squares appear in the last three quarters of each cell, in Hilbert order.
- **Topo blocks** (8 km NZTM level-0 tiles and their overview levels, per pack) are written whole with a rename. The transfer now reports which blocks of each batch it kept (`TopoPins.fetch`'s `kept`), and `TopoPins.planned` says which planned blocks are on disk and which another area already kept. Blocks are mapped to ground through each pack header's grid (`TopoGrid.read`).
- Nothing changed in the store format, the manifests or the protocol. The transfer fetches a new download's archives in a fixed order (`installBlocking`'s `order`: OSM, elevation, satellite, then aerial, overview first, cells row by row) so the fill sweeps a layer at a time; the manifest stays sorted by hash.

### The visualiser

`offline/AreaFills.kt` turns each unfinished download into ground pieces (`shared/offline/AreaPieces.kt`: every archive and Topo block clipped to the ring) and their durable bytes, refreshed after each store change and twice a second from the running transfer. Archives already installed for other areas and Topo blocks another area keeps are left out, as the byte counts leave them out. Each layer gets an equal share of the final tone, split between its overlapping levels, so ground fills in steps; a cell part-way in shows only its arrived squares; the piece arriving is outlined in fix blue. Stopped downloads keep their fill in grey; the ring is dashed when queued, waiting or paused, and red when it failed. When a download finishes, the area washes blue for 1.6 s and settles to the calm tone, and the sheet says "Takaka is ready · 136.2 MB" for five seconds.

The fill has two looks behind `debug.bushline.fill`: `a` (default) as above; `b` draws the group being fetched (one layer's cells or one Topo level) as its grid, with the squares still to come dashed.

**The sheet**: one line with the name, "42% · 29.4 of 69.7 MB · 40 s left" and Pause and Stop (Resume and Discard once stopped), over a 3 dp rule. Time left (`TimeLeft` in `shared/offline/DownloadProgress.kt`) is the durable rate over the last 30 s, shown only after 12 s of progress and once the predicted finish has held within a fifth of what is left (or 10 s) for 8 s, rounded up; it goes quiet when the rate changes or progress steps back. Below, "Arriving" lists the layers in fetch order: done, arriving with its own rule, or to come.

**Elsewhere**: while a download runs, the Library start on Home carries a thin fix-blue rule of its progress (also read out by TalkBack). Nothing else outside Offline maps changes; the notification is as before.

**Debug throttle**: `adb shell setprop debug.bushline.kbps 800`, read at start in debug builds, caps the area transport at that many kB/s. The emulator's own `network speed` did not slow downloads from the map server.

### Measured (emulator `Bushline_DevServer`, debug build, x86_64, software GPU; not a device measurement)

- `areas.features` (building the overlay's GeoJSON for four areas and a running download, now off the main thread): p50 3.5 ms, p90 7.3 ms, 65 builds.
- `areas.overlay` (handing it to MapLibre on the main thread): p50 0.09 ms, p90 0.29 ms.
- `areas.fill` on the transfer thread, twice a second: p50 0.5 ms, p90 2.1 ms; `areas.squares.read` once per aerial cell: 108 ms for a 69 MB cell (about 5,400 tiles).
- MapLibre frame encode while panning (FrameStats, 240-frame windows): p50 52 to 62 ms with a download running on Offline maps, 45 to 64 ms on Offline maps with no download, 36 to 55 ms on Home with no overlay. The emulator's spread swamps any difference, so no claim is made about panning cost; it needs measuring on a phone.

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

## Remaining limits

A device restart can interrupt a job. Reopen Bushline to check its state. Large selections can still require complete archives. A selection is available at the resolutions covered by its source data. Browser storage remains subject to eviction.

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
