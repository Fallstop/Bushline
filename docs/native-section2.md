# Native section 2: offline packs, position, GNSS and section following

Status as of 2026-11-01. Implementation is complete for the authorized scope and ready for the parent's section-boundary sloop. UI and design were done by Opus 5.5 at High effort, on the compact Alidade (#02) direction. No commits, pushes, deploys or cloud/NAS work were done.

The reviewed cores are wired in unchanged in meaning:

- the download store (`download/`);
- the tracking adapters and recorder (`tracking/AndroidLocationSource`, `AndroidOrientationSource`, `RouteSessionRecorder`);
- the shared `TrackSection`/`SectionProgress`.

The foundation corrections are kept: the ruler still uses `MapView.pixelRatio`, the layers panel sits above a Full plate with a bounded scroll, and profile downsampling keeps the endpoint.

## What works

### Offline packs and storage

- **Ownership.**
  - `AppGraph` (process lifetime) owns one `PackRepository`.
  - The repository owns the single `DownloadStore` in `noBackupFilesDir/pack-store`, separate from the bundled fixture's `filesDir/packs`.
  - Every store call runs on one dedicated thread, because the store serializes on its monitor and a long install would otherwise block its caller.
  - Nothing store-related is owned by the Activity or the composition.
- **Catalogue.** "Check for packs" is the only thing that goes online, and only when tapped. It fetches `/v1/catalogue`, then each manifest through `HostedMetadataClient` (exact length, SHA-256 and allowlist). A pack whose metadata fails verification is counted and not offered.
- **Origin.**
  - Production uses only the build property `-Pbushline.packOrigin=https://host[:port]`. Gradle fails the build for anything other than a bare HTTPS origin: no path, query, credentials or token.
  - The default is empty. In that case the Packs tab says "Downloading more packs isn't available yet. The included pack works fully offline." The bundled map is unaffected. No developer detail is shown in that flow.
  - Instrumentation can swap the origin with `PackRepository.useServerForTest` (internal).
- **Transfer.**
  - Download asks for an inline confirmation that shows the size and free space.
  - Progress counts only durable, journalled bytes. It is seeded from the new read-only `DownloadStore.durableBytes`, so a resumed job does not start at 0%.
  - Pause, cancel (partial data kept), discard (reclaims it), and retry after failure all go through the store's own controls. One transfer runs at a time.
  - After process death the store's recovery leaves jobs PAUSED. The repository shows them as paused and makes no request until the user taps Resume.
  - Errors are shown as plain sentences: no server, unreachable server, not enough space, verification failure.
- **Stored versus renderable.**
  - `RenderBinding` decides renderability from the components and the bundled assets: the style asset, the Noto Sans Regular/Medium/Italic glyph ranges 0–255, 256–511 and 8192–8447, and the schemas (Protomaps v4 MVT PMTiles, 256 px PNG Topo PMTiles, `bushline-doc-asset-v1` GeoJSON, text credits).
  - It also requires the exact tested set of render inputs: the Anchorage vector, topo and DOC hashes.
  - The publisher's `integrationReady: false` is neither changed nor consulted.
  - Packs with matching formats but untested bytes are listed as "this version of Bushline can't display it". They are not downloadable, so an update can never replace a usable revision with an unusable one.
  - The bundled fixture goes through the same check.
- **Adapter.**
  - `HostedPackAdapter` builds the existing `InstalledPack` from a lease: `fixtureProjection()`, `lease.pack.files`, and DOC layers parsed with a 16 MiB in-memory cap.
  - The canonical hosted JSON stays untouched in the store.
  - `InstalledPack` now records its origin (bundled or downloaded revision), its coverage and the full source JSON.
- **Leases.**
  - The map draws a `MapPackHandle`, reference-counted between the repository's current selection and the map view.
  - `MapHost` takes a reference when its view is created and gives it back only after `MapView.onDestroy()`.
  - Switching packs re-keys the map, so the old view is destroyed before its lease can close.
  - The lease is closed and garbage collected on the store thread.
  - Deleting the shown pack first switches the map to the included pack. Its files stay on disk until that view lets go.
- **Atomic updates.** A failed or corrupt new revision leaves the previous revision installed and shown. A successful one replaces the shown pack, and the old objects are freed after the old view is destroyed.
- **Storage panel.** It shows file lengths, not block allocation: included pack copy, downloaded packs (unique objects), partial downloads, still in use (held by the map or an update), waiting to be freed, and free on device. The panel says lengths may differ from flash usage.
- **Coverage comes from authoritative geometry.**
  - `PackCoverage` reads each component's `coverage.validCoverage` Polygon/MultiPolygon, including holes.
  - The map's dimming mask and the "Inside/Outside" readout use the coverage polygon of the basemap actually shown (Topo50 or vector), never the bbox.
  - Coverage is unknown for components without a polygon, and the UI says so rather than "inside".
  - Available packs show their Topo outline while the Packs tab is open.
- **Network permission.** `INTERNET` is restored, for pack metadata and downloads only. `ACCESS_WIFI_STATE` stays removed.
  - The offline guarantee is now checked as the intended property:
    - `AlidadeStyle.build` refuses any style whose glyphs, sprite, or source `url`/`tiles`/string `data` is not `pmtiles://file://`, `asset://` or `file://` (`networkReferences`). Links inside DOC feature properties are allowed.
    - `OfflineMapSmokeTest` sets `MapLibre.setConnected(false)` before launch and requires the renderer to draw vector features from local PMTiles.
  - `network_security_config.xml` has cleartext off and system CAs only. The debug build alone overrides it to allow cleartext to the literal `127.0.0.1`, for the loopback test server. The transport still refuses `http` unless a test passes `allowLoopbackHttpForTests`.

### Position, GNSS, compass and following

- **Location.**
  - `LocationHub` owns the process's single `AndroidLocationSource` on the main looper, using the reviewed `LocationRequestIntent` (5 s / 3 m).
  - It registers only while someone needs it: the map marker (foreground, user asked), Sky diagnostics (foreground, Sky tab open, user asked) or the recording service. Otherwise it is stopped.
  - GNSS status callbacks are registered only for the Sky demand.
  - A `PROVIDERS_CHANGED` receiver re-applies the requests when the GPS toggle changes.
  - The displayed fix uses `FixPolicy` too: mock, stale, future, other-boot and invalid fixes are never drawn, and the bezel says why. Poor-accuracy or accuracy-unknown fixes are drawn with their uncertainty.
- **Permissions.**
  - Fine and coarse location are requested only from a visible action: Locate, Show live satellites, Start following or Resume.
  - Start following and Resume also ask once for `POST_NOTIFICATIONS` (API 33+). The recording does not depend on it, and the follow strip notes when notifications are off.
  - The states are said plainly:
    - **approximate only:** "approx", "Precise location is needed for GNSS";
    - **denied:** shown as such;
    - **don't ask again:** buttons open app Settings instead of a dead request;
    - **provider off:** a "Location settings" button;
    - **no receiver** and **clock unavailable** are also stated.
  - Background location is never requested.
- **Marker and controls.** The map shows a position dot and its 68% accuracy circle, scaled in metres by zoom. The dot is grey when the fix is older than the reviewed 30 s.
  - The control column is now zoom in, zoom out, locate. Locate is three-state: show and centre; centre; stop.
  - The crosshair hides while the map is centred on your own position.
- **Compass.**
  - Tapping the heading tape toggles `CompassHub` (rotation vector, 5 Hz, at most one publish per degree or second). It runs only while the app is visible and the user wants it.
  - The tape and its centre readout remain the **map's rotation** (true north).
  - The magnetic heading is a separate "COMPASS 068°M" readout with its accuracy. Unreliable readings are flagged with calibration advice.
  - It is never placed on the true-north scale, because no declination is applied.
  - Display rotation is read from the default display at each sensor event.
- **Sky.** "Show live satellites" registers GNSS diagnostics while the tab is open; leaving the tab stops them. The tab shows:
  - used and reported counts;
  - a north-up polar plot (filled means used in the fix; size follows C/N0);
  - a per-constellation summary with median C/N0;
  - every satellite's elevation, azimuth, C/N0 and carrier frequency as reported;
  - dimmed/stale marking after 10 s;
  - device hardware and the permission state.

  It states that Android gives no DOP and that "reported" is not the same as "visible".
- **Section choice** (Routes › track › Follow).
  - `SectionPicker` chooses exactly one continuous DOC part, keeping part identity (`routeId` `doc:…`, the pack revision, `part-N`), a direction named by its starting end ("Start at the south end"), and a stretch on a range slider.
  - The 23 DOC records and multipart lines are never joined; the picker says so.
  - It flags clipped-at-pack-edge and script-generated geometry.
  - Vertex heights are always null: DOC Z values have no verified datum.
  - Quick custom routes remain future work, and the UI does not suggest otherwise.
- **Recording ownership.**
  - `TrackingService` is a non-exported foreground service of type location. It starts only via `startForegroundService` from that visible action and posts its notification immediately (`FOREGROUND_SERVICE_IMMEDIATE`).
  - It returns `START_NOT_STICKY` and holds no wake lock.
  - While paused it stays in the foreground without location, so Resume from the notification is valid.
  - `SessionStore` (app-scoped) owns the one open `RouteSessionRecorder` and its own IO thread. Its tokens are captured per source run and pause is written before the source stops. A `current` pointer file names the unfinished session.
  - Silence after a fix records `LOST_FIX` (35 s). Provider-off and permission loss while recording record gaps.
  - A journal failure stops recording and says so.
- **Recovery.** After process death or a reboot the session is reopened once. That reopen records the recovery gap (`PROCESS_RESTART` or `REBOOT`) and leaves it **paused**. The strip explains that nothing was recorded while the app was closed. Resume is explicit and starts a new part. A stopped session is never recovered.
- **Follow strip** (Map tab, collapsed plate):
  - a status pill: On section, Off route, Position ambiguous, Re-finding section, Waiting for GNSS, No recent fix, Location off, Location not allowed, a fix-rejection reason, Paused, Stopped, Ended;
  - remaining distance, distance along the section of its length, a travel bar, and pause/resume.
  - Progress shown is only ever from a MATCHED result. "On section" needs that match to be fresh (at most 30 s old on the boot-elapsed clock) with no gap or rejection since. Every other state shows the distance dimmed and marked "last matched".
  - Details: "position along the section, not distance walked"; last fix age and accuracy (68%); course (true, from GNSS movement) separate from the compass (magnetic); GNSS height labelled "above the WGS84 ellipsoid, not sea level"; elevation "Unknown: this track has no verified elevation data".
  - The profile cursor appears only when every section vertex has a verified height of one datum, which is never the case for the current fixture.
  - The notification and the strip use one status and trust rule (`FollowStatusRules`) and one wording (`FollowText`); see the review correction below.
- **Layout.** In wide, short windows (landscape, at least 600 dp wide) the plate becomes a 400 dp left column. Map insets, the crosshair, the controls and the credit chip follow it, so the map keeps its full height. Rotation does not recreate the Activity (`configChanges`), so state survives. Back closes layers, confirmations and the section picker.

## Validation

Environment: JDK 21 at `$HOME/.local/share/bushline/jdk21`, SDK at `$HOME/Android/Sdk`. Gradle, Kotlin, AGP and SDK pins are unchanged; no SDK packages were installed. All builds used `--max-workers=6 -Pkotlin.incremental=false -Pkotlin.compiler.execution.strategy=in-process`, run one at a time.

```sh
./gradlew :shared:allTests :androidApp:testDebugUnitTest :androidApp:lintDebug :androidApp:assembleDebug
ANDROID_SERIAL=emulator-5554 ./gradlew :androidApp:connectedDebugAndroidTest
```

Final results on the final code:

- `:shared:allTests`: 34 JVM and 33 Android-host tests pass (shared code unchanged).
- `:androidApp:testDebugUnitTest`: **82 pass**, up from 52.
- Lint passes. Its only findings are the 2 existing `UsableSpace` warnings in `download/DownloadStore.kt`.
- `assembleDebug` succeeds.
- `connectedDebugAndroidTest` on Bushline_Test (Pixel 6a, Android 16): **24 of 24 pass**, up from 13.
  - An earlier full run had one environmental failure: `UiAutomationService already registered`. The device tool's snapshot helper was holding UiAutomation while the test tried to grant permissions. The clean full run above came after closing the device session.

New host tests:

- **`PackRepositoryTest`** runs against a fake server that follows the documented 200/206/If-Range/ETag contract. It covers:
  - download and verify, show on map, then delete, with files freed only after the map handle is released;
  - pause, store recreation (standing in for process death), paused state with no automatic request, and explicit resume;
  - cancel keeping the partial until discard;
  - an unreachable-server message, then retry;
  - a corrupt update keeping the shown revision, then a good update replacing it with the old objects freed after release;
  - an unsupported pack listed but never fetched;
  - no server configured;
  - origin validation.
- **`PackCoverageTest`:** an L-shape is not its bbox; holes; unknown coverage; the real fixture's Topo crop stops before the bbox's east edge; the real manifest is READY.
- **`RenderBindingTest`:** tested hashes render despite `integrationReady: false`; untested bytes do not; a wrong schema or missing glyphs are reported.
- **`SessionStoreTest`:** matched progress; stale tokens after pause; mock and poor-accuracy rejection; recovery after process death as PAUSED with the gap and journal order START, FIX, GAP, PAUSE, RESUME, FIX, STOP; reboot recorded as REBOOT; silence gives LOST_FIX; the pointer cannot escape its directory.
- **`SectionChoiceTest`:** one source part with its identity; DOC Z not carried as elevation; clamping; reverse order; feeds `SectionProgress` unchanged; end naming.
- **`LiveTextTest`:** permission, provider and freshness wording; notification and strip agree.
- **`StoreReadersTest`:** the two read-only store accessors.
- **`AlidadeStyleTest`** was updated: polygon mask, network-reference guard, accuracy-circle scale.

New and updated instrumentation tests:

- **`PackDownloadEndToEndTest`**, through the real Packs UI. `LoopbackPackServer` is test-only and serves the APK's staged, verified Anchorage objects and a hosted manifest built per `docs/backend.md`. The test runs: Check for packs → confirm download → pause past 15% → resume → install → show on map → the map reads from `pack-store/objects` and renders features → delete → back to the included map → unique bytes 0 after the view is torn down.
  - The server trace shows the resume used `Range: bytes=1245184-`.
  - This shows the client works; it is **not** evidence that a production server exists.
- **`TrackingServiceTest`:** Follow → Start following runs the real foreground service. The notification reads "Following …" with Pause/End; Pause gives "Recording paused …" with Resume and releases location; Resume; End removes the notification. The journal reads START, PAUSE(PAUSED), RESUME, STOP, with `routeId` and `part-1` kept.
- **`ManifestGuaranteesTest`:**
  - the installed APK requests INTERNET, fine/coarse location, FGS, FGS_LOCATION and notifications;
  - it does not request background location, `WAKE_LOCK`, Wi-Fi state, boot receivers or data-sync FGS;
  - the service is private and typed location;
  - the default build has no origin.
- **`LiveChromeTest`:**
  - stale and off-route states never claim current progress;
  - ellipsoidal height, course and part flags are shown;
  - the Packs tab with no server;
  - the Sky plot from a test-only snapshot;
  - the compass kept apart from map rotation;
  - the picker's parts and directions;
  - 48 dp targets on every new surface. This caught a real 44.6 dp follow-summary target, which is now fixed.
- **`OfflineMapSmokeTest`** now runs with MapLibre disconnected and asserts that features were rendered.
- **`ChromeSemanticsTest`** was updated: coverage polygon and the new Sky title.
- `MapScaleTest` still measures 499.44 m for a 500 m ruler interval at pixel ratio 2.625. `MapSpaceTest` measures 70.6% unobstructed map in explore.

**Visual check on the emulator.** It used the device tool and its `agent-device` command; `adb` was used only for installs, logs and `dumpsys`. The screenshot bridge worked this time. I looked at:

- explore at peek;
- the locate permission dialog and the honest "approx" state after choosing Approximate;
- the precise fix (±5 m) with the marker centred;
- live Sky with the emulator's real `GnssStatus`: 6 GPS reported, 0 used, all at 0°/000°. That is the emulator's synthetic data, shown as reported;
- the section picker on the 5-part Anchorage Access Tracks;
- following part 4: Off route in the bay, then On section, 652 m left, 332 of 984 m, after moving the emulator position onto the part;
- continued recording while backgrounded (status updated off route), with the notification text matching the strip;
- process death by reinstall: recovered PAUSED with the explanation, then Resume with the notification request;
- landscape before and after the side-plate fix;
- the Packs tab with no server.

The visual review found and led to these fixes:

- the crosshair hid the position dot;
- choosing Approximate showed "off";
- after "don't ask again", "Allow precise location" was a dead button (it now opens Settings);
- `POST_NOTIFICATIONS` was never requested when location was already granted, so the recording notification was invisible;
- the landscape plate covered about 60% of the map;
- a doubled full stop in a description, "Gps" capitalisation and the sky-plot label overlap.

## Remaining gates (not claimed)

- **Server:** no public pack server is deployed; production downloads stay unavailable until one is and `bushline.packOrigin` is set. Live CDN Range/ETag behaviour and the backend's public-release licence gates remain as in `docs/backend.md`, `docs/imagery-streaming.md` and `docs/nas-hosting-assessment.md`.
- **Background downloads:** transfers run while the app process lives. There is no background-transfer guarantee (no data-sync FGS or user-initiated job); after process death a job resumes only when the user asks.
- **Renderer readiness:** this is an allowlist of tested render inputs. New packs need a cold offline render test before their hashes are added. A future in-app render check could replace it. MapLibre's native file-request lifetime after `onDestroy` was not traced; lease release follows view destruction, and unlink is safe on Android for any straggler read.
- **Hardware:**
  - real GNSS reception, used-in-fix behaviour and accuracy;
  - magnetometer calibration and interference on a real compass (the emulator's rotation vector was not exercised visually);
  - screen-off delivery, Doze, OEM kills, reboot recovery on a device;
  - behaviour on the minimum supported Android 16 (API 36);
  - permission revocation while recording. Revoking kills the process, so instrumentation cannot test it; recovery covers the result, and the denial paths are host-tested;
  - physical storage failure and ENOSPC.
- **Battery:** no measurements. 5 s / 3 m is a request intent, not a saving.
- **Not built:** true-north compass correction, DEM elevation and profile cursors with data, heading-up map, quick custom routes, multi-record itineraries, and 3D terrain.

## Review correction: notification and strip agreement (2026-11-01)

Sloop round 1 confirmed a P2: the notification ignored gaps and fix age, so after a match it could keep saying "On section" while the strip said "No recent fix". The notification also gave non-matched remaining distances without saying they were the last match. Fixed in the presentation code. The parent's other two P2 corrections (PAUSED published only after a successful guarded pause and flush; the service finishing when an attached session becomes STOPPED) are preserved and were not duplicated.

- **One rule.**
  - The new `tracking/FollowStatus.kt` holds `FollowStatusRules.of(ui, now)`, used by both the strip and the notification.
  - Its precedence is: problem → Stopped; Ended; Paused; gap (Location off for `PROVIDER_DISABLED`, Location not allowed for `PERMISSION_LOST`, otherwise No recent fix); Waiting for GNSS when the run has no status or fix yet; fix rejection (mock, poor accuracy, unknown accuracy); No recent fix when the fix is older than `FixPolicy().maxAgeNanos` (30 s); then the projection status.
  - Only a fresh, gap-free MATCHED result is `trusted`.
  - Unknown age (no clock reading, or a fix from another boot) is never trusted.
  - `LiveUi.isFresh` now delegates to the same rule; the private copy in `FollowPanel` was removed.
- **Shared wording.** `FollowText.remaining` returns "N left" only when trusted, otherwise "last matched N left". The notification reads, for example, "No recent fix · last matched 650 m left", "Paused · last matched …" or "Waiting for GNSS · last matched …".
  - The strip dims the distance and shows "last matched · X of Y" under the same condition, and its spoken summary says the same.
- **Silence with no new fix.**
  - After posting a fresh position classification, `TrackingService` schedules one refresh for the instant that fix turns 30 s old (`FollowStatusRules.nanosUntilStale`). This includes off-route, ambiguous and discontinuity states as well as matched positions. At most one is pending and it is cancelled on any state change or finish. Paused/stopped, problem, gap, rejection, waiting, unknown-clock and already-stale states need no age refresh.
  - There is no wake lock or polling. A sleeping CPU may deliver the refresh late, never early.
  - The strip follows its existing 2 s foreground ticker. The durable 35 s `LOST_FIX` gap in `SessionStore` is unchanged.
- **Resume and recovery.** `SessionStore.resume` clears the UI's `status`, `rejection` and `lastGap` for the new run. The old match stays only as "last matched" until the run's first fix. A recovered session reopens paused and its notification says "Paused · last matched …". Journal records and failure cleanup are unchanged. Location is not requested while paused.

Validation on the final code (JDK 21, with the same Gradle flags as above):

- `:androidApp:testDebugUnitTest`: **89 pass**, 0 failures. That is 82 before, the parent's failed-pause regression and six new tests, plus updates to existing coverage:
  - `FollowStatusTest` (5): trusted fresh match; exactly 30 s still fresh and 1 ns later stale, with the one-time refresh deadline; gaps and rejections override a young fix; unknown age or another boot is untrusted; off-route, ambiguous, paused and waiting all qualify the distance;
  - `SessionStoreTest.resumeRecoveryAndGapsNeverLeaveAnOldMatchTrusted`: the real store through gap, pause, resume (waiting), a new trusted fix, then recovery as paused;
  - `LiveTextTest`: the notification wording updated, plus strip freshness at 30 s and 31 s from the same rule.
- `:androidApp:lintDebug` and `:androidApp:assembleDebug` pass. Lint reports only the 2 existing `UsableSpace` warnings.
- `connectedDebugAndroidTest` on emulator-5554, limited to the affected classes `TrackingServiceTest` and `LiveChromeTest`: **9 of 9 pass**.
  - New `TrackingServiceTest.aMatchGoesStaleInNotificationAndStripWithNoFurtherFixes`:
    - it injects one real-store fix aged 24 s, with the emulator GPS sink detached (test only);
    - it requires the notification "On section · …" and the strip pill ON SECTION;
    - then, with no further fix, both must change: the notification to "No recent fix · last matched …" and the strip to NO RECENT FIX with "last matched ·";
    - this must happen while `fixCount` is still 1 and `lastGap` is still null, which proves the change came from the fix's age and not the 35 s loss gap. The old code fails this test.
  - `LiveChromeTest` now asserts the visible "last matched ·" qualifier in the stale and off-route strips.
  - The parent's `journalFailure…` test and the pause/resume/end flow still pass.
- Not rerun because they are unaffected: shared tests and the pack, map and manifest instrumentation classes. No visual check was needed for this wording and dimming change; the strip assertions run on the device.

### Follow-up: non-matched freshness scheduling

Round-two review found that OFF_ROUTE, AMBIGUOUS and DISCONTINUITY labels also change at the freshness boundary, but only MATCHED scheduled the refresh. The scheduling rule now covers every active, fresh projection classification whose label depends on age. Static states (paused/stopped, failure, gap, rejection, waiting, unknown clock or already stale) remain unscheduled. This changes timer eligibility only; Opus's wording, layout and last-matched distance qualification remain unchanged.

The new host regression failed against the previous rule at OFF_ROUTE. All 91 app host tests, lint and debug build now pass; only the same two lint warnings remain. Ten tests in the affected `TrackingServiceTest` and `LiveChromeTest` device classes pass. The silence test now covers both a matched fix and an off-route fix after a prior match, asserting that notification and strip both become stale without a new fix and before the 35-second durable gap timer. Unaffected shared and other device suites were not repeated.

## Changed files

Shared module and root Gradle files: **no changes**. `androidApp/build.gradle.kts` gained the `bushline.packOrigin` BuildConfig field and `kotlinx-serialization-json` as an app dependency (it was test-only before).

- **New in `androidApp/src/main`:**
  - `AppGraph.kt`;
  - `pack/`: `PackCoverage`, `RenderBinding`, `PackServer`, `MapPackHandle`, `LibraryState`, `PackRepository`;
  - `tracking/`: `SectionChoice`, `SessionStore`, `LocationHub`, `CompassHub`, `TrackingService`, `RecordingNotification`, `FollowStatus` (review correction);
  - `shell/`: `Live`, `LiveText`, `ShellLayout`;
  - `panels/`: `FollowPanel`, `SectionPicker`, `SkyPlot`, `PackRows`, `CreditsPanel`;
  - `res/drawable/ic_stat_record.xml`, `res/xml/network_security_config.xml`;
  - `src/debug/res/xml/network_security_config.xml`.
- **Modified:**
  - `AndroidManifest.xml`, `BushlineApplication.kt`, `assets/style/alidade.json`;
  - `pack/FixtureInstaller`, `pack/InstalledPack`;
  - `download/DownloadStore`: two read-only accessors, `durableBytes` and `installedManifest`; transfer and install semantics unchanged;
  - `map/MapHost`, `map/AlidadeStyle`;
  - `shell/`: `ShellState`, `ShellViewModel`, `BushlineScreen`, `Chrome`, `Instruments`, `LayersPanel`;
  - `panels/`: `ExplorePanel`, `PacksPanel`, `RoutesPanel`, `SkyPanel`, `ProfileChart`;
  - `theme/Icons`.
- **Tests:**
  - new host tests: `pack/PackFixtures`, `PackRepositoryTest`, `PackCoverageTest`, `RenderBindingTest`, `tracking/SessionStoreTest`, `SectionChoiceTest`, `FollowStatusTest`, `shell/LiveTextTest`, `download/StoreReadersTest`; updated `AlidadeStyleTest`;
  - new instrumentation tests: `LoopbackPackServer`, `PackDownloadEndToEndTest`, `RenderProbe`, `TrackingServiceTest`, `ManifestGuaranteesTest`, `LiveChromeTest`, `TestPacks`; updated `OfflineMapSmokeTest`, `ChromeSemanticsTest`.

All source files stay under 400 lines; the largest is `DownloadStore.kt` at 289.
