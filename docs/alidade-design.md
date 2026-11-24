# Alidade design direction

The native app follows option 02 (Alidade), chosen from three HTML prototypes (removed 2026-11-01; see commit `e885570` and later history). This records the product model and the decisions behind the native app, as revised by the design pass of 2026-11-10 (see [Design pass](#design-pass-2026-11-10)).

## Product model

Bushline is for **your own hikes**. DOC tracks, huts and OSM paths are reference ink on the map, not the content of the app. The content is three things you make:

| Noun | What it is | Stored |
| --- | --- | --- |
| **Route** | Waypoints you placed and the legs between them, exactly as drawn | `library.json` |
| **Place** | A point you kept: a dropped pin, a hut, where you were | `library.json` |
| **Walk** | A recording, read straight from its journal; gaps stay gaps | `recordings/*.btrack` |

Together they are **Yours**. Home shows a few of them; the **Library** holds them all (see Navigation). User layers (below) live in the same library file. Everything is in no-backup storage, like the rest of Bushline's location data.

## Decisions

1. **The map is the app.** There are no tabs. A bottom sheet holds a back stack of pages over the map: things (route, place, walk, hut, track, pin) and tools (layers, Library and its lists, offline maps, position, about). Opening a thing replaces the open thing; back pops a page. New features add pages, not tabs.
2. **There is one way to draw a line: Plan.** Tap the map to add points. A leg follows the lines between its ends, and is otherwise straight and drawn dashed, so no one mistakes it for a path; the stretch from a point to the nearest line is dashed too. Measuring is a plan you don't keep, started by tapping the ruler on the sheet's edge. Following is a real switch on the Plan page, so it reads as a setting rather than a status. It reads "Follow tracks and roads" once the walking network is on the phone, and "Follow tracks" before, when only DOC's lines are followed.
3. **Legs route over a network, never across gaps.** The walking network, every LINZ road and track with DOC's names, categories and closures laid over it, is the network ([NETWORK.md](../toporender/NETWORK.md)). A tap snaps onto it within 35 m and a tapped hut within 75 m, off the main thread and in the order tapped; a snap that takes over 0.7 s leaves the point where it was tapped. A leg says what it runs over, longest first and in plain words ("4.10 km: 2.20 km track (Round the Mountain Track), 1.10 km road, 140 m straight"); road names are left out once there are more than two, so a town leg is not a list of streets. A plan or route says one short line each, only when it applies, that a route is unformed, that a vehicle track's access is not confirmed, and that a closed stretch was closed in DOC's data. Until the network is on the phone, and for legs routed before it, DOC track parts form the graph: consecutive vertices join, and a record's end within 12 m of another record joins it at a junction, measured to that record's line rather than only its vertices, and only where the end meets the line at 30° or more (a track ending beside a parallel one stays apart). Nothing further apart is bridged: in the national data, track ends cluster within 12 m of another record and occur at a flat background rate beyond it (W9, [performance.md](performance.md#route-snapping-evidence)). A tapped hut or campsite places its point on the nearest track within 75 m; the hut still names the route. OSM paths join the same graph when the server ships a routing graph per cell (backend follow-up).
4. **The instrument row is the compass.** Always on, and Bushline's signature piece: a compass needle button (left), the heading tape, and map layers (right). The tape is the map's bearing against true north; the phone's heading is an ochre lubber mark on the same tape, corrected with Android's World Magnetic Model declination for where you are (about +22° around Abel Tasman). The needle turns with the map; tapping it returns a turned map to north, or switches heading-up on and off. (The design pass tried hiding the tape while exploring; the owner kept it.)
5. **The ruler rides the sheet.** The sheet's top edge is a live scale ruler (the baseplate), with no separate drag pill. It is also the drag handle, and tapping it starts measuring.
6. **No GNSS button.** Accuracy is the circle around your dot on the map. Tapping the dot opens Position: grid reference, height against the ellipsoid, true heading with the declination stated, satellites, and Save / Share / Copy for "where I am".
7. **Everything can leave the app.** Places share as text with NZTM, lat/lon and a link; routes and walks export as GPX through the share sheet; every point has Copy. Search accepts pasted coordinates in lat/lon or NZTM.
8. **Bring your own map.** Layers lists *Your layers*: an XYZ tile URL (HTTPS, fetched live, never saved offline), or a picture of a map. The picture is held still on screen while you move the map under it until they match, then pinned by its four corners through the map's own projection. Precise multi-point georeferencing can come later; this already handles scans and sign boards.
9. **No coverage shading toggle.** Offline coverage matters when choosing downloads, so it is shown on Offline maps, not as a map overlay you must manage.
10. **Layer choices are real previews** of the current view in each basemap (MapLibre snapshots), not swatches. Topo is the exception: the snapshotter cannot draw its custom layer, so it shows a fixed patch of Topo in the printed maps' inks (contours, bush, a tarn, a track).
11. **Bring your own hikes.** A GPX file opened with or shared to Bushline is previewed on the map, then saved: tracks and routes become Routes whose legs are the file's own lines (solid, never re-routed), waypoints become Places. A timed track stays a Route that keeps its times; a Walk is only ever a Bushline recording. See [gpx-import.md](gpx-import.md).

## Navigation

Decided 2026-11-03 after the user opened the old menu page, called Library, and found a download manager, a GPS viewer and two licence pages, but none of their pins, routes or layers.

- **Home says what you can do.** Under search are four labelled starts, each one tap away: Plan a route, Record a walk, Offline maps and Library. They replaced two unlabelled icons (a route squiggle in a black circle and a books icon), and put offline maps, the app's core promise, on Home instead of three levels down. While search results are being read the starts give way to them. Record a walk was added on 2026-11-10 (see [Recording without a route](#recording-without-a-route)); following a route or DOC track also records one.
- **Library is where everything you own lives.** The Library start on Home opens it. *Yours* comes first: Routes, Places and Walks, each with a count. Then *Maps*: Your layers and Offline maps. Library is the name map apps already use for this, and it is what the user expected to find there.
- **Each kind opens to a list you can look after.** The lists can be searched and sorted by Recent or Nearby (distance from the map centre, 0 when the map is on the route). Tapping a row opens the thing and shows it on the map. The row's "⋯" menu holds Rename, Share and Delete. Delete has no confirmation step: the row turns into "Deleted … Undo" in place, for six seconds or longer if Android's "Time to take action" asks for more. With a screen reader on there is no timer, since focus is lost when the row changes; the delete then goes through on leaving the page, the next deletion, or the app going to the background. Nothing is removed until then, because a walk's journal or a layer's picture can't be put back. A deleted layer is switched off straight away; a deleted place keeps its pin until the undo passes. An empty list teaches how to make the first one: plan a route, long-press for a pin, record a walk (the Walks list has Record a walk, as the Routes list has Plan a route), add a layer.
- **Ways to add a route sit together.** The Routes list has Plan a route and Import GPX side by side. After saving several things from a GPX file, the Library list for their kind opens, newest first.
- **Home keeps search and a short Yours list**: up to five items, the ones around the map first (nearest first), then the most recent. "All N in Library" leads to the full lists. Home no longer has filter chips; managing things is the Library's job.
- **Your layers have a manager.** It can show or hide each layer, set its opacity, rename it, and delete it with undo. The Layers sheet keeps the quick switches and links to the manager. Reordering is left out: the map adds each layer once, so a new order would mean rebuilding the style for little gain.
- **Utilities sit last, as ordinary rows.** Under *Bushline*: Your position (also opened by tapping your position dot) and About Bushline. They used to be grey rows with no mark, which read as disabled.
- **One About page.** About Bushline gives the version, then *Map data and licences* (every release source, DOC, as on the old Sources & licences page), then *Open-source software* (the generated notices, MapLibre's bundled components, the Public Suffix List and the Noto Sans licence). Map data comes first because the credit line under the map opens this page. The separate Noto Sans and MapLibre lines on the old credits page are now covered by the software notices, which carry their full licences.

## Identity kept

- Colours are **Kōkōwai**: bark-brown ink `#2a211b` on near-neutral paper `#faf9f7`, with a red-ochre accent `#b5432a` (heading readout, compass mark, saved places). Chosen over bush-green/kōwhai and slate/teal options; the paper was de-tinted from the warmer first proposal. Position stays fix blue. DOC tracks are drawn in track red `#d8352a` (see *Track cartography*); the list mark (`Alidade.Track`) is the same red.
- The condensed display face and mono numerals.
- The heading tape bezel and the baseplate ruler, both always on and both doing real work (compass, measuring).
- Bark-ink route lines with white casing, like a route ruled onto a paper map; walks are fix blue.
- DOC huts are solid ink dots; DOC campsites are tents ruled in ink on paper beside them (added with the national data, see [release-map.md](release-map.md)).

## Track cartography

Redrawn 2026-11-10 after the owner found the DOC tracks ugly: a fat orange line on a white casing covered Topo50's own track linework, melted into its orange contours and roads, and turned whole regions into scribble at z9–11. Before/after pairs are in [screenshots/design-pass](screenshots/design-pass/). The calls, one reason each:

- **Hierarchy.** Your route or walk is loudest (bark ink on a white casing), a selected DOC track next, every other DOC track is quiet reference ink. The followed section is drawn at the plan's weight (ink 3→5 px, casing 6→10), not heavier.
- **Your route over the walking network** is drawn stretch by stretch with nothing new: on a line it is solid, off one it is the dashed straight treatment, and a closed stretch fades to 45 % as closed DOC tracks do, with its casing kept so it still reads as your route. A route (unformed) stays solid: a third pattern on your own line would blur "dashed is not a path", and the page says it is unformed.
- **DOC's lines are off on Topo until you turn them on** (added 2026-11-24 at the owner's request). 92 % of DOC's track length retraces a line Topo already prints, so on Topo they only doubled it. Aerial photos have no lines underneath, so they stay on there, and on OSM, whose paths have not been measured against DOC's. The switch on Layers says which default applies; once you set it, your choice holds on every basemap and is kept. A track you select (search, a hut's page, a route's page) is drawn whatever the switch says; hidden lines can't be tapped; huts and campsites are their own switches. DOC stays as search, track pages, names and closures.
- **Track red `#d8352a`, not orange.** Topo50 prints contours and roads in orange, so an orange track read as one more contour; red is the colour topo and DOC maps use for tracks and is still kōkōwai. It is 4.5:1 on paper. Labels use a darker `#9e2318`.
- **Three classes, as DOC and Topo50 draw them**, from `WEB_CATEGORY_TRACK` (2026-11-03 snapshot: Tramping track 1,423 records / 7,866 km, Walking track 981, Route 326 / 1,967 km, Great walk/easy tramping track 233, Short walk 227, Easy access 46, none 21):
  - *Formed walks*, solid: Easy access, Short walk, Walking track, Great walk/easy tramping track.
  - *Tramping tracks*, dashed: Tramping track, and records with no category, which claim no more than that.
  - *Routes*, dotted: unformed, at most poled or cairned.
- **Thin, with no casing on Topo50 or OSM.** 1.3 px where classes start (z11.5) to 3 px at z16. The casing hid Topo50's own black track symbol and labels and made every digitising kink in DOC's often script-made geometry obvious; a thin red line runs beside Topo50's symbol instead of over it.
- **One hairline at regional zoom.** Below z11.5 every class is the same solid 1–1.4 px line (`doc-track-overview`): dashes and dots at that scale are noise, and the job there is "where are the tracks", not "what kind".
- **A paper edge on aerial only** (`doc-track-halo`, 75 % paper, about 1 px each side). Photos have no paper to read red against, on dark bush or pale sand; the drawn basemaps do.
- **Closed tracks fade** (`USER_STATUS` CLSD, 141 records) to 45 % and their label says "(closed)", so a closure shows before the page is opened.
- **Selected track**: solid red 1.8→4.4 px on a paper casing, whatever its class. It replaces a near-black 9 px casing that was heavier than the user's own route.
- **Labels** start at z12.5, 10 px, set just off the line and spaced 400 px apart, so a name sits beside the track rather than on it.
- **Huts and campsites recede to match**: hut dots 2.6→5.5 px radius with a 1–1.5 px paper ring (were 4→7 with 2 px white), labels 10.5→12 px; tents from z10 (were z9) at 0.5→0.85 size.
- **Tapping is unchanged in feel**: `MapCamera.hitTest` searches a 44 dp box, so a 1 px hairline or a dotted route taps as easily as the old line. Huts and campsites still win over tracks inside that box.

## Sheet behaviour

- Three detents sized to content: Peek is the page's summary (`PeekArea`), Half caps at 50 % of the screen, Full fits the content up to the status bar. Short pages simply have fewer detents.
- Dragging inside a page moves the sheet first, then scrolls (nested scroll hand-off); flings move one detent.
- Map padding follows the settled sheet without moving the map: the camera target shifts to the new visible centre.
- Locate and the credit line ride the sheet's top edge and fade as it passes half. In a short window where the sheet's edge would reach the top row, they step aside instead of covering it.
- The credit names who made what is on screen by short name, in one line that is never cut off: "© LINZ, OpenStreetMap, DOC and 2 more" (`shell/Credit.kt`). Basemap licensors come first, then DOC, then relief shading. It opens About Bushline, which lists every source and licence.
- The handle announces what it will do next and offers "Measure distance" as an accessibility action.

## Elevation

Relief shading and terrain profiles come from the release's `elevation` layer: relief under every line on OSM, never over Topo (which prints LINZ's own relief shading) or aerial photos; profiles you can scrub, with gaps kept and the height datum stated. See [elevation-profiles.md](elevation-profiles.md).

## First run and edge states

Added 2026-11-04 (W11). Accessibility findings are in [accessibility.md](accessibility.md).

- **One page, once.** A new install opens on the map of New Zealand with a **Welcome** page in the sheet. It is a page, not a slideshow or a tab: the map stays above it, and back, its close button ("Skip introduction") or any start leaves it for good. It has three parts:
  - "Maps for your own hikes", with one line on Topo, aerial photos and DOC data.
  - A legend headed *Without signal*. Its swatches are drawn the way the map draws those things: a dashed area outline for "Areas you download", a DOC track with a hut dot for "DOC tracks, huts and campsites" (all of New Zealand, kept on this phone), and bare grid paper for "Everywhere else" (browsing needs signal, so download before you go).
  - *Start here*: Find a place (focuses search and opens the keyboard), Plan a route, and Download an area for a trip (the chooser, with Offline maps under it so a confirmed download lands on its progress).

  It closes with one line saying location is asked for only when it is needed. Installs that already have a saved camera never see the page, so updates do not show it.
- **No map yet.** If there is no stored release, the welcome page says why in place of the starts: offline ("Connect to Wi-Fi or mobile data and the map appears by itself", with Internet settings), the server not reachable (Try again), the map reached but not storable or readable ("Couldn't store the map": free space or update, then try again), or still fetching. Afterwards the same text is the floating no-map card. A first launch without signal now gets its map, DOC data and starts by itself when the network returns; before, it waited for Try again.
- **Location is explained when asked for.** Showing your position, the Position page, recording a walk and following each open a question page before Android's dialog. It says what the position is for, that GPS needs sky and not signal, that the position stays on the phone, and that location stops when you leave Bushline unless a walk is recording. The page tells you which choice to make in Android's dialog: While using the app with Precise on, or "Change to precise location" when only approximate is allowed. Once Android has stopped asking, the page gives the Settings steps and an Open settings button instead.
- **A status slip, only when something is wrong.** Under the instrument row, one sentence says why the map or your position is not what you would expect, with one action:
  - Location problems, shown only once you have asked to see your position: approximate only (Allow precise), turned off (Turn on), not allowed (Allow or Settings), "Finding your position…", then after 20 s an explanation that GPS needs open sky, or a stale fix with its age.
  - Network problems: "Offline · downloaded areas and DOC data still work", one quiet line that opens Offline maps, or the server not answering (Try again).

  It is hidden while the welcome page, the location question, the area chooser or image alignment is open, and absent when all is well, so it never becomes chrome to manage.
- **Storage.** The area chooser says what to do when an area does not fit (turn off a layer, make the frame smaller, or free space). It warns when a download would leave under 1 GB free. A download stopped by a full disk says to free space and retry, and that it carries on from where it stopped.

## Design pass (2026-11-10)

The owner found the flow confusing, the layout unintuitive in places and the pages over-built. The pass kept the Kōkōwai palette and type, the one sheet with no tabs, and the nouns Route, Place, Walk and Library, and changed the rest where it made the app clearer. Screenshots: [screenshots/design-pass/](screenshots/design-pass/).

### Following

- **One obvious action.** A DOC track's Follow opens a short page: the track, how far, which end to which ("1.66 km · from the north-east end to Mueller Hut"; an end is named after a hut or campsite within 300 m of it), a filled **Start walk** and a tint **Other way**. It starts from the piece of the track nearest you, at the end nearest you, using any position from the last ten minutes; with none, the longest piece from DOC's recorded start (`shell/FollowDefaults.kt`). "Starts at the end nearest you" says when that happened.
- **The rest is secondary.** A track DOC maps in several pieces offers "Piece 1 · 1.2 km" choices, saying once that Bushline follows one at a time because DOC does not promise the pieces join. A shorter stretch sits behind a closed **Only part of the way** row; its slider runs in walking order, so the left thumb is always where you start.
- **While walking** the sheet shows the status, distance left, progress, pause, End walk and centre, then the terrain ahead and how old your last position is. Course, GNSS height and fix counts moved off it: the Position page has them.
- A plain "Record a walk" with no route was left out of the pass itself and added straight after it; see below.

### Pages

- **Lead with what a tramper needs.** Track and route pages show distance, status, climb, descent, highest and lowest (four columns that always fit; two per line at large text), the profile, and the huts and campsites at a track's ends. Hut pages show bunks, open or closed (a closed hut says so in red ink), facilities and DOC's details, then what is nearby.
- **A safety caveat is said once, in plain words, where it is seen.** "This line is approximate in places. Follow the track and its markers on the ground." replaced the red *Script-generated geometry* flag; "Dashed legs are straight lines, not tracks" is on plans and routes that have them; a clipped track says the data stops part-way.
- **Provenance is one tap away.** Heights datum, sampling, the councils that licensed the heights, the alignment caveat, DOC's geometry note, public use, asset id and data date sit in one closed **About this data** row at the end of track, route and walk pages. A hut, pin or place keeps its grid reference and lat/lon in a closed **Coordinates** row; Copy and Share above send the same point. Plan points no longer carry grid references, and place rows in lists say when they were saved.
- **Layers** says in one line what the chosen basemap shows here ("Aerial photos taken Dec 2024 – Mar 2025", "No aerial photos here yet, so satellite images show instead") instead of cell, survey and km² counts. About Bushline still lists every source.

### Actions and type

- **One filled pill per page: the thing the page is for** (Save, Follow, Start walk, Download). Other actions are tint pills with words. Icon-only round buttons are kept for universal icons and come last (share, copy, show on the map, undo, close). Choices are never filled ink, so they cannot be mistaken for the primary action: layer chips in the area chooser and track pieces are outlined, and segmented switches use a paper segment on a tint track.
- **Sentence case.** Section headings are condensed semibold in ink (`Type.section`); the kind above a title ("DOC track", "Your route") is condensed medium in Ink3 (`Type.eyebrow`). Nothing is set in capitals.

### Words

Plain words, a tramper's vocabulary: GPS, not GNSS; "Map version", not release; heights "above sea level (NZVD2016)"; "pieces", not parts that are not joined; "Only part of the way", not stretch; "Hill shading"; "Online map", not tile service. Datum names, survey names and licences stay where they belong, behind About this data and on About Bushline.

### Recording without a route

Added 2026-11-10 at the owner's request, after the pass left recording reachable only through Follow.

- **Where it starts.** A fourth start on Home, Record a walk, beside Plan a route: the two things you do, then the two places you look after. The four tiles share one height, so a label that wraps (Record a walk does at 100% on a 411 dp screen) doesn't leave one tile taller. It is also on the Position page, where people check the GPS before setting off, and on the Walks list. Location goes through the same question page as following (`LocationWhy.Record`, worded for both).
- **One recorder.** The section is optional in the session model: a walk with no route writes the same v1 journal with no section in its start record and no progress on its positions (`RouteSessionRecorder`, `SessionStore.prepareWalk`). Journals already on phones read back unchanged. The result is an ordinary Walk.
- **Its name.** From where it began: "Walk near Mueller Hut" (a hut or campsite within 400 m), "Walk on …" (a DOC track within 150 m), else "Walk, Tue 10 Nov". A current position (30 s or newer) is used when there is one; otherwise, or when nothing named is near it, the walk is named from its first recorded position. If DOC data is still loading at that moment, the day stands. It can be renamed in the Library as any walk.
- **While walking** the panel shows a status (Recording, Paused, No recent position, Location off …), distance walked, time since the start (pauses included, as the saved walk's duration counts it), pause and End walk, then when it started and how old the last position is. It never shows distance left, progress, a profile or off route: there is nothing to be on. The trail so far is drawn on the map in walk blue, one line per run, except while planning or while a saved route or walk is open, whose line takes its place.
- **Distance is the saved distance.** One reader (`WalkTrail`) turns journal records into runs for both the live panel and the Library: a gap, pause or resume ends a run, and nothing is drawn or measured across one.
- **Notification.** Titled with the walk's name and a running clock, with "Recording · 1.2 km walked"; paused it says "Recording paused · …". Following keeps "Following …" and the distance left.

## Not yet

- OSM paths and urban footpaths in the walking network (an ODbL decision for the owner; see NETWORK.md).
- Free polygon area selection and a Wi-Fi-only download choice (areas are a framed rectangle today; see [offline-areas.md](offline-areas.md)).
