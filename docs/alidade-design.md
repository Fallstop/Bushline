# Alidade design direction

The native app follows option 02 (Alidade), chosen from three HTML prototypes (removed 2026-11-01; see commit `e885570` and later history). This records the product model and the decisions behind the second native pass.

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
2. **There is one way to draw a line: Plan.** Tap the map to add points. A leg follows the track network when both its ends are on it, and is otherwise straight and drawn dashed, so no one mistakes it for a path. Measuring is a plan you don't keep, started by tapping the ruler.
3. **Legs route over a network, never across gaps.** DOC track parts form one graph: consecutive vertices join, and a record's end within 12 m of another record joins it at a junction, measured to that record's line rather than only its vertices, and only where the end meets the line at 30° or more (a track ending beside a parallel one stays apart). Nothing further apart is bridged: in the national data, track ends cluster within 12 m of another record and occur at a flat background rate beyond it (W9, [performance.md](performance.md#route-snapping-evidence)). A tapped hut or campsite places its point on the nearest track within 75 m; the hut still names the route. OSM paths join the same graph when the server ships a routing graph per cell (backend follow-up).
4. **The instrument row is the compass.** One solid bar holds the heading tape: the map's bearing against true north. The phone's heading is an orange lubber mark on the same tape, corrected with Android's World Magnetic Model declination for where you are (about +22° around Abel Tasman). Tapping the bar steps north up → compass → heading up, where the map turns with you.
5. **The ruler rides the sheet.** The sheet's top edge is a live scale ruler (the baseplate). It is also the drag handle, and tapping it starts measuring.
6. **No GNSS button.** Accuracy is the circle around your dot on the map. Tapping the dot opens Position: grid reference, height against the ellipsoid, true heading with the declination stated, satellites, and Save / Share / Copy for "where I am".
7. **Everything can leave the app.** Places share as text with NZTM, lat/lon and a link; routes and walks export as GPX through the share sheet; every point has Copy. Search accepts pasted coordinates in lat/lon or NZTM.
8. **Bring your own map.** Layers lists *Your layers*: an XYZ tile URL (HTTPS, fetched live, never saved offline), or a picture of a map. The picture is held still on screen while you move the map under it until they match, then pinned by its four corners through the map's own projection. Precise multi-point georeferencing can come later; this already handles scans and sign boards.
9. **No coverage shading toggle.** Offline coverage matters when choosing downloads, so it is shown on Offline maps, not as a map overlay you must manage.
10. **Layer choices are real previews** of the current view in each basemap (MapLibre snapshots), not swatches.
11. **Bring your own hikes.** A GPX file opened with or shared to Bushline is previewed on the map, then saved: tracks and routes become Routes whose legs are the file's own lines (solid, never re-routed), waypoints become Places. A timed track stays a Route that keeps its times; a Walk is only ever a Bushline recording. See [gpx-import.md](gpx-import.md).

## Navigation

Decided 2026-11-03 after the user opened the old menu page, called Library, and found a download manager, a GPS viewer and two licence pages, but none of their pins, routes or layers.

- **Library is where everything you own lives.** The button beside search (books on a shelf, labelled Library) opens it. *Yours* comes first: Routes, Places and Walks, each with a count. Then *Maps*: Your layers and Offline maps. Library is the name map apps already use for this, and it is what the user expected to find there.
- **Each kind opens to a list you can look after.** The lists can be searched and sorted by Recent or Nearby (distance from the map centre, 0 when the map is on the route). Tapping a row opens the thing and shows it on the map. The row's "⋯" menu holds Rename, Share and Delete. Delete has no confirmation step: the row turns into "Deleted … Undo" in place, for six seconds or longer if Android's "Time to take action" asks for more. With a screen reader on there is no timer, since focus is lost when the row changes; the delete then goes through on leaving the page, the next deletion, or the app going to the background. Nothing is removed until then, because a walk's journal or a layer's picture can't be put back. A deleted layer is switched off straight away; a deleted place keeps its pin until the undo passes. An empty list teaches how to make the first one: plan a route, long-press for a pin, follow a route to record a walk, add a layer.
- **Ways to add a route sit together.** The Routes list has Plan a route and Import GPX side by side. After saving several things from a GPX file, the Library list for their kind opens, newest first.
- **Home keeps search and a short Yours list**: up to five items, the ones around the map first (nearest first), then the most recent. "All N in Library" leads to the full lists. Home no longer has filter chips; managing things is the Library's job.
- **Your layers have a manager.** It can show or hide each layer, set its opacity, rename it, and delete it with undo. The Layers sheet keeps the quick switches and links to the manager. Reordering is left out: the map adds each layer once, so a new order would mean rebuilding the style for little gain.
- **Utilities are quieter.** Below a rule, as plain rows with no mark: Position & satellites (also opened by tapping your position dot) and About Bushline.
- **One About page.** About Bushline gives the version, then *Map data and licences* (every release source, DOC, as on the old Sources & licences page), then *Open-source software* (the generated notices, MapLibre's bundled components, the Public Suffix List and the Noto Sans licence). Map data comes first because the credit line under the map opens this page. The separate Noto Sans and MapLibre lines on the old credits page are now covered by the software notices, which carry their full licences.

## Identity kept

- Colours are **Kōkōwai**: bark-brown ink `#2a211b` on near-neutral paper `#faf9f7`, with a red-ochre accent `#b5432a` (heading readout, compass mark, saved places). Chosen over bush-green/kōwhai and slate/teal options; the paper was de-tinted from the warmer first proposal. Position stays fix blue and DOC tracks keep their map orange `#e8590c`, so a track in a list matches the map.
- The condensed display face and mono numerals.
- The heading tape bezel and the baseplate ruler, now both doing real work (compass, measuring).
- Bark-ink route lines with white casing, like a route ruled onto a paper map; walks are fix blue.
- DOC huts are solid ink dots; DOC campsites are tents ruled in ink on paper beside them (added with the national data, see [release-map.md](release-map.md)).

## Sheet behaviour

- Three detents sized to content: Peek is the page's summary (`PeekArea`), Half caps at 50 % of the screen, Full fits the content up to the status bar. Short pages simply have fewer detents.
- Dragging inside a page moves the sheet first, then scrolls (nested scroll hand-off); flings move one detent.
- Map padding follows the settled sheet without moving the map: the camera target shifts to the new visible centre.
- Locate and the credit line ride the sheet's top edge and fade as it passes half.
- The handle announces what it will do next and offers "Measure distance" as an accessibility action.

## Elevation

Relief shading and terrain profiles come from the release's `elevation` layer: relief under every line on OSM and (lighter) Topo50, never over aerial photos; profiles you can scrub, with gaps kept and the height datum stated. See [elevation-profiles.md](elevation-profiles.md).

## First run and edge states

Added 2026-11-04 (W11). Accessibility findings are in [accessibility.md](accessibility.md).

- **One page, once.** A new install opens on the map of New Zealand with a **Welcome** page in the sheet. It is a page, not a slideshow or a tab: the map stays above it, and back, its close button ("Skip introduction") or any start leaves it for good. It has three parts:
  - "Maps for your own hikes", with one line on Topo50, aerial photos and DOC data.
  - A legend headed *Without signal*. Its swatches are drawn the way the map draws those things: a dashed area outline for "Areas you download", a DOC track with a hut dot for "DOC tracks, huts and campsites" (all of New Zealand, kept on this phone), and bare grid paper for "Everywhere else" (browsing needs signal, so download before you go).
  - *Start here*: Find a place (focuses search and opens the keyboard), Plan a route, and Download an area for a trip (the chooser, with Offline maps under it so a confirmed download lands on its progress).

  It closes with one line saying location is asked for only when it is needed. Installs that already have a saved camera never see the page, so updates do not show it.
- **No map yet.** If there is no stored release, the welcome page says why in place of the starts: offline ("Connect to Wi-Fi or mobile data and the map appears by itself", with Internet settings), the server not reachable (Try again), the map reached but not storable or readable ("Couldn't store the map": free space or update, then try again), or still fetching. Afterwards the same text is the floating no-map card. A first launch without signal now gets its map, DOC data and starts by itself when the network returns; before, it waited for Try again.
- **Location is explained when asked for.** Showing your position, the Position page and following each open a question page before Android's dialog. It says what the position is for, that GPS needs sky and not signal, that the position stays on the phone, and that location stops when you leave Bushline unless a walk is recording. The page tells you which choice to make in Android's dialog: While using the app with Precise on, or "Change to precise location" when only approximate is allowed. Once Android has stopped asking, the page gives the Settings steps and an Open settings button instead.
- **A status slip, only when something is wrong.** Under the instrument row, one sentence says why the map or your position is not what you would expect, with one action:
  - Location problems, shown only once you have asked to see your position: approximate only (Allow precise), turned off (Turn on), not allowed (Allow or Settings), "Finding your position…", then after 20 s an explanation that GPS needs open sky, or a stale fix with its age.
  - Network problems: "Offline · downloaded areas and DOC data still work", one quiet line that opens Offline maps, or the server not answering (Try again).

  It is hidden while the welcome page, the location question, the area chooser or image alignment is open, and absent when all is well, so it never becomes chrome to manage.
- **Storage.** The area chooser says what to do when an area does not fit (turn off a layer, make the frame smaller, or free space). It warns when a download would leave under 1 GB free. A download stopped by a full disk says to free space and retry, and that it carries on from where it stopped.

## Not yet

- Snapping to OSM paths and roads needs a routing graph from the tile server.
- Free polygon area selection and a Wi-Fi-only download choice (areas are a framed rectangle today; see [offline-areas.md](offline-areas.md)).
