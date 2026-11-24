# Vector Topo in the app

2026-11-17. The Topo basemap is drawn from LINZ's vector data by `toporender/`, inside MapLibre's own
frame. The raster Topo50 tiles are no longer drawn, downloaded or offered. Measured on a OnePlus 6T
(ONEPLUS A6013, Snapdragon 845 / Adreno 630, 1080 x 2340, Android 13, 60 Hz) with the benchmark build.

## How it fits together

| Part | Where | What |
| --- | --- | --- |
| Packs | Bushline's server, `/topo/current.json` and `/topo/topo250.json` | One immutable file each for NZ Topo50 and NZ Topo250, read a tile at a time by range request. See `toporender/README.md` and `toporender/TOPO250.md`. |
| Pack store | `androidApp/.../topo/TopoPacks.kt` | Finds the current packs, keeps their headers so the map starts offline, and keeps tile blocks on disk (512 MB, least recently read first out). |
| Layer | `androidApp/.../topo/TopoLayer.kt` | A MapLibre `CustomLayer`, in the style only while Topo is the basemap, so its GPU memory goes when it does. |
| Host | `tooling/maplibre/topo_host.cpp`, in the MapLibre fork | Forwards the custom layer's callbacks to the renderer, with MapLibre's Vulkan instance, device, queue family, render pass and command buffer. |
| Renderer | `toporender/crates/topo-android` (`libbushline_topo.so`) | Runs wgpu on MapLibre's own Vulkan device, draws the map into cells and places the cells in MapLibre's render pass. |
| Cell cache | `toporender/crates/topo-layer` | Which cells to draw and show for a camera. No platform code; tested on the desktop against a direct render. |

Topo250 is drawn below zoom 11.1 and Topo50 above 11.4, as on the web map, and nothing wider than
640 ground metres per device pixel (about zoom 5 on a phone), where the vector backdrop shows.

**One frame, one surface.** MapLibre Native 13.7.1 draws with Vulkan and gives a custom layer its device
and the command buffer of the frame it is recording. The renderer adopts that device (wgpu's
`device_from_raw`), so the textures it draws are MapLibre's to sample: the map, the DOC tracks, the route
and the position dot are composed in one render pass and presented together. The fork's instance asks for
Vulkan 1.1 (Android 13 guarantees it) because wgpu needs it; nothing else in MapLibre changes.

**Cells.** Drawing the vectors is the cost, so it is not done per frame. The map is drawn once into
screen-aligned textures (cells, a quarter of a screen each) on a grid fixed in the ground. A frame places
the cells that show with MapLibre's camera: a handful of textured quads. Panning draws only the cells
that come into view. Zooming and turning stretch the cells on show until cells for the new scale are
ready, and a map at rest is redrawn for its exact camera, texel for pixel, so it is as sharp as a direct
render (the desktop test compares the two pixel for pixel).

**A part per frame.** One cell at the densest Topo50 scale costs this phone's GPU about 16 ms (5 ms for
its plates and composition, the rest geometry) and 4 ms of CPU: more than a frame. So a cell is printed a
part at a time (about 400,000 vertices a frame, which measured 4 ms plus 10 ms per million) and composed
in a frame of its own. No frame carries more than about half its time in cell drawing.

## Measured

The same scripted pans (48 drags of 0.4 to 0.5 s, about 40 s) with the cache and, as a baseline, with the
renderer redrawing the whole view on every camera change (`debug.bushline.topo.direct`). Frame gaps are
the time between consecutive frames while the camera is moving, taken in the renderer; over 25 ms is a
missed 60 Hz frame. Battery current is the mean of the phone's own once-a-second reading over the run,
while charging from a 500 mA USB port, so it is the phone's draw less the charge: only differences mean
anything. Runs alternated; two of each at Topo50.

| View | Mode | Frames while moving | Late frames | Worst gap | Cells drawn | Battery current |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| Topo50, about zoom 12 (its densest scale on this screen) | cache | 1,213 and 1,227 | 0 | 24 ms | 193 and 179 | -176 and -188 mA |
| | redraw every frame | 751 and 758 | 48% and 47% | 65 ms | 5,842 and 5,785 | +251 and +276 mA |
| Topo250, zoomed out (about zoom 10) | cache | 1,218 | 0 | 24 ms | 134 | -154 mA |
| | redraw every frame | 473 | 79% | 64 ms | 5,261 | +354 mA |

So panning holds 60 frames a second where redrawing every frame managed about 19 to 30, and the phone
drew about 440 mA (Topo50) and 510 mA (Topo250) less from its battery while doing it. That is one phone,
one place (the Marlborough Sounds), tiles already on disk, and a current reading net of charging; it is
not a battery-life figure. A still map draws nothing at all in either mode.

Also run, without measuring, on two newer Vulkan drivers: a Pixel 9 Pro (Mali-G715, Vulkan 1.4, release
build 10003) and the Android 16 x86_64 emulator (llvmpipe, 1.4). Both draw the map with nothing in the
log. MapLibre's device is made for Vulkan 1.1 without the timeline-semaphore feature, which wgpu may use
on a 1.2+ driver; neither driver objected, but neither run had validation layers on.

Not yet measured: pinch zoom pacing (the scripted pinches were too short to say), memory, cold starts
with nothing on disk, and any other phone.

**Blank cells.** A cell that scrolls into view before it is drawn shows the pale backdrop until it is: a
square that flicks over to the map. Counted as moving frames with any such cell on screen, on a turned
Topo250 view (2026-11-18), 16 flings of about 7 s and 12 drags:

| | Flings | Drags |
| --- | ---: | ---: |
| As first merged | 282 and 333 of about 355 frames | 58 of 301 |
| Now | 0 and 1 of about 370 | 0 of 336 |

Most of it was one fault: the pack level was chosen afresh each frame from the area wanted, so on a view
near the tile limit it flipped between two levels as the pan went on, and each flip redrew every cell on
screen (nine cells in ten drawn were redraws, which left the blank ones waiting). A generation now keeps
the level it starts with. Besides that, cells the view is heading for are drawn before they show, a cell
blank on screen gets up to eight times a frame's usual share and is composed in the same frame, and a
finished cell is never redrawn for a lesser set of tiles. Late frames in those runs stayed at 0.3%.

**Known long frames.** The first frame of a launch on Topo builds the renderer's pipelines (about
250 ms, under the launch cover). The pack not on show is readied once the map is at rest, in two frames
of about 180 and 50 ms a second or so after launch, so that crossing between Topo50 and Topo250 mid-pinch
does not stop for it: three pinches each way across the boundary gave 54 moving frames, none late. A
gesture that starts in exactly those two frames would wait for them. *Since 2026-11-24 the driver's
compiled pipelines are kept between launches, and both frames are about 50 ms from the second launch on;
see [app-performance.md](app-performance.md).*

## Building

```sh
rustup target add aarch64-linux-android x86_64-linux-android
tooling/topo/build.sh                     # libbushline_topo.so for both ABIs, into build/native-topo
uv run --no-project --with meson==1.10.2 python3 tooling/maplibre/build.py --jobs 4   # the fork, with the host
./gradlew :androidApp:assembleBenchmark -Pbushline.apiOrigin="$BUSHLINE_API_ORIGIN"
```

Both native outputs stay out of git. A build without `libbushline_topo.so`, or with upstream MapLibre
(`-Pbushline.nativeAvif=false`), still runs but has no Topo basemap.

## Measuring on a device

Set before the app starts (`adb shell setprop debug.bushline.topo.<name> <value>`), and back to 0 after:

| Property | Effect |
| --- | --- |
| `log` 1 | A line of frame timings (with frames showing a blank cell, and cells redrawn) and the battery current to logcat each second (tags `BushlineTopo`, `Topo`). |
| `direct` 1 | No cell cache: redraw the view on every camera change. The baseline above. |
| `gpu` 1 | Wait for the GPU after each part of a cell and log its time. Stalls frames; for costing, not pacing. |
| `slice` n | Draw n thousand vertices of a cell per frame instead of 400. |
| `skip` mask | Leave out lines (1), triangles (2), relief (4) or composition (8). |
| `single` n | Draw without multisampling closer than n metres per pixel. |
| `noahead` 1 | Do not draw cells ahead of a moving view. |
| `urgent` n | A cell blank on screen gets n times a frame's share instead of 8. |
| `nopipelines` 1 | Compile every pipeline at each launch: no compiled pipelines are read or kept. |

## Offline areas

An area's Topo is the tiles of both packs that touch its frame, kept in a store that is never evicted
(`topo/TopoPins.kt`, `docs/offline-areas.md`). Checked on the OnePlus: an area of Topo and OSM (16.7 MB,
of which Topo 8.2 MB) downloaded, and with airplane mode on and the app started afresh the area drew at
full Topo50 detail.

## Limits

- The Chatham Islands are in Topo250 only, as in the packs.
- The glyph outlines in the packs are Nimbus Sans, used under the SIL Open Font License 1.1; the notices
  page carries its copyright line and licence (see "Type licence" in `toporender/README.md`).
- Packs are served beside the tile API, not as a release layer, so a pack and a release are not versioned
  together.
- The Layers page cannot preview the Topo basemap from the current view: MapLibre's snapshotter does not
  run custom layers.
