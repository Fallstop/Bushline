# App performance pass, 2026-11-24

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
  `libmaplibre.so` (the fork's build directory) and `libbushline_topo.so` (`toporender/target`), which the
  packaged libraries match by build ID.

Battery current is the phone's reading net of the charge, so only differences mean anything, and they
were noisy here: runs of the same build differed by up to 80 mA, more than any change below moved it.

## Where it started (main `56aa9f8`)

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
