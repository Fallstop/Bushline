# Using Bushline

## Read the map

The centre tick on the top tape shows which way the map faces. Ticks are 5° apart, clockwise from true north. On Android the orange triangle and number show which way your phone points. A question mark means the compass is uncertain. Tap the arrow on the left to return a rotated map to north up. Tap it again on Android to turn with the phone.

Open **Map layers → Map key** on the right for an illustrated guide to bearings, scale, route markings and DOC symbols. It works offline. Drag the scale ruler to move the panel on a phone. Tap it on the home map to measure. On a wide display the panel moves to the left so the map stays visible.

Choose **Topo** to see LINZ’s printed-map conventions at walking and regional scales. **OSM** is useful for streets, labels and relief shading. **Aerial** uses detailed surveys where available, with a 10 m satellite mosaic beneath them. The browser also offers the scanned Topo50 sheets. On a detailed Topo sheet, tap a hut dot for the DOC name and details. The sheet supplies the printed label. A wider-scale map can remain visible when detailed vector tiles are absent. Check the offline detail notice before assuming a feature is missing.

Search covers places, huts, campsites and tracks. Try `Taupo` for Taupō or paste `-41.2865, 174.7762`. You can use NZTM eastings and northings and supported `geo:` or Bushline links. A position fix is optional for browsing, measuring and planning.

## Plan a walk

1. Choose **Plan a route** and tap a start and destination. Or open a place first. On Android choose **Plan from here**, then switch to **To** if the walk ends there. On the web choose **Plan to here** and set a start. Search can add a point while you plan.
2. The default follows mapped tracks and roads. Dashed sections join points directly. Check each leg, especially connectors, ferry crossings, reported closures and places where the local walking network has no coverage.
3. Tap a numbered point or open it from the list. Move it, add a point after it, name it, remove it or change how the previous leg reaches it. Undo reverses the last edit. You can also reverse the route or close it into a loop.
4. Open the elevation profile and move along it to locate a slope on the map. The time estimate is based on route geometry and available heights. It cannot account for weather, river conditions or your party’s pace. Check the source, coverage and datum before comparing heights.
5. Save the route to the Library. A GPX import keeps the original line and segment breaks. You can extend it without redrawing the imported parts. If the stored route changed while you were editing it, save a copy to keep both revisions.

Select a DOC track, hut, campsite or walk to read its details. Check the dates on the source and alerts. Nearby stops and related alerts help with planning but cannot establish whether a route is open or safe.

## Use the ruler

**Measure** starts with straight lines. The panel keeps the total distance and the true bearing of the last leg. Tap three or more points and choose **Close to measure area**. The closing leg contributes to the perimeter. Undo reopens the outline. A crossing, repeated corner or very small area needs correction before an area is shown.

Area is an estimate of horizontal ground area on a sphere, using the straight edges drawn in Web Mercator. It does not include slope. Keep the outline on one side of the date line. Use **Keep as route** on Android or **Keep** on the web to save the line. The measurement itself is temporary.

For a supported NZ outline of up to 64 corners, choose **Offline map** to review coverage and size. This opens a preview. You can still go back without starting a download.

## Prepare for going offline

| Task | How to do it |
| --- | --- |
| Select coverage | Open **Library → Offline maps** or start from the trip. Frame a view, draw a boundary or use the proposed area around the trip. Allow space for approaches and alternatives. |
| Pick layers | Check the transfer size as you change layers. If Android can reuse part of a map, the download size counts only the data left to fetch. The line below shows the full map size and how much is already on your phone. Aerial can be much larger than Topo. Keep elevation for profiles and offline routing if you want to change the route away from a signal. Routing is a separate NZ-wide download shared by trips. |
| Control transfers | Android offers **Unmetered downloads only** and continues transfers through its download notification. Keep the web page open during a browser download. Resume an interrupted transfer from Offline maps. If your browser offers **Request persistent storage**, this is where you can ask it to retain maps and trips when storage runs low. |
| Confirm coverage | Wait for completion. Check the layers under the saved map’s name, especially when you have more than one map of the same route. Reopen the saved area, zoom to the detail you need and check search, the route and any profiles with the network unavailable. Do this before setting out. |
| Repair a map | On Android use **Check map files** on the area. On the web open the area and use its check and resume controls. Reconnect to replace missing or damaged data. A repair may wait for an unmetered connection. |
| Recover space | Remove an area from Offline maps. The total counts shared map data once, so individual sizes can add up to more. Overlapping areas retain the pieces they still need. A browser or OS may separately keep recently viewed map tiles in its ordinary cache. |

Online XYZ sources need their own connection. DOC photo availability also depends on what has been cached. Neither a recent map view nor the availability of search alone guarantees detailed offline coverage. If a release has changed, check the area again after updating.

| Check the layers in the Library | Edit a saved route offline |
| --- | --- |
| ![Two maps for Waihohonu Hut share Topo and OSM. One adds elevation, the other satellite.](screenshots/field/offline-library.webp) | ![The route editor in airplane mode shows three points and a dashed connector to the last point.](screenshots/field/offline-edit.webp) |
| The 10.0 MB and 8.5 MB maps use 10.7 MB together. **Across New Zealand** shows whether routing and place search are available offline. | On this example, the third point sits off the mapped track. Check the dashed section before saving. Use **Undo** to try a different point. |

## Follow or record

Choose **Follow** on a route, walk or track. Choose a continuous piece when the line has gaps. Check start and finish, direction and any section selection. Start when ready to use location. The map shows progress, the remaining distance and available next stops. A weak or stale position limits what Bushline can infer. On Android, Start walk and Resume in the app centre on the next fresh fix. Pan to look ahead without pausing the recording. Tap the location button to return to your position.

**Record a walk** works without a planned line. Pause to omit a break, then resume. Gaps in the fixes stay separate in the saved walk. Finish to keep the walk in the Library. Android uses a location foreground service while recording. The browser needs permission and a visible, active page. If interrupted, reopen Bushline in the same browser profile and check the unfinished walk before starting another one.

## Bring a map or a track

- **GPX.** Open or share a GPX file into the Android app or use the Library importer. Preview the file, choose what to keep and save. Waypoints can become places. Timed imported tracks retain their recorded times. Export important routes and walks before changing devices.
- **Photos and scans.** Open **Library → Your layers**. On Android choose **Add a layer → Choose a picture**. Pan, zoom and turn the underlying map until the picture lines up, name it and choose **Pin it here**. Reopen the layer’s menu and choose **Adjust corners**. Drag a number or tap it to type a coordinate. The menu also lists the four corners. One drag is one undo step. Save to commit or back out to discard. The browser has a corresponding corner editor. A four-corner fit cannot correct a warped sheet or a photograph with strong lens distortion.
- **Online layers.** Use an HTTPS XYZ template with `{z}`, `{x}` and `{y}`. Select a provider that allows your use. When visible it receives tile requests for the current view. Keep private access keys out of saved layer URLs.

## Move trips to another device

1. Open **Library → Export GPX files**. Choose routes, recorded walks or places. The files include precise locations, recorded times and saved place notes. Choose a private destination.
2. Choose **Save ZIP**. Android opens the file picker. In a browser, keep the export page open and check Downloads. Each route or walk gets a separate GPX. Each places file holds up to 500 places. Walks without any GPS positions have nothing to export.
3. Unzip the collection on the other device. Choose **Library → Import GPX** and select up to 20 files together. The browser also accepts a drop of several files. If a large group fails, try smaller groups. Preview the entries before saving to avoid duplicates.
4. Check that your important lines, places and notes are readable before removing the originals. A recorded walk opens as an imported track. Bushline keeps a lone timed position between recording gaps as a place. A corrupt position breaks a line.

This is a portable copy of the tracks and places. GPX leaves out edit history, app settings, maps, drafts, pinned images and the full sensor journal. Import limits still apply to each file, including 25 MiB, 100,000 track or route points and 200 segments. An unusually long recording can need splitting with another GPX tool.

## Storage and upgrades

Data stays with this application or browser profile. There is no account sync. Browser data is tied to the origin. Without persistent storage the browser may reclaim it when low on space. Clearing site data removes it even with persistence enabled. Keep a separate GPX copy.

Android reads earlier Library JSON, older recording journals and existing pinned images. Newer builds can store route geometry separately, write binary recording frames and use packed offline tiles. Older builds cannot read all these formats. Avoid installing an older build over a Library you need. A benchmark install uses the separate `nz.bushline.app.bench` package.

A failed Library load leaves the original file untouched. Avoid clearing app data as a repair step. For a failed write, check free space and retry while the edit is still open.

## Before relying on it

The automated checks use files, recorded traces and simulated positions. Outdoor GPS behaviour, magnetic calibration, battery endurance and long screen-off sessions still need field testing. Check current DOC and local conditions and carry an independent means of navigation.
