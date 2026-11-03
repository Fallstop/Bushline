# Alidade design direction

The native app follows option 02 (Alidade), chosen from three HTML prototypes (removed 2026-11-01; see commit `e885570` and later history). This records the product model and the decisions behind the second native pass.

## Product model

Bushline is for **your own hikes**. DOC tracks, huts and OSM paths are reference ink on the map, not the content of the app. The content is three things you make:

| Noun | What it is | Stored |
| --- | --- | --- |
| **Route** | Waypoints you placed and the legs between them, exactly as drawn | `library.json` |
| **Place** | A point you kept: a dropped pin, a hut, where you were | `library.json` |
| **Walk** | A recording, read straight from its journal; gaps stay gaps | `recordings/*.btrack` |

Together they are **Yours**, the list on Home. User layers (below) live in the same library file. Everything is in no-backup storage, like the rest of Bushline's location data.

## Decisions

1. **The map is the app.** There are no tabs. A bottom sheet holds a back stack of pages over the map: things (route, place, walk, hut, track, pin) and tools (layers, library, offline maps, position). Opening a thing replaces the open thing; back pops a page. New features add pages, not tabs.
2. **There is one way to draw a line: Plan.** Tap the map to add points. A leg follows the track network when both its ends are on it, and is otherwise straight and drawn dashed, so no one mistakes it for a path. Measuring is a plan you don't keep, started by tapping the ruler.
3. **Legs route over a network, never across gaps.** DOC track parts form one graph: consecutive vertices join, and vertices of separate records within 12 m join at junctions. Nothing further apart is bridged. OSM paths join the same graph when the server ships a routing graph per cell (backend follow-up).
4. **The instrument row is the compass.** One solid bar holds the heading tape: the map's bearing against true north. The phone's heading is an orange lubber mark on the same tape, corrected with Android's World Magnetic Model declination for where you are (about +22° around Abel Tasman). Tapping the bar steps north up → compass → heading up, where the map turns with you.
5. **The ruler rides the sheet.** The sheet's top edge is a live scale ruler (the baseplate). It is also the drag handle, and tapping it starts measuring.
6. **No GNSS button.** Accuracy is the circle around your dot on the map. Tapping the dot opens Position: grid reference, height against the ellipsoid, true heading with the declination stated, satellites, and Save / Share / Copy for "where I am".
7. **Everything can leave the app.** Places share as text with NZTM, lat/lon and a link; routes and walks export as GPX through the share sheet; every point has Copy. Search accepts pasted coordinates in lat/lon or NZTM.
8. **Bring your own map.** Layers lists *Your layers*: an XYZ tile URL (HTTPS, fetched live, never saved offline), or a picture of a map. The picture is held still on screen while you move the map under it until they match, then pinned by its four corners through the map's own projection. Precise multi-point georeferencing can come later; this already handles scans and sign boards.
9. **No coverage shading toggle.** Offline coverage matters when choosing downloads, so it is shown on Offline maps, not as a map overlay you must manage.
10. **Layer choices are real previews** of the current view in each basemap (MapLibre snapshots), not swatches.
11. **Bring your own hikes.** A GPX file opened with or shared to Bushline is previewed on the map, then saved: tracks and routes become Routes whose legs are the file's own lines (solid, never re-routed), waypoints become Places. A timed track stays a Route that keeps its times; a Walk is only ever a Bushline recording. See [gpx-import.md](gpx-import.md).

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

## Not yet

- Snapping to OSM paths and roads needs a routing graph from the tile server.
- Free polygon area selection and a Wi-Fi-only download choice (areas are a framed rectangle today; see [offline-areas.md](offline-areas.md)).
