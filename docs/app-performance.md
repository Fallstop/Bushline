# App performance pass, 2026-11-24

The November runs below predate the current planner, local storage and renderer. See the [December measurements](field-performance.md) for the current phone and emulator checks, and [what the app does at rest](#what-the-app-does-while-nothing-is-asked-of-it-2026-12-29) for the latest counts.

Measured on the older-phone target, a OnePlus 6T (ONEPLUS A6013, Snapdragon 845 / Adreno 630, Android 13,
1080 x 2340 at 60 Hz), over USB, charging from a 500 mA port, thermal status 0. Every number here is from
that phone and the `benchmark` build (`nz.bushline.app.bench`, release code, compiled `speed-profile`)
against the dev tile server, release `2026.11-nz15`. Earlier baselines and the emulator method are in
[performance.md](performance.md); vector Topo's own numbers are in [vector-topo.md](vector-topo.md).

## Method

- **View.** Vector Topo at the Marlborough Sounds (the search box's "Go to" for NZTM 1683700 5439300, then
  three two-finger taps out: about zoom 12, the scale ruler's major ticks every 2 km), bearing 321°.
- **Pan session.** 48 drags of 450 ms through the codeslop `agent-device` CLI: four loops of three drags
  each left, up, right and down, about 38 s. Read during it:
  - CPU time by thread, from `/proc/<pid>/task/*/stat` before and after.
  - The renderer's own log (`debug.bushline.topo.log`): frames, cells drawn, gaps between frames of a
    moving camera (over 25 ms is a missed frame) and the battery current once a second.
  - `dumpsys SurfaceFlinger --latency` on the map's surface, `dumpsys gfxinfo` for the Compose overlay,
    and `dumpsys meminfo` straight after.
- **Cold start.** `am start -W` after `am force-stop` and 3 s, ten launches after one warm-up, reading
  `TotalTime` and the `Perf` marks (`log.tag.BushlinePerf DEBUG`).
- **Profiles.** `simpleperf record --app nz.bushline.app.bench -g`, reported against the unstripped
  `libmaplibre.so` (the fork's build directory) and `libbushline_topo.so` (`build/native-topo/symbols`), which
  the packaged libraries match by build ID.

Battery current is the phone's reading net of the charge, so only differences mean anything, and they
were noisy here: runs of the same build differed by up to 80 mA, more than any change below moved it.

## Where it started (main `56aa9f8`)

The build measured here and as "before" in the next section turned out to carry a Topo library older
than its source; see the closing comparison, which repeats the measurement against the right one.

| Pan session, vector Topo | Three runs |
| --- | --- |
| Frames while moving, late | 1,211 to 1,225, none late; worst gap 22 ms |
| CPU, whole process | 23.1 to 25.4 s |
| CPU, MapLibre's render thread | 15.6 to 16.9 s |
| CPU, main thread | 4.8 to 5.2 s |
| PSS after (Java / native / graphics) | 309 to 429 MB (59 to 160 / 146 / 88 MB) |

The map held 60 frames a second, so the work left in a pan was its cost, not its pacing.

| Cold start, ten launches | Median (range) |
| --- | --- |
| First frame (`TotalTime`) | 696 ms (585 to 830) |
| `activity.onCreate` after process start | 76 ms (71 to 84) |
| `map.ready` | 670 ms (544 to 790) |
| `style.loaded` | 763 ms (574 to 877) |
| `map.fullyRendered` | 1,756 ms (1,548 to 1,897) |
| `release.decode` | 692 ms (621 to 1,037) |
| `release.areas` | 1,113 ms (795 to 1,695) |
| `doc.parse` | 1,472 ms (1,369 to 1,676) |

`Application.onCreate`, which loads `libmaplibre.so`, is over before `activity.onCreate`, 71 to 84 ms
after process start on this phone. The 185 to 210 ms the emulator's StrictMode attributed to that load
([performance.md](performance.md)) does not exist here, so that lead is closed without a change.

## MapLibre made every fill and line buffer again on every frame

A profile of a pan put 72% of the process's CPU on MapLibre's render thread, and 38% of that thread in
one `memcmp`. MapLibre Native 13.7.1's fill and line tweakers call `setPatternParameters` on every
drawable every frame, and that call marked the drawable's paint vertex data as modified whether or not
anything was written (nothing is: no binder writes vertex data there). The upload pass therefore made a
new Vulkan buffer for every fill and line drawable with a data-driven paint property on every frame and
compared the new bytes with whatever the recycled memory held.

The fork drops that one line (`tooling/maplibre/build.py`, artifact `13.7.1-bushline.3`). Buffers are
still marked when their data is written: when a tile's features are laid out and when feature state
changes. Upstream removed the same line just after 13.7.1 (maplibre-native #4765, `ba9b916`), with a
second change that stops fill layers rebuilding their vertex attributes each frame. 13.7.1 was still
the newest Android release of its line on 2026-11-24, so the fork carries the line until one follows.

| Pan session, alternating builds | Before | After |
| --- | --- | --- |
| CPU, MapLibre's render thread | 16.9, 15.9, 15.6 s | 12.1, 12.5, 12.3, 11.6 s |
| CPU, whole process | 25.4, 24.5, 23.1 s | 21.6, 21.7, 21.8, 20.1 s |
| Frames while moving, late | 0 of about 1,220 | 0 or 1 of about 1,200 |
| Battery current, mean | -135, -140, -160 mA | -122, -186, -182, -198 mA |

About a quarter less render-thread CPU for the same frames; the battery readings moved by less than
their own spread. The one late frame after the change was the
known frame that readies the second pack just after launch ([vector-topo.md](vector-topo.md)). Screenshots
of the same camera on Topo, OSM and Aerial before and after differ only in the compass needle and one
place name's sub-pixel position.

## Launch: half a gigabyte of garbage, and the main thread waiting for it

The launch log showed the collector running five or six times in the first two seconds and freeing
560 to 750 MB of large objects, with the heap at 240 of its 256 MB limit, and the main thread and the
render thread each stopped for 100 to 290 ms at a time waiting for it (`WaitForGcToComplete blocked
Alloc`): 677 ms of every launch on the main thread. Three things made nearly all of it.

- **DOC was parsed as one String and one JSON tree.** The national tracks file is 9.5 MB. `readText`
  built it through a growing buffer, and the tree made an object of every property of 3,257 tracks to
  keep a handful of them. `DocFeatures` now reads the file's bytes with a small cursor (`JsonBytes`) that parses
  coordinates in place and steps over what it does not keep. The parser it replaced stays in the tests as
  the reference: both give the same tracks, huts and campsites for the national files
  (`NationalDocTest`, opt-in) and for a set of awkward inputs (`DocFeaturesParityTest`).
- **Each offline area's manifest was parsed four times.** A manifest carries a copy of its release, so it
  is megabytes; opening the store read, hashed and parsed it at each of four steps, and tile requests wait
  for that store. `DownloadStore` now parses a manifest once per process. Like its objects, a manifest is
  then hashed once per process, not at every read.
- **The whole release was fetched and decoded again at every launch.** After the stored release was
  decoded, `MetadataClient.refresh` downloaded every layer descriptor and cell index again (2.23 MB,
  uncompressed), parsed and hashed them and rewrote the snapshot, although nothing had changed. The
  server's pointer names every layer and dataset by hash, so a pointer equal to the stored one is the
  stored release: the refresh now fetches the 1.2 KB pointer and stops there. A release stored without one
  of its datasets is still fetched in full, so that dataset is tried again. The server's own log counts
  the old behaviour: 721 fetches of the 1.18 MB aerial index in three weeks of development.

| Cold start, ten launches each | Before | After |
| --- | --- | --- |
| First frame (`TotalTime`) | 658 ms (595 to 738) | 461 ms (428 to 494) |
| `map.ready` | 654 ms (599 to 741) | 410 ms (400 to 444) |
| `style.loaded` | 732 ms (638 to 930) | 440 ms (430 to 473) |
| `map.fullyRendered` | 1,671 ms (1,474 to 2,028) | 1,101 ms (1,064 to 1,120) |
| Main thread stopped for the collector | 677 ms (559 to 862) | 0 |
| Collections, large objects freed | 5 or 6, 687 MB (564 to 753) | 1, 125 MB |
| `doc.parse` | 1,379 ms (1,274 to 1,561) | 365 ms (339 to 404) |
| `release.areas` (tile requests wait for it) | 1,160 ms (848 to 1,373) | 422 ms (413 to 462) |

`release.refresh` went from 1.3 to 1.5 s to about 140 ms in the launches where it was read (two each),
and 2.23 MB less is downloaded per launch. `release.areas` is now the wait for `release.decode`, the
one large parse left at launch (about 420 ms off the main thread, and most of the 125 MB still freed).

## A changed release is fetched gzipped

When the pointer has changed, the whole release is still fetched. The tile server now answers a request
that allows it with gzipped JSON (docs/tile-api.md, "JSON content coding"), and `MetadataClient` asks for
it and verifies each file decoded, as every hash and length describes the JSON itself. Through the dev
origin the metadata of release `2026.11-nz15` is 2,233,134 bytes plain and 528,646 gzipped (`curl`, summing
the pointer, five layer descriptors, five cell indices and two dataset descriptors). A proxy that decodes
on the way is read as before. A whole release fetched this way from the live server verified, from the
JVM (`DocRepositoryTest.nationalSnapshotFromALiveServer`, which does not record the coding it was sent);
nothing was timed on the phone.

## The GPU driver compiled every Topo pipeline at every launch

With the garbage gone, a launch profile put the renderer's first frames in the Adreno driver, compiling
and linking shaders for each pipeline (`vkCreateGraphicsPipelines`): the frame that draws the first cell,
under the launch cover, and again about a second later when the pack not on show is readied. The app now
gives wgpu a pipeline cache and keeps the driver's data in the app's cache directory (`topo-pipelines`,
61 KB on this phone), written once the map is at rest and again only if it has grown. The file carries
a checksum, since the driver trusts what it is given; wgpu refuses data from another driver or GPU; and
a cleared cache directory costs one launch of compiling.
`debug.bushline.topo.nopipelines 1` turns it off, which is how the two columns were measured, on one APK.

| Ten launches each | Not kept | Kept |
| --- | --- | --- |
| Longest Topo frame of the launch | 225 ms (207 to 234) | 54 ms (52 to 66) |
| `map.fullyRendered` | 1,056 ms (1,001 to 1,113) | 1,009 ms (977 to 1,134) |
| First frame (`TotalTime`) | 453 ms (424 to 513) | 476 ms (443 to 575) |

The frame that readies the second pack went from 171 to 200 ms (four launches read) to 47 to 55 ms
(six). The launch itself gains only about 50 ms: once the first cell no longer waits for the compiler,
the map waits for its tiles and for MapLibre's own shaders instead (see what is left). `TotalTime` is
unaffected; the two columns differ by less than their spread.

## The ground under every cell was projected again on every frame

With MapLibre's buffers fixed, the Topo layer was 28% of the render thread in a pan, and over half of
that was `Mercator::ground_bounds`: to find which tiles a cell needs, the ground under its four edges is
projected from Web Mercator to NZTM (37 points, and 13 back for the scale there), and that was done in
every frame for every cell on screen and for the cells of the ring round it that are drawn ahead (all of
them at rest): 50 projections a cell, about 1,200 a frame with two dozen cells. A cell's ground does not
change while its generation lives, so a generation now remembers it, and remembers the ground of the
cells last wanted while that range of cells stays the same.

| Pan session, alternating builds, two runs each | Before | After |
| --- | --- | --- |
| Mean time in the layer per frame (`prepare mean`) | 1.25, 1.23 ms | 0.78, 0.68 ms |
| CPU, MapLibre's render thread | 9.8, 9.9 s | 9.0, 9.0 s |
| Frames while moving, late | 1 and 0 of about 1,200 | 2 and 0 of about 1,200 |

The late frames in both columns came in the first session after an install and launch, were 67 to
100 ms long and were not in the layer (its longest frame in those seconds was under 6 ms); see
"Measured and left".

## A pattern was compiled for every archive in the release

A profile of what was left of `release.decode` showed two fifths of it compiling regular expressions:
each of a release's 9,000 archive hashes, and each source's date, was checked with a pattern built for
that one check (`shared/.../tileapi/Metadata.kt`). The patterns are now built once, and a hash is checked
without one (64 lowercase hex digits, as before).

| Ten launches each, alternating, two sets | Before | After |
| --- | --- | --- |
| `release.decode` | 441 ms (399 to 528), 452 ms (407 to 499) | 265 ms (223 to 350), 251 ms (233 to 328) |
| `release.areasReady` (tile requests wait for it) | 493 ms, 503 ms | 317 ms, 302 ms |
| `map.fullyRendered` | 1,024 ms, 1,031 ms | 1,004 ms, 1,004 ms |
| First frame (`TotalTime`) | 470 ms, 476 ms | 452 ms, 465 ms |

## Closing comparison

Two things about the tables above came out at the end, and this section is the comparison free of both.

- **The view drifted.** Each loop of drags ends a little off where it began, and over the evening the
  camera moved out to open sea, where MapLibre has far less to draw. Runs within one table were always
  taken back to back on the same view, but figures in different tables are not comparable (a session over
  the sea cost the render thread 9.1 to 9.8 s on the first build and 8.1 to 8.4 s on main, not 15 and
  10). Here the camera was put back on the documented view before each build's runs.
- **The first "before" build carried an older Topo library.** It was main `56aa9f8` built with the
  `libbushline_topo.so` found in the main checkout's build directory, which was a build from before that
  commit. Its cold starts and the MapLibre comparison stand as differences between two builds, but the
  true start is `56aa9f8` with the library built from its own source, which is what is used here.

| Pan session at the documented view, alternating | `56aa9f8` | main `6c887a1` |
| --- | --- | --- |
| CPU, MapLibre's render thread | 17.0, 15.5, 15.4, 15.6 s | 10.3, 10.3 s |
| CPU, whole process | 26.1, 23.4, 23.3, 23.4 s | 19.8, 19.2 s |
| Mean time in the Topo layer per frame | 1.32, 1.31, 1.24, 1.30 ms | 0.82, 0.89 ms |
| Frames while moving, late | 0 of about 1,210 in each | 0 of about 1,200 in each |
| Battery current, mean | -129, -136, -147, -154 mA | -192, -191 mA |
| PSS after the second session (native / graphics) | 385, 394 MB (191, 203 / 88) | 377 MB (201 / 87) |

A third less render-thread CPU for the same frames, and about 50 mA more of the charger's current
reaching the battery while panning: the first battery difference of the pass larger than its spread
(six sessions against the older-library build gave -125 to -152 mA before and -175 to -194 mA after).

| Cold start, ten launches each | Start | main `6c887a1` | With the patterns compiled once (`b94fe9b`) |
| --- | --- | --- | --- |
| First frame (`TotalTime`) | 614 ms (586 to 742) | 470 ms (431 to 491) | 452 ms (423 to 505) |
| `map.ready` | 630 ms (564 to 701) | 430 ms (397 to 441) | 412 ms (390 to 450) |
| `map.fullyRendered` | 1,718 ms (1,473 to 1,948) | 1,024 ms (1,001 to 1,040) | 1,004 ms (965 to 1,023) |
| Main thread stopped for the collector | 633 ms (555 to 942) | 0 | 0 |
| Large objects freed by the collector | 666 MB (656 to 732) | 126 MB | 126 MB |
| `doc.parse` | 1,340 ms (1,222 to 1,521) | 369 ms (332 to 418) | 394 ms (339 to 447) |
| `release.decode` | 889 ms (635 to 1,011) | 441 ms (399 to 528) | 265 ms (223 to 350) |
| Longest Topo frame of the launch | 248 ms (227 to 295) | 50 ms (48 to 66) | 54 ms (51 to 58) |

The cold-start "start" column is the older-library build; the library does not bear on the launch
costs that changed (garbage, parsing and the driver's compiler).

## What the app does while nothing is asked of it, 2026-12-29

Counted on an emulator (Android 16, x86_64, API 36, the arm64 libraries translated, software Vulkan), the shrunk
`benchmark` build, main `f2853622` against the changes below, builds in turns, and counted again later the same day on a
new emulator. The host had other work (load 4 to 55), so only counts and CPU time are given here, no elapsed time.
Positions were fed once a second along a line at 1.2 m/s. None of it has been read on a phone yet.

**The recording's notification.** With the screen off the app itself costs little: 12 fixes, about 120 wake-ups of
all its threads, 12 syncs of the journal and 20 to 40 ms of CPU a minute, no wake lock, no alarm, one location
request (GPS, 5 s and then 3 m; the 3 m went later, see [what a rest costs](tracking-core.md#what-a-rest-costs-2026-12-30)). But every ten metres it posted its notification again, and that is work for the
system and for whatever else listens to notifications. Now only a new status is posted while the screen is off
(off route, no recent position, location off, paused), and the distance follows as the screen comes on.

| Recording, screen off, a minute | Before (7 windows of 60 or 90 s) | After (4 windows) |
| --- | --- | --- |
| Notifications posted | 6.7 to 8 | 0 |
| CPU of SystemUI | 100 to 273 ms | 13 to 47 ms |
| Wake-ups of the app's main thread | 53 to 59 | 23 to 30 |

So SystemUI alone used several times what the app did. The system server's share could not be told from the rest of
its work (280 to 633 ms before, 200 to 593 ms after). A second after the screen comes on the distance is right. Past the
first kilometre the words change every 50 m, so there the saving is a fifth of this.

**A phone lying still.** The compass published a reading every second even when it said the same, and each one drew
the interface again. A reading is now published when it shows as something else: a turn of a degree at once, one of
0.2° or a new margin of error within the second.

| In front, nothing touched, a minute | Before | After |
| --- | --- | --- |
| Frames of the interface | 61 to 65 | 0 to 3 |
| Wake-ups of its render thread | 124 to 126 | under 9 |
| CPU of the process | 580 to 1,330 ms | 70 to 250 ms, and once 1,100 ms soon after an install |

The sensor itself still wakes the main thread for each reading, about 20 times a second on the emulator, which gives its
rotation vector no slower although the app asks for 5. A phone in the hand still turns the tape and the map: a jump of 40°
and a turn of 0.3° a second were both followed.

**R8 and MapLibre.** The build kept all of MapLibre's Java because its C++ finds classes by name. The names are in
the library, so the build now reads them from there and keeps those 78 classes ([release.md](release.md)): the APK
goes from 18,262,729 to 17,755,145 B (2.8%), its dex from 5,017,004 to 4,551,588 B.

**Counted, and nothing to gain:**

- **A launch with everything stored** makes five requests and receives 784 bytes: the release pointer, the network
  pointer, and three that have not changed. The first launch fetches 24.5 MB on Wi-Fi (22.5 MB since, see the
  next section), 17.6 MB of it the walking network, which is fetched whole there on purpose.
- **Under Topo the vector tiles are still fetched**, 63 tiles and 0.9 MB in two sessions against 21 MB of Topo, as
  the land and water behind Topo while it loads.
- **The screen made again** (24 times in 75 s, by a fresh task) leaves the app's memory level: MapLibre 19 to 25 MB,
  the interface 9 to 10 MB, the rest 10 MB. On an emulator the native heap still grows by 4.7 MB a time. That is
  its graphics driver, which keeps a buffer for each render thread that ever was
  (`QemuPipeStream::allocBuffer` in `vulkan.ranchu.so`); no phone has that library.
- **In the background without a recording** the app used 0 and 20 ms of CPU in a minute, with 74 and 79 wake-ups of
  all its threads, 6 and 7 of them the main one's. Four losses of the network there brought no request.
- **Reads on the main thread at launch** (StrictMode, debug build): only the loading of `libmaplibre.so`. On the
  older phone that is over 71 to 84 ms after the process starts, as said above.
- **Setting the two Topo packs** happens on the main thread just before `map.ready`. The library needs 0.7 and
  1.1 ms for it on a desktop. The 60 to 180 ms that an emulator shows are its translator.

**Tried and left out: a baseline profile of the app's own code.** The APK carries only its libraries' rules (9.2 KB).
A trial with every class and method of the app added (`HSPLnz/bushline/**->**(**)**`, 10.3 KB) did not start faster.
Cold starts, five each, one after the other, load 11 to 15, main thread's CPU over the first 7 s: as installed 670 to
750 ms, compiled with the libraries' rules 610 to 720 ms, with the app's too 620 to 670 ms
(three starts; 660 to 720 ms in the round before).

## DOC data and place names as zstd, 2026-12-29

The app asks for a dataset as one zstd frame first, and for the gzip only when the server answers that it has no frame.
The app's own library unpacks it. Main `6e472bdc` against the change, builds in turns on an emulator (Android 16,
x86_64, the arm64 library translated), release builds, a server on the same machine, load 4 to 20. Median, lowest and
highest. No phone was measured. The frames were packed at level 19; the publisher's tool packs the same eight files
into 3,892,611 B, and the library unpacks those too.

| | Before | After |
| --- | --- | --- |
| Dataset files fetched by a first launch, 8 requests | 5,965,948 B | 3,917,568 B |
| All a first launch fetches | 24,538,085 B | 22,489,705 B |
| The same against a server that has no frames | 8 requests | 16 requests, the same bytes |
| First launch, line of 1.25 MB/s, 4 each: DOC data ready | 4,123 ms | 3,264 ms |
| … hut and track guide ready | 5,827 ms | 4,198 ms |
| … place names stored | 3,592 ms | 3,103 ms |
| First launch, line without a limit, 9 each: DOC data ready | 1,061 ms (968 to 1,205) | 1,199 ms (984 to 1,435) |
| … CPU of the process | 6,280 ms (5,910 to 6,780) | 6,980 ms (5,900 to 8,330) |
| Launch with the data stored, 14 each: DOC data ready | 258 ms (233 to 396) | 273 ms (216 to 334) |
| … CPU of the process | 4,765 ms (4,180 to 5,560) | 4,800 ms (4,340 to 5,350) |
| Peak memory (`VmHWM`), only the datasets missing, 12 each | 420 MB (381 to 444) | 447 MB (426 to 475) |
| The three DOC layers as they are kept | 1,528,610 B | 1,033,608 B |
| APK (GitHub channel, unsigned) | 8,851,201 B | 8,859,945 B |

- **The CPU of a first launch says little about a phone.** Android's gzip runs there as the machine's own code, the app's
  library through a translator: its first call took 90 to 163 ms, the later ones 3 to 4 ms for 2.6 MB. On a desktop
  JVM, with neither translated, a frame takes 32 to 46% of the time of Java's gzip (place names, 11.9 MB: 3.9
  against 8.6 ms, median of 15).
- **A launch with the data stored unpacks nothing.** A frame is kept under the hash of its own bytes, so it is checked
  like the gzip was, by hashing the packed file.
- **The peak is higher while the datasets install, and passes.** 27 MB in the table, 39 MB in a second round (433
  against 472 MB, nine each), 8 to 11 MB over a whole first launch. The likely reason, not proven: a gzip was checked as
  a stream, a frame is unpacked into one array first. One unpacked copy per dataset is held, as before. A few seconds later
  the app holds no more than it did (three each).
- **The second round**, nine each in turns, with the tile server that has the frames and its 3,892,611 B: a first launch had
  its DOC data after 1,215 ms with either build, and used 6,270 ms of CPU before and 6,380 ms after. With only the datasets
  missing, the DOC data took 579 ms before and 812 ms after, most likely the translator again.
- **The third round**, 2026-12-30, each build with the tile server of its time, a first launch in turns: 24,538,085 B before
  and 22,464,748 B after. With the dataset files on a line of 9 Mbit/s, five each, the DOC data was ready after 4,338 and
  3,353 ms, the guide after 6,151 and 4,329, the place names after 3,651 and 3,230. Without a limit, six each, the DOC data
  took 1,172 and 1,146 ms, and the CPU was 6,370 and 6,540 ms.
- **An update keeps what is there.** From build 15 with everything stored, the new build fetched no dataset, with and
  without a network, and the stored files stayed the same byte for byte.

Tried and left out: unpacking the whole frame in the library and copying it once is no faster and needs 3 MB more
(12.3 against 9.3 MB for the place names); letting one dataset unpack at a time did not lower the peak (454 MB).

## Measured and left

- **MapLibre's shader compiler at launch: tried and removed.** The first shader MapLibre compiles also
  builds glslang's tables of built-ins, about 90 ms of the render thread's first frames
  (`SetupBuiltinSymbolTable`). Building them on a thread of the app's own as it starts brought the Topo
  layer's first frame forward by about 155 ms, but the launch got slower, not faster: over ten launches
  each on one tree, first frame 468 ms (429 to 495) without it and 494 ms (456 to 552) with it, and
  `map.fullyRendered` 1,010 ms (997 to 1,055) against 1,076 ms (1,045 to 1,095). The extra thread competes
  with the launch, and the cover no longer waits for Topo anyway (next point). Not merged.
- **What a launch waits for now.** Topo's cells are all drawn about 870 ms after process start, and
  MapLibre reports the map fully rendered about 200 ms later: that event also waits for the DOC GeoJSON
  to be tiled and for labels to finish fading in, and the launch cover lifts on it. Lifting the cover
  once the basemap is drawn would show the map about 200 ms sooner with labels still fading in. That is
  a visible change, so it is the design lane's to decide.
- **MapLibre's own pipelines** are compiled by the driver at each launch too (about 105 ms of the render
  thread, `ShaderProgram::getPipeline`). Keeping them needs a pipeline cache inside the fork's C++, with
  its own lifetime to manage, for time that is no longer on the path to the map showing. Left.
- **`release.decode`** was about 260 ms off the main thread here, and most of the 125 MB one collection freed.
  Since 13 December the stored release and its cell indices are read as bytes (`StoredCatalogue`,
  `PublishedCells`). Reading the national release of 29 December (2.45 MB) now allocates 16 to 21 MB on a JVM, the file and
  the loading of classes included, and 13 MB once they are loaded. About 5 MB of it are the JSON trees of the layers'
  descriptors, which other code reads. The one collection of a launch frees about 19 MB on an emulator.
- **Aerial** holds 60 frames a second on this phone too: three pan sessions at zoom 15 presented 2,117
  to 2,222 frames with p99 16.7 ms and two or three gaps over 25 ms each, PSS 316 to 366 MB. Its render
  thread costs more than Topo's now does (12.2 to 12.8 s a session against 9.0 s), spread across
  MapLibre's per-frame work on every layer and source (render tree 26%, tweakers 12%, drawing 16%), with
  no one cost to take. The fork's second upstream change (fill layers rebuilding vertex attributes each
  frame, about 5% of the thread) comes with the next MapLibre release.
- **Native memory after zooming in and back out** was 150 to 185 MB allocated with the Topo library of that
  time, against 91 MB with the one before it. The library in Blood does not do it: on an emulator, zoom 12, twelve
  drags, in to 15 and back out three times with twelve drags after each, 90 MB allocated at the start, 71 to
  74 MB zoomed in, 86 to 102 MB back at zoom 12, and 77 MB after 20 s of rest. A second run, in an app already used for a
  while: 107 MB at the start, 88 to 114 MB on the way, 92 MB after the rest. To be read once on a phone.
- **A still map** draws no frames. Fifteen seconds at rest cost about 0.1 s of CPU, nearly all of it the
  compass, before a reading that shows nothing new stopped drawing the interface.
- **Late frames in a first session.** Three 38 s pan sessions run straight after an install and launch
  (one on the build before the ground was remembered, two after) had one or two frames 67 to 100 ms late.
  They were not in the layer, whose own longest frame in those seconds was under 6 ms, and a profile of
  another first session showed no pipeline being compiled. Compared directly, ten first sessions each of
  twelve drags, eight seconds after a launch: the build this pass started from had no late frame in
  2,972 moving frames, and the current one had one, 36 ms, in 2,985. The longer gaps did not come back
  and are not explained; the input comes from a host at load 25.
- **The main thread in a pan** (5 to 6 s a session): a third is touch dispatch, half of that Compose
  handing the touch to the map view; 8% is the screen recomposing when a drag ends. Nothing there is a
  performance fix without restructuring the screen.
