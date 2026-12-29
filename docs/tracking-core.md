# Following a line and recording a walk

On Android the camera follows the next fresh fix when a walk starts or the user resumes in the app. Panning releases the camera and leaves recording active. Tap the location button to follow again. See [routes and recordings](field-performance.md#routes-and-recordings) for the section search and journal checks.

You can start a walk on the map, or open a DOC track, a saved route or a past walk and choose **Follow**. Follow also records where you actually went. Pick one continuous piece, change direction with **Other way**, and drag either end under **Only part of the way** to shorten the walk. The left thumb is the start in the chosen direction. The distance and warnings refer to that stretch.

Android records through a foreground service. Controls are available in the app and the recording notification. On the web, keep the page visible. Web recording pauses when hidden, and web Follow and Record are separate tools.

## What the distances mean

- **Walked** adds the distances between consecutive accepted observations in the same run. Pauses, missing positions and restarts split the line. No distance is added across a gap.
- **Remaining** follows the selected path from the last trusted match in the chosen direction. Walking backwards can increase it. The UI keeps the last known match when the next position is uncertain.
- **Off route** measures separation from the selected stretch. A position close to multiple branches can be ambiguous. After a detour the walk is matched again as soon as the line is in reach. If two parts of the line run side by side there, or a position is too far along the line to have been walked to in the two minutes since the last match, the app asks instead. **Match here** clears the previous anchor and takes the nearest part.
- Straight sections are dashed. The warning for a marked closure comes from the route data. Either warning can apply to part of a line. Trimming away that part removes its warning.

## Geometry and matching

`SectionDefinition` freezes the route ID, revision, part ID, original vertices, starting and ending distances, direction and marked intervals. Its distances always increase from the recorded start. A reverse journey changes the order of travel. Independent parts remain separate. The local projection unwraps longitude over the date line and excludes vertices at or beyond 85° latitude. Long steps over 20 km need intermediate vertices.

`SavedLine` prepares the piece off the UI thread. The 112,000-vertex recording limit accommodates a normal 100,000-point GPX with room for intermediate points. Larger pieces can use a reduced copy for Follow. The app discloses this in the preview. It leaves the original file geometry in the Library. A piece that still exceeds the limit after splitting long steps is unavailable for following.

The preview indexes distances once. It can discard intermediate display vertices within a half-metre tolerance on long lines. Both ends of every marked stretch and both user-selected endpoints come from the full distance index. Drawing and trimming never feed their reduced vertices back into matching or the height profile.

`TrackSection` validates and snapshots one part. `SectionSearch` groups its segments into blocks of 64 and uses a lower bound on distance to avoid projecting distant groups. `SectionProgress.update` keeps the original segment index, fraction, position, distance along the original and travel-direction distances. It only accepts a candidate for `MATCHED`. Other outcomes are `OFF_ROUTE`, `AMBIGUOUS`, `DISCONTINUITY` and `REJECTED_FIX`. An interpolated height requires both endpoint heights in the same datum.

The default matching policy uses a corridor of 30 m plus reported accuracy, a 20 m branch separation, a 4 m/s continuity limit with both accuracy radii, and a 120 s continuity horizon. These values are application settings. They do not measure field accuracy.

A line can cross itself, turn back on itself or go round twice, so a position is judged by the last match, the anchor:

- **Up to 120 s after it**, only what could be walked to since, at 4 m/s, counts. Anything else is `DISCONTINUITY`.
- **After that**, usually on the way back from a detour, the anchor still picks between two passes when only one of them could be walked to. When none could, all of them count. A match then also needs every other pass that counts to be a corridor's width farther away, or the outer of two legs side by side would be taken by whoever comes back across it, and kept. A pass the anchor ruled out only has to be farther away by the reported accuracy, because a short cut may have led to it. Until then the status is `DISCONTINUITY` and **Match here** is offered.
- **Without one**, at the start, after a gap or pause, after a restart of the phone and after **Match here**, all passes in the corridor count.

In all three, passes too close together to tell apart are `AMBIGUOUS`. A line that lies exactly on itself, such as a planned route out and back, stays so except at its turn. One stray position on the line during a detour becomes the anchor and can delay the next match by up to 120 s.

## Android position and heading

- `LocationHub` shares requests between the visible map, the satellite page and the recorder. It needs precise location. The map can use the fused provider. Tapping Locate follows the position at high accuracy. Panning the map releases the camera and allows balanced power. Recording and satellite diagnostics request GNSS. Only the satellite page requests satellite status.
- `AndroidLocationSource` requests a fix every 5 s, with no least distance: with one, Android says nothing while you rest, and a rest looks like a lost position. Actual delivery depends on the provider and OS. A registered listener can still be waiting for its first usable position. Satellite counts describe the last status callback, independent of the last position.
- `FixPolicy` checks boot identity, elapsed time, ordering and reported precision. By default it rejects mocks, missing accuracy, estimates over 50 m and positions older than 30 s. Wall time is metadata. The display can show a poor estimate with uncertainty even when it cannot be recorded.
- A move faster than 15 m/s after allowing for both accuracy radii starts a new run with a `POSITION_JUMP` record. The previous trusted progress anchor survives. A spike and the return to the trail must not create a fictitious round trip.
- `AndroidOrientationSource` reads the rotation vector and accounts for display rotation. `TrueNorth` adds Android's geomagnetic declination at the position or map centre to align magnetic heading with the map. Heading accuracy and the course reported by GPS are separate readings.

## Session ownership and storage

`TrackingService` owns an active session. `SessionStore` serializes commands on a dedicated dispatcher. It captures the callback token when attaching each sensor run. Pausing or stopping invalidates the token so late callbacks are ignored. The paused service can resume from the notification without holding the recording location request. A stopped session is final.

`RouteSessionRecorder` writes a private UUID-named `.btrack` file under `noBackupFilesDir/recordings`. A walk without a planned route omits the section and the progress policy. An accepted fix can still have no matched progress. Quality failures and prolonged silence create explicit gaps. An out-of-order callback alone leaves the run intact.

A fix within 3 m of the last recorded one is a rest. It shows that positions still come, so the run, the match along the route and the status stay as they are, and it is neither written nor measured. In the journal a rest is only a longer time between two positions of one run. The map holds its dot in the same way, with the accuracy of the latest fix.

Each journal frame has a big-endian 32-bit byte count, a payload of at most 4 MiB and a big-endian CRC32 of that payload. Sequence numbers start at zero. Payloads may be mixed.

| Payload | Contents |
| --- | --- |
| UTF-8 JSON | Schema 1 session records, including legacy journals and unsupported compact field combinations |
| `BSC1` | A Follow start with JSON metadata, marked intervals and lossless coordinate blocks of up to 1,024 vertices |
| `BFX1` | A position, its clocks, optional sensor values and optional match. Session and boot identifiers come from START or RESUME. Each position is independent of earlier positions. |

The Library verifies checksums and can skip the planned line in a finished walk. A small `.bwi` preview index keeps long recordings out of list queries. The underlying journal remains authoritative. Old JSON-only readers cannot read the binary records. Export GPX before moving data to an older app.

State changes, gaps and oversized records sync immediately. Other writes are grouped up to eight records, 64 KiB or five seconds while the process can run. A write or sync failure stops collection. Recovery takes an exclusive file lock, validates schema, sequence and checksums, truncates a physically incomplete final frame and reopens an unfinished recording **paused**. If it is ended without being carried on, the saved walk ends with its last position: the Library reads that from the restart in the journal, which itself keeps the time it was ended. A damaged complete frame is an error. Recovery leaves it intact.

## Verification

Run the host tests with `./gradlew :shared:allTests :androidApp:testDebugUnitTest`. The Android instrumented suites include `TrackingServiceTest`, `LiveChromeTest` and opt-in `ProgressPerformanceTest` and `RecordingPerformanceTest`. The latter use synthetic observations without reading the phone's physical position.

Host tests cover geometry, uncertainty, jumps, rests, stale fixes, mixed journals, incomplete writes, corruption and locking. Emulator checks cover starting, pausing, movement, recovery after process death and returning to the Library. These checks do not establish battery life, screen-off delivery on every phone, field accuracy, magnetometer reliability or survival of a sudden power loss.

## What a rest costs, 2026-12-30

Counted as [the recording's notification](app-performance.md#what-the-app-does-while-nothing-is-asked-of-it-2026-12-29) was: an Android 16 emulator, the shrunk `benchmark` build, main `a4915b26` against the change, screen off, a position fed once a second, walking at 1.2 m/s and then resting within 1.5 m of one place. Two rounds in turns, a minute each; a rest has two windows a round. The host's load was 3 to 18.

| Recording, screen off, a minute | Walking, before | Walking, after | Resting, before | Resting, after |
| --- | --- | --- | --- | --- |
| Wake-ups of all the app's threads | 92, 95 | 100, 103 | 14, 20 while the loss was noted, then 4 | 53 to 65 |
| of these its main thread | 24 | 24 | 6, 7, then 0 | 21 to 25 |
| CPU of the app | 10, 29 ms | 10 ms | 0 | 10 to 30 ms |
| Journal | 1.5 to 1.7 kB | 1.5 kB | 321 B for the false gap, then 0 | 0 |
| Notifications posted | 0 | 0 | 1, then 0 | 0 |

A rest costs about half of what walking does. The GPS does the same work either way: Android asks it for a fix every 5 s and applies a least distance only before it hands one to the app. Asking for one position when silence has lasted could save most of the 50 wake-ups, but it needs a timer, and those stand still while the phone sleeps. With the map in front a rest draws no more than the tick every two seconds did before, 31 and 33 frames a minute, and the map again only when the accuracy changes by a metre.

The false loss came 35 s into every rest. A true one, with the GPS service stopped, is still found 35 s after the last position, and one with location turned off at once. A rest of nearly six minutes, more than one of them in forced Doze, stayed one run. None of it has been read on a phone.
