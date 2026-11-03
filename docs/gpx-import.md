# GPX import (W5)

People bring their own hikes in from Files, a browser download, email, Strava, Garmin, Gaia, AllTrails and so on. They preview the file, then save it into Yours. Branch `t3/gpx-import`. Review ledger: [gpx-import-review.md](gpx-import-review.md).

## What an import becomes

| In the file | In Bushline | Why |
| --- | --- | --- |
| `trk` (each `trkseg`) | A **Route**. Each segment is one leg of the new kind `IMPORTED`, the polyline exactly as given. | A Route is "a line you keep and can follow". Imported legs are drawn solid like a path, because they are someone's real line, and they are never re-routed. Toggling "Follow tracks" while editing leaves them alone. |
| Gap between segments | A `STRAIGHT` leg between them, drawn dashed | This is the app's existing honest mark for "not a path". On export it becomes a segment break again, not a line. |
| `rte` / `rtept` | A Route with one `IMPORTED` leg | Planners write dense routes as `rte`. Treating every `rtept` as a numbered waypoint would put thousands of circles on the map. |
| `wpt` | A **Place** (`desc`, else `cmt`, becomes its note) | Places are "points you kept". |
| `ele`, `time` | Kept on each point (`Pt.ele`, `Pt.t`) | Heights give a profile on the route page; times give "Recorded" and go back out on export. Neither is filled in where the file had none. |
| Several tracks | One route each by default, or **Join into one route** in file order | A multi-day trip often arrives as one track per day. |

A **timed track stays a Route with recorded times. It is not a Walk.** A Walk is read from a `.btrack` journal of Bushline's own sensors: boot-clock times, accuracy, and gap and pause records. Nothing in a GPX file can honestly fill those, so writing one would fake a Bushline recording. The route page shows "Recorded: Sun 4 Jan, 07:45–11:31 · 3 h 45 min" under **Imported**, alongside the file name, the creator app and when it was imported. The Walks filter stays Bushline's own recordings only.

Exported route points carry `<type>Route point</type>`. Importing a Bushline export back therefore does not offer its numbered points as places by default. Lines and places already in Yours (same imported segments, or same name within 1 m) start unticked.

## Entry points

- **Open with / Share.** `GpxReceiverActivity` is a translucent, `noHistory` trampoline for `VIEW`, `SEND` and `SEND_MULTIPLE`.
  - Types: `application/gpx+xml`, `application/x-gpx+xml`, `application/gpx`, `application/xml`, `text/xml` and `application/octet-stream`, on content URIs.
  - A vague type is also accepted when the path ends in `.gpx`. Android's path matcher needs one pattern per extra dot; up to four are covered.
  - Files on the test emulator label every `.gpx` "BIN file" (`application/octet-stream`), so that type is needed.
- It reads the files while it certainly holds the sender's grant, then starts `MainActivity` with `NEW_TASK | CLEAR_TOP | SINGLE_TOP`. Bushline's own task comes forward: `onNewIntent` if it is running, `onCreate` if not. The receiver itself never shows UI.
- `MainActivity` opens only session ids `GpxInbox` handed out, so a forged intent does nothing. A recreated activity doesn't re-open an import.
- **Library → Routes → Import GPX** uses the system picker (`OpenMultipleDocuments`) with the same types.
- **Import GPX** registers its result in `MainActivity`, so a pick still arrives if Bushline is killed while the picker is open.
- Up to 20 files per share are read; past that the page says how many were left out.
- One import holds at most 50 MiB, 100,000 track and route points, 200 tracks and routes, 200 track segments and 5,000 waypoints across all its files. Files are parsed one at a time and their bytes dropped. A file past either budget is refused with a reason; the others still import.

## Reading (shared, pure Kotlin)

`shared/gpx`: `XmlScanner` (a byte-level pull scanner), `GpxReader` (GPX 1.0 and 1.1 by local names, so prefixes and namespaces don't matter), `GpxProblem` and `ImportDraft`.

- **Hardening.**
  - Any `<!DOCTYPE` is refused before an entity can be read; that covers billion laughs and external entities.
  - Only the five predefined entities and numeric references are expanded. Others stay as written.
  - Limits: depth 64, 25 MiB per file (also checked from `OpenableColumns.SIZE` before reading), 100,000 track and route points, 200 tracks and routes, 200 track segments, 5,000 waypoints, 4,000 characters per text field or attribute.
  - Limits fail honestly. The one exception is a text field or attribute (name, description, creator) longer than 4,000 characters: it is cut, and ends in "…".
- **Robustness.**
  - Extensions and unknown elements are skipped.
  - UTF-8, UTF-16 with a BOM, and Latin-1/Windows-1252 are read.
  - Points without usable coordinates, `0,0` fixes, and empty or one-point segments are dropped and counted ("Left out").
- **Errors** name what the file is when it isn't GPX: FIT, zip/KMZ, gzip, KML, TCX, a web page, JSON.
- Numbers and times are parsed without regexes. Kotlin's `toDoubleOrNull` screens strings with a regex, and on Android's regex engine that dominated a big parse.

## Library compatibility

`LegMode.IMPORTED` and the optional `ele`, `t` and `imported` fields are additive. Existing `library.json` files read unchanged, and absent fields are never written. A build from before this change cannot decode a library that holds an imported route: it reports the library as unreadable and never overwrites it. Downgrades aren't supported, so `schemaVersion` stays 1; bumping it would give the same refusal.

## Editing an imported route

Edit keeps imported legs as they are. Points that end an imported leg can't be removed, and Undo stops at them: either would replace the imported line with a straight one. The dashed gap between two imported legs stays a gap whatever "Follow tracks" says. New points added before or after still route as usual.

## Following an imported route

Follow guides one part at a time: the part the walker is on or nearest to, else the first. Within 50 m of a part's end (and not also of its start, as on a loop), the next part is taken. A gap between parts is never followed, and the route page says so. The elevation profile is drawn part after part, with nothing counted between them. A followed part carries at most 20,000 vertices, because the recording journal stores the section in one record (4 MiB, about 66 bytes per vertex). Longer parts are simplified with Douglas–Peucker, the tolerance doubling from 0.5 m until they fit. On the emulator, following the 90,000-point import wrote a 64 KB journal start. Fix-processing cost per vertex has not been measured on a phone.

## Open issues

- Editing a route that joins two imported lines with identical end points can swap one line for the other: the plan keys kept legs by their ends.
- A large route's map overlay is built on the main thread: in full once per route, then only for legs that change while editing. Not measured on a phone.
- The Home list and the places overlay redraw every saved place; many thousands of imported places will cost frame time. Not measured.
- Imported geometry lives in `library.json`, capped at 300,000 points held (about 20 MB, extrapolated from 6 MB per 90,000 points). Reading and writing a library that size is not measured on a phone. Per-route files would remove the cap.
- Importing Bushline's own export of a planned route turns its dashed straight legs into solid imported lines. The geometry is exact, but the "not a path" mark is lost.
- Release-build parse timing comes from the R8 `benchmark` variant on the emulator only.

## Preview page

`Route.ImportGpx(id)`, a page in the sheet:

- **Header:** a "GPX file" kicker, the name, and a one-line summary ("1 track · 1 place · 5.14 km").
- **Actions:** Save to Yours, Discard, and Show it all.
- **Name** (editable) when the result is one route.
- **Tracks/Routes** rows: kind, parts, height range, day, length, and a tick. **Join into one route** appears when two or more lines are kept.
- **Places** rows with an "All n places" tri-state tick.
- **From the file:** file and size, creator, heights, recorded span, and what was left out. Notes explain that lines aren't snapped, that gaps are dashed, and why it isn't a Walk.
- **On the map:** kept lines in route ink (gaps dashed) and places as open rings until saved, built off the main thread.
- A file that can't be read gets a page that says why for each file, with Choose another file and Close.

Saving writes everything in one library update. Save is refused, with the reason, if Yours would then hold more than 300,000 imported points: they all live in `library.json`, which is read at every start and rewritten on every change. One route or one place then opens its page; several things open the Library list for their kind (Routes, or Places when only places were saved), newest first.

## Round trip

`Exchange.routeGpx` now writes `ele` and `time` where points have them, and seven decimal places (about 1 cm). Each imported leg goes out as its own `trkseg`; the dashed leg between two of them is a segment break, not a line. Tests:

- export → import → export is byte-identical for the Garmin, Strava, route-only and messy samples, including sub-second times;
- an imported Garmin track exports the original segments exactly;
- a planned route comes back with its geometry within 1e-7°.

## Measured (emulator `Bushline_DevServer`, Android 16; debug build unless stated)

| What | Result |
| --- | --- |
| Parse a 12.4 MB, 90,000-point timed track with extensions | 6,108 ms with regex number and time parsing. After the fix: 2,189 ms cold, then 1,877 and 1,647 ms in the same process (JIT warming). Building the draft took 80–338 ms more. |
| Same file on the JVM host (unit-test harness) | 50,000 points / 7 MB parse in 72 ms; 200,000 points / 20 MB in 269 ms |
| Save that track | 661–791 ms on the library thread; `library.json` became 6.06 MB |
| Library JSON on the host, 200,000 points | 14 MB, encode 98 ms, decode 110 ms. This set the 100,000-point cap. |
| Small files (1–2.6 kB) | parse 4–35 ms |
| Map panning on Home with and without the 90,000-point route in Yours | Inconclusive. This emulator shows 77–95 % janky frames either way (software GPU); samples with the route were sometimes better than without. |
| Same 90,000-point file on the R8 `benchmark` build (non-debuggable), parse and draft together | 1,054, 1,026 and 672 ms over three imports in one process |
| Import, save, force-stop, reopen on the `benchmark` build | The route reads back with its imported facts, so the serializers survive R8 |

## Device evidence

- Intents: `GpxIntentsTest` (4 tests) passed on the emulator. It covers VIEW, SEND and SEND_MULTIPLE for every type; vague types with `.gpx` paths including multi-dot names; no offer for text, images or PDF; and forged session ids ignored.
- Flows driven by hand on the emulator:
  - Files → Open with → Bushline from a cold start (the 12.4 MB file);
  - Files → Share → Bushline while running and from a cold start;
  - Library → Routes → Import GPX with two files selected (merged preview);
  - three broken files: DTD, malformed and FIT messages;
  - save → route page with "as imported" leg, a profile from file heights, and Imported facts.

## Camera fix found on the way

`MapCommand.Frame` used `newLatLngBounds(bounds, 24)`, which replaces the camera padding, so every frame in the app centred on the whole screen and put its box partly under the sheet. Frames now fit inside the current padding with a density-aware margin; the bottom margin clears the ruler and credit line. A box framed just before the sheet settles is fitted again when the padding changes, unless the person has moved the map since.
