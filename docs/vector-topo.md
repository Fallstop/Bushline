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
| Library | `toporender/blood/app` (`libbushline_topo.so`) | Written in Blood, with everything below in it. Answers Kotlin (JNI) and MapLibre: settings, packs, the threads that fetch and prepare tiles, and what stops when the renderer fails. Also finds the way over the [walking network](../toporender/NETWORK.md) and draws the closer tiles of the [Pebble watch's map](pebble-link.md#closer-tiles). |
| Renderer | `toporender/blood/topo`, `vulkan` | Decodes and meshes the tiles, draws the map into cells on MapLibre's own Vulkan device and places the cells in MapLibre's render pass. |

The library is for arm64-v8a, and so is the whole app: Blood 0.0.25 does not compile for Android on x86_64. An emulator
[translates it](#on-an-emulator).

Topo250 is drawn below zoom 11.1 and Topo50 above 11.4, as on the web map, and nothing wider than
640 ground metres per device pixel (about zoom 5 on a phone), where the vector backdrop shows.

**One frame, one surface.** MapLibre Native 13.7.1 draws with Vulkan and gives a custom layer its device
and the command buffer of the frame it is recording. The renderer adopts that device, so the textures it
draws are MapLibre's to sample: the map, the DOC tracks, the route and the position dot are composed in
one render pass and presented together. The fork's instance asks for Vulkan 1.1 (Android 13 guarantees
it) because the renderer needs it; nothing else in MapLibre changes. A cell's drawing is submitted to
MapLibre's queue before the frame that shows the cell, on the same thread, so barriers order the two and
no semaphore is needed. Cells and descriptor sets that are done with are kept until the frames that may
show them have finished.

**Hatches.** Forest, swamp and tidal hatches are printed once into a small texture at every size. The
OnePlus 6T's driver writes nothing when a multisampled image is resolved straight into one level of such a
texture, so the renderer resolves to an image of its own and copies.

**When the renderer fails.** A bug that Blood catches (a trap: an index out of range, a number that does not
fit) goes no further than the library's own function that was called, and each of its jobs is one. In a
frame it stops the layer for good: the app hears that map detail is missing, and the rest of the map goes on;
what the renderer had on the GPU stays there until MapLibre's device goes. Over one tile it costs that
tile alone; if its block does not read by itself either, it is dropped from the phone's store and fetched
again. In a question from Kotlin the answer is that there is none. The log has the reason each time (tag
`BushlineTopo`). Running out of stack is not caught and ends the app.

Running out of GPU memory is not a failure. The renderer asks for smaller blocks, then gives up every
cell and tile that is not on show and does without what it draws ahead for 600 frames. It stops only when
120 frames in a row could not be drawn.

**When MapLibre loses the device.** In a stress test that changed the basemap three times a second, the OnePlus 6T's
graphics driver reset the GPU every few hundred changes, also with no Topo layer. In
more than 5,000 changes it lost the device three times, never while this renderer drew. MapLibre Native cannot go on after that and logs an error for every
frame. `MapDevice.kt` listens for that error and builds the map anew, at most
once in five seconds. The cause, in the driver or in MapLibre, was not found.

**At rest.** The threads that prepare tiles keep their scratch memory for the next one. After ten seconds without
work they give it back.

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

**The Blood renderer against the Rust one** (2026-12-24, OnePlus 6T, one APK of each from the same source,
installed in turn, on the view of [app-performance.md](app-performance.md)). Medians, with the range of
the runs; "same" marks ranges that overlap too much to tell apart.

| Cold launch, 10 of each | Rust | Blood | |
| --- | ---: | ---: | --- |
| Longest the renderer holds the render thread, compiled pipelines kept | 49 ms (47 to 62) | 11 ms (10 to 15) | |
| The same, nothing kept (a first launch) | 208 ms (200 to 215) | 173 ms (169 to 175) | |
| All of its opening and slow frames, kept | 142 ms (125 to 162) | 11 ms (10 to 15) | |
| The same, nothing kept | 463 ms (448 to 470) | 173 ms (169 to 175) | |
| Map fully drawn, kept | 906 ms (837 to 930) | 863 ms (815 to 976) | same |
| Map fully drawn, nothing kept | 1,041 ms (1,016 to 1,080) | 993 ms (950 to 1,027) | ranges touch |

| Pan session of 48 drags | Topo250, Rust (5) | Topo250, Blood (4) | Topo50, Rust (4) | Topo50, Blood (4) |
| --- | ---: | ---: | ---: | ---: |
| Mean time preparing a frame | 0.51 ms (0.50 to 0.58) | 0.32 ms (0.32 to 0.34) | 0.80 ms (0.72 to 0.91) | 0.42 ms (0.37 to 0.44) |
| Worst frame's | 9.4 ms (6.9 to 11.3) | 6.1 ms (4.9 to 9.4) | 10.4 ms (9.8 to 29.1) | 5.4 ms (4.8 to 6.3) |
| Late frames; frames with a blank cell | 0; 0 | 0; 0 | 0; 0 | 0; 0 |
| Render thread CPU | 12.3 s (11.6 to 12.7) | 11.3 s (11.1 to 12.0), same | 13.2 s (13.0 to 13.5) | 12.5 s (12.0 to 13.6), same |
| Whole process CPU | 24.0 s (22.7 to 24.4) | 22.5 s (22.3 to 23.1), same | 26.9 s (26.5 to 27.2) | 24.4 s (23.6 to 26.1) |
| Process PSS | 267 MB (262 to 271) | 318 MB (295 to 336) | 280 MB (270 to 284) | 343 MB (337 to 350) |

A fifth Blood session on Topo250 is not in the table: the phone lost its network for two seconds, the app
changed packs, and one frame took 56 ms (2 late frames, 4 with a blank cell). On a desktop, changing
packs takes the Rust renderer no less time. The log of one Blood session on Topo50 starts halfway through.

Android counts 51 to 63 MB more for the Blood renderer. Most of it is in the graphics line (87 MB against
124 and 138): Blood writes tiles straight into GPU memory that the process has mapped, and the
accounting sees mapped memory only. How much each holds on the GPU in all cannot be read on this phone.

These sessions are from before idle threads gave their memory back. Without that, the desktop copy of the layer
held about 100 MB at rest, and with it 28 (Rust 26). It was not measured on the phone.

The renderer alone, native, in the app and on the web, is in
[toporender/blood/PERFORMANCE.md](../toporender/blood/PERFORMANCE.md).

The arm64 libraries went from 5.97 MB to 2.22 MB and an arm64-only APK from 22.2 MB to 18.5 MB.
On 2026-12-29 what surrounds the renderer went from Rust to Blood as well, and two libraries of 2.40 MB
became one of 1.73 MB. The renderer in it is the one measured above.

*The rest of this section was measured with the Rust renderer, which drew Topo on phones until
2026-12-24. The Blood renderer cuts the map into the same cells and parts.*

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

Not yet measured: pinch zoom pacing (the scripted pinches were too short to say), cold starts with no
tiles on disk, and any other phone. The Blood renderer has run on no other phone at all.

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

**Known long frames** (Rust renderer; the Blood one compiles everything as it opens, in the times above,
and had no frame over 8 ms in those launches). The first frame of a launch on Topo builds the renderer's
pipelines (about 250 ms, under the launch cover). The pack not on show is readied once the map is at
rest, in two frames of about 180 and 50 ms a second or so after launch, so that crossing between Topo50
and Topo250 mid-pinch does not stop for it: three pinches each way across the boundary gave 54 moving frames, none late. A
gesture that starts in exactly those two frames would wait for them. *Since 2026-11-24 the driver's
compiled pipelines are kept between launches, and both frames are about 50 ms from the second launch on;
see [app-performance.md](app-performance.md).*

## Building

```sh
tooling/topo/build.sh                     # libbushline_topo.so for arm64-v8a, into build/native-topo
uv run --no-project --with meson==1.10.2 python3 tooling/maplibre/build.py --jobs 4   # the fork, with the host
./gradlew :androidApp:assembleBenchmark -Pbushline.apiOrigin="$BUSHLINE_API_ORIGIN"
```

Both native outputs stay out of git. A build without `libbushline_topo.so`, or with upstream MapLibre
(`-Pbushline.nativeAvif=false`), still runs but has no Topo basemap.

`tooling/blood.sh` fetches the Blood compiler that `toporender/blood/workspace.blood` names into `build/blood`,
and checks its SHA-256; `build.sh` and CI both use it. The library with its symbols stays in
`build/native-topo/symbols`, with the build ID of the stripped one, for profiles and crash dumps. The same
source gives the same library, whatever folder it is built in. `build.sh` fails if a function that Kotlin declares is not in
it, or the other way round.

## On an emulator

The app's own libraries are for arm64-v8a. An emulator on an x86_64 computer needs a system image that translates them.
Android 16's with Google APIs does, and is the only one tried:

```sh
sdkmanager 'system-images;android-36;google_apis;x86_64'
avdmanager create avd --name Bushline --package 'system-images;android-36;google_apis;x86_64' --device pixel_6a
adb shell getprop ro.product.cpu.abilist     # has to name arm64-v8a, here "x86_64,arm64-v8a"
```

An image that does not name it refuses the install. Topo, routes along tracks and saved areas work translated. Frame
times there say nothing about a phone.

## Testing on a desktop

`toporender/blood/app/player` plays MapLibre and the app to the library that the app loads, built for a desktop: a Vulkan
instance, device and render pass of its own, and the callbacks in the order MapLibre makes them. It draws both packs, turns the
surface, changes the render pass and the packs, has two layers at once, removes and returns the layer, and closes it while blocks
are on their way. It takes away the network, the device, the GPU's memory and its pipelines, spoils tiles and makes the renderer
trap. Like MapLibre it draws another frame only when the layer asks for one. After each step it compares the picture, byte for
byte, and at the end no worker may be left. Under Vulkan's validation layer, which comes with Android's emulator, it also fails
on any complaint, synchronisation included. It says so if it finds no such layer. It needs a GPU, and both packs as files.

```sh
PATH="$(tooling/blood.sh):$PATH"
toporender/blood/app/player/run.sh TOPO50.tpk TOPO250.tpk OUT           # the checks; pictures go to OUT as rows of RGBA
toporender/blood/app/player/run.sh --cost TOPO50.tpk TOPO250.tpk OUT    # times and memory instead, without validation
(cd toporender/blood && blood test)
toporender/blood/app/jvm/run.sh           # Kotlin's side: the library in a Java virtual machine, its checks on
```

## Measuring on a device

Set before the app starts (`adb shell setprop debug.bushline.topo.<name> <value>`), and back to 0 after:

| Property | Effect |
| --- | --- |
| `log` 1 | A line of frame timings (with frames showing a blank cell, and cells redrawn) and the battery current to logcat each second (tags `BushlineTopo`, `Topo`). |
| `direct` 1 | No cell cache: redraw the view on every camera change. The baseline above. |
| `gpu` 1 | Wait for the GPU after each part of a cell and log its time. Stalls frames; for costing, not pacing. |
| `slice` n | Draw n thousand vertices of a cell per frame instead of 400. |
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
