# Concept 03 · Fieldbook

A tramper's field guide that knows where you are. Tracks and huts are written up as entries in a guide; the map is a printed plate; following a section strips everything back to a compass lens and the climb ahead.

Open `index.html` directly. It is one self-contained file: inline CSS and JS, no fonts, images, tiles or network requests. Every figure, tile, download and position is simulated, and the app says so in its top strip and in the caveat lines.

## The idea: the Bushline Section

One element ties the concept together. It is an elevation profile filled by **vegetation zone**: beech forest green below the bushline, tussock gold above it, scree grey on the highest ground, with the bushline itself drawn as a dotted rule at about 1000 m. It answers the question NZ trampers actually ask about a day: *how long am I on the open tops?*

The Section is used everywhere and does a different job in each place:

| Where | What it does |
| --- | --- |
| Map sheet | Drag along it and a marker moves along the track on the map (keyboard: arrow keys) |
| Track entry | The track's "plate"; days and the "13.5 km above the bushline" summary come from it |
| Hut entry | "Where it sits": the hut against the bushline, plus a sentence on what that means |
| Plot route | Redraws live as you tap points |
| Follow setup | Previews the chosen section with distance, climb and time on the tops |
| Following | Shows your position and the part you've walked; the alert above it reads the zone ahead ("Above the bushline for the next 11.9 km") |
| Guide list / My routes | Small version as a sparkline |

The map uses the same zones. Terrain is tinted forest or tussock by the same bushline field, and the bushline is drawn on the map as a dotted ochre line. The product's name is the thing the design is built around.

## Visual language

- **Palette.** Lichen paper `#E4E8DD`, sheet `#F4F6F0`, ink `#16211B`, forest `#2D5B3D`, tussock `#C49A3A`, scree `#9BA19A`, lake `#3D7A8C`, and track-marker orange `#E2541C`, used only for the track, *you*, and progress. The surface is light, cool and slightly green: it stays readable in sunlight and is neither bright cartography nor a dark instrument. Primary buttons are ink, not orange, so orange always means "route or position".
- **Type.** Proper names (tracks, huts, places) are set in an italic old-style serif (Iowan / Palatino / P052 stack), the way a field guide sets a species name. UI text uses the platform sans. Catalogue lines (elevation, km, grid ref, MB) use a monospace, like the reference line under a guide entry. Uppercase tracked eyebrows carry the category ("Great Walk hut · km 13.8").
- **Map.** This is a procedural, illustrative terrain model of a Kepler-like area (`src/terrain.js`, `src/geo.js`): ridges, a glacial Iris Burn valley, Lake Te Anau with South Fiord, Lake Manapouri and the Waiau River. Contours (50 m, index every 250 m) come from marching squares, chained and curve-smoothed. Hillshade and zone tint are painted to a canvas at load. Labels and markers stay the same screen size at any zoom. The artwork exists once in `<defs>`, and the main map, downloader map, layer previews and follow lens all `<use>` it.
- **Layers.** OSM-style (flat fills, faint contours), Topo50-style (paper, brown contours, forest tint, 1 km grid, dashed track), imagery-style (textured greens, strong relief), and 3D (CSS perspective tilt of the imagery plate over a sky gradient). Contours, bushline and grid can be turned on and off.

## Interactions (all working, all simulated)

**Map**
- Drag to pan; wheel, pinch or ± to zoom. Locate shows a simulated position with a heading cone.
- Layer sheet: four base maps, each previewed from the real artwork, plus three overlay switches.
- Search across huts, peaks, lakes, rivers and tracks, then fly to the result or open it.
- Tap a hut, shelter or campsite marker for a hut card: elevation, bunks, metres above or below the bushline, and Entry / Follow / Offline.
- Sheet: the Kepler Track with the scrubbable Section, plus Entry / Follow / Offline. The handle collapses it to give the map more room.
- **Plot route:** tap to add points. With "Follow known tracks" on, points within about 800 m snap to the track, and the leg between two snapped points follows it. Live distance, up, down, time estimate and Section. Undo, Clear and Save (saved routes go to Guide → My routes, which can delete them).

**Guide**
- Tracks: six Great Walks. Only Kepler is mapped; the others open an honest "not mapped in this concept" entry that links to Kepler.
- Track entry: plate, zone key, facts, a day-by-day list (each day starts following that day), hut chips, Show on map, Save offline.
- Hut entry: "Where it sits", facilities, neighbouring huts, Show on map, Follow to next.

**Offline**
- Coverage as **Sheets** (5 km tiles with codes; tap to add or remove, defaulting to every sheet the track crosses) or a **Corridor** along the track (0.5 to 5 km each side, drawn as a translucent band).
- Four layers, each with an on/off switch and a detail choice; each shows its own MB estimate, with the total and free space in the footer.
- Download: sheets fill in order along the track, three at a time, bottom to top. The footer shows MB of total, sheets done, a progress bar, and **pause / resume** (progress is kept) and cancel. Coverage and layer changes are locked while a download runs, with a toast explaining why. A finished download appears as a highlighted pack in Storage.
- Wi-Fi-only preference switch.
- **Storage:** device meter (packs, cache, other, free), packs with up-to-date or update-available status, a simulated update with progress, delete with inline confirmation, clear cache, and a cache auto-expiry switch.

**Follow**
- Section picker: a vertical "ladder" of stops in walking order. Tap a start, then an end. A preview card shows the Section, distance, up, down, time and km on the tops.
- Fix interval (5 / 15 / 60 s), presented as GPS use, with no battery figures invented.
- Following: a circular map **lens** inside a compass bezel. It is heading-up (toggle to north-up), with a lubber line, an ochre bezel mark for the bearing to the next stop, and an accuracy ring. Below it: heading readout, a zone alert, and tiles for elevation (with climb remaining), accuracy (opens satellites), next stop (distance and bearing) and section left (with an estimate).
- Section with position and the walked part in orange. The position only jumps at each fix, so the effect of the fix interval is visible.
- Controls: pause/resume the simulated walk, speed 10× / 60× / 300×, Calibrate (figure-8 animation), and Drift/Rejoin, which moves you about 90 m off the track and gives a bearing back.
- On arrival: an arrival card with Hut entry and Next section (which continues to the next day).
- An orange dot on the Follow tab and your position on the main map while following.

**Satellites:** sky plot by azimuth and elevation, with filled shapes for satellites used in the fix. Each constellation has its own shape and colour (GPS, Galileo, GLONASS, BeiDou, QZSS), so it does not rely on colour alone. Constellation filters, horizontal/vertical accuracy, HDOP, time to first fix, dual-frequency count, and C/N₀ bars. Satellites drift slowly.

Accessibility: the targets I checked are about 48 px, and every icon-only button has a label. Tabs are a tablist and arrow keys move between them. Map markers are focusable buttons. The Section is a keyboard slider. Escape closes panels. Toasts use a polite live region. Focus rings are visible. Reduced motion is respected.

## Compose implementation notes

- **Section** is a custom `Canvas` composable, reused across about seven screens: zone runs drawn as clipped rects under the profile path, with tags, cursor and position as separate draw passes. Feed it precomputed `List<ProfileSample(km, elevation, zone)>` from the shared (KMP-friendly) domain layer. Zone needs a bushline model: start with a fixed elevation per region, then consider aspect- or latitude-aware models. Expose scrubbing with `pointerInput` plus `semantics { progressBarRangeInfo; setProgress }`.
- **Map:** MapLibre Native for OSM vector and raster layers, and for terrain/hillshade where rights allow. The bushline line could be derived offline from the DEM (contour at a regional elevation) and shipped as a vector layer. The zone tint would be a hillshade-style raster or a polygon fill layer. The 3D tilt corresponds to the camera pitch plus terrain.
- **Follow lens:** a clipped `MapView` (or a second lightweight map instance) with bearing tied to a fused orientation sensor, and a Canvas bezel overlaid. Heading-up vs north-up is a camera-bearing switch. Keep the lens off when the screen is off; following should run as a foreground service with a configurable `LocationRequest` interval (5/15/60 s map to `setIntervalMillis`). Battery effect must be measured, not claimed.
- **GNSS:** `GnssStatus.Callback` for azimuth, elevation, C/N₀, used-in-fix, constellation and carrier frequency (L5 detection via `getCarrierFrequencyHz`). HDOP is not directly exposed; derive it or drop it.
- **Downloader:** WorkManager with one unit per sheet × layer so it can be resumed. Byte estimates should come from a server-side manifest (actual tile sizes per sheet and zoom), not the invented per-km² rates used here. Sheets map naturally to Topo50 sheet boundaries or to a tile pyramid at a fixed zoom. Corridor = buffer the route geometry, then intersect with tiles.
- **State:** each tab maps to a destination. Panels (track entry, hut entry, satellites) are pushed destinations with a back stack. Following state lives in a service-backed repository so it survives navigation.
- **Type and colour:** bundle a licensed serif (for example Source Serif 4 Italic) and a mono (for example JetBrains Mono, or Roboto Mono). Tokens map directly to a Material 3 `ColorScheme` plus custom zone colours.

## Honest limitations

- Terrain, contours, imagery and hillshade are generated artwork, not LINZ, OSM or satellite data. Geography evokes the Kepler area but is not accurate, and the elevations and distances shown come from the artwork. Leg distances are pinned to approximate published values; hut facts are approximate and labelled as simulated.
- Only the Kepler Track is mapped. Other Great Walks are listings only.
- Byte rates, download speed, device storage and satellite data are invented for the UI. No battery or performance claims are made.
- "3D" is a CSS perspective tilt, not a terrain mesh. Pan feel in 3D is approximate, and plotting is meant for the flat layers.
- Plotted routes snap only to the Kepler Track. Elsewhere they use straight legs, not routing.
- The compass and walk are scripted. Drift is a fixed offset demo.
- System fonts vary by device, so the serif may fall back to Georgia.
- The bundle is about 136 KB. Terrain painting takes a few hundred milliseconds on load. Imagery and OSM paint lazily or when idle.

## Files and checks

- `src/`: sources (each file under 400 lines). `node build.mjs` inlines them into `index.html` (generated; do not edit).
- `tests/smoke.mjs`: headless Playwright run at 360 px. It covers layers, zoom, search, hut card and entry, scrub, plot/undo/save, the routes list, day → follow, corridor estimate, download progress / pause / resume / finish, storage delete and update, following with speed, orientation, drift, satellites and filters, arrival, and tab keyboard navigation. It asserts that no visible enabled button lacks a handler, that there are no console errors, and that there are zero non-file network requests.
  `PLAYWRIGHT_CORE=/path/to/playwright-core CHROME=/path/to/chromium node tests/smoke.mjs`
