# Performance

How fast the renderer written in Blood is against the Rust one it replaced on phones and on the web, what made
it so, what was tried without success, and where it is worse. Measured on 23 and 24 December 2026, with Blood
0.0.19. The renderer is built with 0.0.25 now, which changed little: see [The compiler](#the-compiler).

Three builds appear throughout:

- **Rust**: the renderer before it, on wgpu. `9a967bb` is the last commit that has it, and `c307eef` the last with its browser module.
- **Initial**: the first complete Blood port, before any tuning.
- **Final**: the renderer as it shipped.

The machines are a desktop (24 threads, RTX 3090) and a OnePlus 6T (Snapdragon 845, Adreno 630, Android 13).
**No other GPU has been measured**, and the Blood renderer has run on no other phone.

## Summary

Prepare is all the work on a tile before the GPU: read, decompress, decode, triangulate and lay out. Times are
means over the [tiles listed below](#how-it-was-measured): 12 dense Topo50 tiles close in (detail), 8 of
Topo50's zoomed-out levels (overview) and 9 of Topo250 (wide). Each tile counts at its fastest over the rounds.

| Milliseconds unless stated | Rust | Initial | Final | Final against Rust |
|---|---:|---:|---:|---:|
| **Desktop, one core** | | | | |
| Prepare, detail | 11.84 | 7.90 | 1.50 | 7.9 times faster |
| Prepare, overview | 58.14 | 40.58 | 11.40 | 5.1 |
| Prepare, wide | 23.97 | 18.45 | 5.23 | 4.6 |
| GPU, whole tile, detail | 0.378 | 0.325 | 0.157 | 2.4 |
| First full view of a fresh screen, 4 workers | 26.5 | | 4.4 | 6.0 |
| **Phone, one fast core** | | | | |
| Prepare, detail | 34.41 | 21.51 | 6.00 | 5.7 |
| Prepare, overview | 175.29 | 102.40 | 36.23 | 4.8 |
| Prepare, wide | 70.43 | 45.16 | 15.94 | 4.4 |
| GPU, whole tile, overview, each frame waited for | 28.57 | 18.77 | 10.54 | 2.7 |
| First full view of a fresh screen, 3 workers | 106.5 | | 16.4 | 6.5 |
| Longest frame of a scripted journey | 320 | | 22 | 14 |
| **Android app, on the phone** | | | | |
| Longest hold of the render thread at launch | 49 | | 11 | 4.4 |
| Mean time preparing a frame of a pan, Topo50 | 0.80 | | 0.42 | 1.9 |
| Memory after pans (PSS), Topo50 | 280 MB | | 343 MB | **23% more** |
| arm64 libraries | 5.97 MB | | 2.22 MB | 2.7 times smaller |
| **Website, Chrome on the phone** | | | | |
| Topo50 picture complete, cold | 1170 | 829 | 642 | 1.8 |
| Topo250 picture complete, cold | 1280 | 858 | 596 | 2.1 |
| Longest frame of the layer at the start, Topo50 | 341 | 112 | 7 | 49 |
| First paint of a cold visit to Topo50 | 380 | 352 | 460 | **80 ms later** |
| Module, Brotli 11 | 878 kB | 190 kB | 211 kB | 4.2 times smaller |

In the website's rows "initial" is the first Blood build of the site, which already had the first round of
native tuning. The app was compared once, between Rust and the Blood build it first shipped with, before
idle workers gave memory back (see [Memory](#memory)).

## How it was measured

- Builds took turns, and the one that went first changed each round, so that whatever else a machine was doing
  fell on all of them. The desktop was shared throughout (load 4 to 10), so differences there under about 2%
  mean nothing.
- Figures are minima of the rounds, or medians where said.
- The phone was kept between 34 and 38 °C, with the benchmark pinned to the fast cores. No setting was changed.
- "Cold" means nothing is kept between tiles, as on a worker's first tile. The Rust benchmark has no such mode.
- **The phone's GPU changes its clock.** It halves when frames are short or far apart, so a wait for one frame
  can double from run to run. Builds of the Blood renderer are compared by timestamps the GPU writes itself, with
  frames sent back to back. The Rust renderer could not be run that way, so against Rust there are only waited
  frames, which are good enough for a factor of two and not for ten per cent.
- Tiles were the same bytes for every build, from the published packs.

Every build had to draw the same map. The decoded scenes of every tile of both packs are identical from the
initial build to the final. 58 pictures of 29 tiles differ from Rust's in at most 0.034% of their pixels by more
than 2 levels of 255.

The tiles are:

- Detail: `0/210/679 0/210/680 0/211/679 0/211/680 0/199/683 0/219/740 0/170/647 0/218/678 0/193/646 0/150/621 0/228/708 0/181/655`
- Overview: `2/52/169 2/54/185 2/42/161 2/45/163 3/26/84 3/27/92 3/21/80 3/28/87`
- Wide, of Topo250: `0/52/169 0/54/185 0/42/161 2/13/42 2/12/41 3/6/21 4/3/11 5/1/5 6/0/2`

To repeat the native figures, with Blood on the path and a pack at hand:

```sh
blood build bench.main -o out/bench --release --lto full
out/bench PACK 5 0/210/679 2/52/169             # prepare, decode and mesh; TOPO_COLD=1, TOPO_GPU=1
TOPO_WORKERS=3 out/bench PACK fill 0/210/679    # a fresh screen
TOPO_WORKERS=3 out/bench PACK travel 0/210/679  # a journey, a line for each frame
```

Leave out `--lto full` and Blood 0.0.25 makes a decoder much slower than the app's (see [Known limits](#known-limits)).
Without arguments the bench lists its modes. In a checkout of `9a967bb`, `tile_bench`, an example of `topo-gpu`, prints the same lines for Rust.
The website's bench is `../../web/scripts/bench.mjs`; `../../docs/web-performance.md` explains it.

## Preparing tiles

Prepare / decode / mesh, milliseconds, one core.

| Fastest | Detail | Overview | Wide |
|---|---|---|---|
| Desktop, Rust | 11.84 / 4.76 / 5.16 | 58.14 / 22.38 / 29.16 | 23.97 / 8.33 / 13.98 |
| Desktop, initial | 7.90 / 3.97 / 2.79 | 40.58 / 11.76 / 25.41 | 18.45 / 4.55 / 12.88 |
| Desktop, final | 1.50 / 0.77 / 0.68 | 11.40 / 3.80 / 7.05 | 5.23 / 1.44 / 3.59 |
| Phone, Rust | 34.41 / 13.91 / 16.15 | 175.29 / 69.10 / 93.33 | 70.43 / 27.91 / 38.81 |
| Phone, initial | 21.51 / 7.89 / 9.54 | 102.40 / 26.01 / 65.61 | 45.16 / 10.62 / 31.46 |
| Phone, final | 6.00 / 2.38 / 3.08 | 36.23 / 11.81 / 23.84 | 15.94 / 4.46 / 11.17 |

| Fastest, cold | Detail | Overview | Wide |
|---|---|---|---|
| Desktop, initial | 9.86 / 3.99 / 4.69 | 44.59 / 12.23 / 28.14 | 18.95 / 4.58 / 13.35 |
| Desktop, final | 3.49 / 0.79 / 2.62 | 12.80 / 4.02 / 8.14 | 5.43 / 1.47 / 3.83 |
| Phone, initial | 31.53 / 9.26 / 17.90 | 126.87 / 33.11 / 83.00 | 52.78 / 13.40 / 36.24 |
| Phone, final | 12.03 / 3.23 / 8.62 | 45.77 / 15.25 / 29.97 | 19.45 / 5.98 / 13.27 |

The desktop took 7 rounds of 5 runs warm and 5 of 3 cold. The phone took 6 of 4 and 4 of 3, at 34.0 to 36.4 °C.

A screen of tiles through the whole pipeline, workers included, mean of six places. First full view, then settled:

| Fastest / median | Rust | Final |
|---|---|---|
| Desktop, 1 worker | 45.1, 127.6 / 48.3, 132.9 | 7.6, 30.7 / 8.5, 32.8 |
| Desktop, 4 workers | 26.5, 37.2 / 27.9, 39.8 | 4.4, 13.5 / 5.2, 14.8 |
| Phone, 1 worker | 146.2, 389.5 / 151.0, 398.1 | 26.6, 99.9 / 27.9, 104.2 |
| Phone, 3 workers | 106.5, 164.1 / 113.9, 187.0 | 16.4, 58.1 / 19.3, 61.9 |

## Drawing

### Why the phone's GPU does so much less

**Most of the phone's gain on the GPU does not come from the language.** The initial build, untuned, already drew
detail tiles in 9.5 ms where Rust took 26.3. Three things explain it:

- **The clock.** The largest part. In this benchmark wgpu leaves the GPU idle for about 4 ms of each frame, and the
  driver then often halves its clock. A renderer that calls Vulkan directly leaves it far less idle.
- **The processor's side of a frame.** About 2.3 ms more in the Rust renderer, and a wait 1.4 ms longer than
  the GPU's work.
- **The shaders.** Compiled ahead from GLSL for Blood, translated by naga for Rust. At equal clocks
  naga's composing pass took 1.58 times as long, and its plates pass 2.5 to 13% more.

With naga's shaders put into the Blood renderer, the plates pass of one heavy tile took 19.96 ms against 20.04 in
Rust: the same work at the same clock costs the same. A Rust renderer that called Vulkan itself should get
most of this too. That was not tried.

What tuning then won on the GPU is our own drawing method, and would carry over to any language as well.

### Figures

Timestamps, milliseconds, mean of eight tiles, frames sent back to back. "Full" is a whole tile on 768 pixels
square, "close" a quarter of its width.

| Full / close | Initial | Final | |
|---|---:|---:|---|
| Phone, frames | 12.75 / 4.87 | 6.79 / 3.82 | 47% and 22% less |
| Phone, cells | 9.41 / 4.70 | 5.68 / 3.67 | 40% and 22% less |
| Desktop, frames | 0.613 / 0.226 | 0.266 / 0.119 | 57% and 47% less |
| Desktop, cells | 0.509 / 0.223 | 0.248 / 0.131 | 51% and 41% less |

Each frame waited for, against Rust:

| Full / close | Detail | Overview | Wide |
|---|---|---|---|
| Desktop, Rust | 0.378 / 0.227 | 0.904 / 0.352 | 0.369 / 0.190 |
| Desktop, final | 0.157 / 0.104 | 0.416 / 0.172 | 0.149 / 0.091 |
| Phone, Rust | 26.3 / 16.8 | 28.6 / 17.1 | 22.3 / 14.3 |
| Phone, initial | 9.5 / 5.4 | 18.8 / 7.2 | 12.8 / 4.6 |
| Phone, final | 9.7 / 5.5 | 10.5 / 6.0 | 7.5 / 4.2 |

The desktop's rows here were taken a few hours before the last merge; the timestamps above show the merge changed nothing.

### A moving map

A scripted journey of about 1,400 frames over both packs, frames sent as fast as they go, 3 workers. The two
renderers do not do equal work (Rust draws the ring of cells ahead while zooming in, Blood while zooming out),
so take it as the cost of the same trip, not of the same drawing. Fastest / median of 6 to 8 runs.

| | Rust | Final |
|---|---:|---:|
| Desktop, processor time a frame, µs | 129 / 160 | 73 / 99 |
| Desktop, longest frame, ms | 14.4 | 6.1 |
| Phone, processor time a frame, µs | 1413 / 1716 | 506 / 723 |
| Phone, 99th percentile, ms | 12.8 | 11.6 |
| Phone, longest frame, ms | 320 | 22 |

## Memory

Peak of the whole process, MB, unless stated.

| | Rust | Initial | Final |
|---|---:|---:|---:|
| Desktop, detail tiles, one core | 26 | 60 | 33 |
| Desktop, overview tiles, one core | 72 | 148 | 101 |
| Desktop, overview tiles, 4 workers | 256 | | 213 |
| Desktop, journey, 3 workers | 315 | | 233 |
| Phone, detail tiles, one core | 45 | 47 | 32 |
| Phone, overview tiles, one core | 79 | 120 | 77 |
| Phone, overview tiles, 4 workers | 156 to 175 | | 122 to 139 |
| Phone, journey, 3 workers | 170 | | **230** |

The phone's journey, and the app, count more for Blood largely because it writes tiles straight into GPU memory
that the process has mapped, and Android counts only mapped memory. How much each renderer really holds on the
GPU cannot be read on this phone.

A worker keeps its scratch space for the next tile, which is much of the speed. In the app, one that has had
nothing to do for ten seconds now gives it back. In the desktop copy of the app's layer that took what the
process holds at rest from about 100 MB to 28 (Rust 26), and its resident size from 290 to 204 (Rust 239).
It was not measured on the phone, so the app's row in the summary is without it.

## The website

OnePlus 6T in Chrome, five rounds in turn, medians. "Picture" is the end of the first frame with no visible tile missing.

| Milliseconds: Rust / first Blood / final | Topo50 cold | Topo50 again | Topo250 cold | Topo250 again |
|---|---:|---:|---:|---:|
| Picture | 1170 / 829 / 642 | 1154 / 808 / 491 | 1280 / 858 / 596 | 1249 / 823 / 494 |
| First contentful paint | 380 / 352 / 460 | 384 / 372 / 364 | 380 / 356 / 400 | 372 / 364 / 364 |
| Main thread blocked | 442 / 97 / 108 | 447 / 141 / 88 | 269 / 46 / 101 | 284 / 45 / 62 |
| Longest layer frame at the start | 341 / 112 / 7 | 369 / 125 / 7 | 267 / 65 / 13 | 275 / 66 / 12 |

| Also on the phone: Rust / first Blood / final | Topo50 | Topo250 |
|---|---:|---:|
| Settled frame with its GPU work, ms | 44.9 / 40.1 / 38.0 | 55.0 / 49.5 / 45.9 |
| Zoom: frames later than 25 ms | 7 / 6 / 5 | 22 / 10 / 5 |
| Zoom: longest layer frame, ms | 6.9 / 3.5 / 4.3 | 145 / 18 / 12 |
| Workers' memory at the first view, MB | 100 / 76 / 90 | 50 / 49 / 74 |
| Workers' memory after moving about, MB | 105 / 78 / 90 | 128 / 114 / 84 |

Headless Chrome on the desktop, five rounds, time to the picture, Rust / first Blood / final:

| Milliseconds | Topo50 cold | Topo50 again | Topo250 cold | Topo250 again |
|---|---:|---:|---:|---:|
| Desktop window | 580 / 533 / 447 | 427 / 311 / 269 | 659 / 550 / 447 | 452 / 324 / 232 |
| Phone window, processor slowed 4 times | 1342 / 975 / 840 | 1280 / 960 / 821 | 1450 / 1001 / 779 | 1352 / 911 / 769 |
| The same on fast 4G | 3195 / 2875 / 2395 | 1431 / 1051 / 921 | 3887 / 3262 / 2799 | 1533 / 1114 / 907 |

The module alone, one worker on the phone, takes 10.2 ms a detail tile against 49.7 for Rust, 59.8 against 249.8 for
overview and 27.1 against 101 for wide (measured before the last merge, which left the page's time per frame as it was).

Much of the website's gain over its first Blood build is in how the page starts, not in the module: the site now
starts its tile workers from `index.html`.

The workers' memory above is the size of their modules' memories, and 16 MB of each is room taken in one step before the
first tile (`web/js/worker.js`). What is not written to costs nothing: of 74 MB at the first view of Topo250 Chrome holds
about 50. With a step of 64 kB instead, its page process held the same (294 to 317 MB against 303 to 363, three rounds each).

Where an overview tile's time goes in the module, under node: the mesher's last pass 11%, filling 21%, zstd 17%, writing the
answer 7%, variable-length numbers and points 8%, and nothing else above 4%. A detail tile spends 32% in zstd and 11% in the
mesher's last pass, a wide tile 27% in filling. No single step is left that would bring much by itself.

## The watch's tiles

`watch` draws the map of Bushline's Pebble watch on the phone, at 4, 8 and 16 m to the pixel, from the level 0 blocks
of a Topo50 pack that tells print's knockouts apart (`../style/README.md`). It uses no GPU. Measured on 29 December
2026 near Arthur's Pass, on one core of the desktop, with the library's build flags and Blood 0.0.19:

| Fastest of five, milliseconds | 4 m | 8 m | 16 m |
|---|---:|---:|---:|
| Open the head of one sheet | 0.2 | 0.2 | 0.2 |
| Read the blocks of nine tiles: 1, 1 and 2 | 4.2 | 2.7 | 3.5 |
| Draw and code those nine, about a screen | 3.8 | 4.0 | 5.3 |
| One tile, blocks at hand | 0.40 to 0.44 | 0.41 to 0.45 | 0.55 to 0.64 |

A city takes longest: the one block of the middle of Wellington reads in 26 to 32 ms, and nine tiles there take 4.7, 5.7
and 7.1 ms. The whole country's head opens in 0.5 ms. It adds 171 kB to the stripped arm64 library, or 91 kB gzipped.

A tile comes out the same whatever else is loaded and in whatever order, so tiles made on different days meet. For
that it needs every pack tile within 80 m of its ground: `topo_watch_needs` names them, and `topo_watch_tile` refuses to
draw without. Over the whole country no tile needs more than four. A pack tile that is not in the pack's index is open
sea.

```sh
out/bench PACK watch 4/2894/5759 16/723/1439    # times, as above: metres to the pixel, then the watch's tile
out/bench PACK watch seams 8/1446/2872          # 16 tiles, each by itself, against one large drawing
out/bench PACK watch > tiles.txt                # digests of every tile: two builds draw the same if these agree
```

How the map looks is written twice: in `../style/watch` for the server's tiles, and in `watch/look.blood` for these.
A pack has no names for what it shows, so `watch/kinds.blood` knows a mark by its place in the stack, its colour and its
width in `../style/topo50`, and a change to those there needs one here. An app that has not had it does not draw the mark.
After a change to `topo-watch/src/priors.bin`, run `watch/embed.py`.

## The compiler

Blood 0.0.25 took the place of 0.0.19 on 29 December 2026, with no change to the source. Both builds here have `--lto full`,
and ran in turn on one core of the desktop. It was busy (load 30 and more), so go by the instructions, not the times.

| 0.0.19 / 0.0.25 | Detail | Overview | Wide |
|---|---:|---:|---:|
| Prepare, fastest, ms | 1.50 / 1.48 | 11.76 / 11.04 | 5.20 / 5.25 |
| Prepare, cold, fastest, ms | 3.39 / 3.35 | 12.02 / 11.37 | 5.29 / 5.59 |
| Instructions | 1.4% fewer | 0.8% fewer | 0.4% more |
| Instructions, cold | 1.8% fewer | 0.9% fewer | 0.4% more |

- A journey takes 1.6% fewer instructions, a fresh screen 0.9% fewer, and the watch's tiles 1.8 to 4.1% fewer.
- The stripped arm64 library grew from 1.356 to 1.376 MB, and shrank from 715 to 709 kB with gzip.
- The website's module is 208 to 209 kB with Brotli 11, not 211, and a tile takes about 2% fewer instructions. That takes
  both `--lto full`, which 0.0.19 did not have for WebAssembly, and clang 22 or newer. With clang 20 the module is no smaller
  and no faster than before, and with thin a tile takes 1.1% more.
- The decoded scenes of every tile of both packs are identical, and so are the watch's 2,013,930 tiles.
- Sines, cosines and arc tangents are more accurate, which moves a corner by one step of the grid here and there: 394
  coordinates, and three bounds of the boxes for culling, in 302 of the 24,618 tiles. Pictures of those tiles differ in 18
  pixels in all.
- No phone has run it yet. Under emulation the arm64 build gives the desktop's scenes, and its triangles on 629 tiles.

## What each change gave

Prepare, mean milliseconds for detail / overview / wide, by round of work. Each row but the last is from the runs of its own
round, so rows differ by the noise between sessions too.

| | Desktop | Phone |
|---|---|---|
| Rust | 12.28 / 56.98 / 22.66 | 34.69 / 175.29 / 71.56 |
| Initial | 7.49 / 43.27 / 18.24 | 21.26 / 101.92 / 45.88 |
| After round 1 | 1.60 / 13.86 / 6.33 | 7.53 / 45.12 / 20.37 |
| After round 2 | 1.50 / 11.43 / 5.11 | 6.33 / 38.77 / 16.89 |
| Final | 1.50 / 11.40 / 5.23 | 6.00 / 36.23 / 15.94 |

**Decoding**

- Relief shading is restored along diagonals, 16 rows at a time, with byte shuffles: 2.4 ms to 0.11 ms of a detail tile on
  the desktop. A zip in steps of 1, 2, 4 and 8 bytes then took the phone's from 825 to 475 µs.
- Coordinates are unpacked in two passes over a window, eight points a turn: detail 1.13 to 0.86 ms, overview 6.3 to 4.0.
- A 128-bit form of that for the phone, where the wide one was slow: 3% of prepare there.
- A tile's points and samples are written into room kept from the last tile: about 0.4 ms of copying and page faults.

**Triangles**

- One sweep with a linked list of edges, no branch on the common paths, and one packed sort key: 130 to 32 ns a point on
  overview tiles, 137 to 29 on detail.
- Ear cutting for simple rings of up to 64 points, with the corners tested side by side: a further 7% on the desktop, and
  84 to 65 ns a point on the phone.
- Triangles of a polygon that repeats in a tile are kept: overview 12.7 to 11.4 ms.
- Crossings are snapped by pairs of edges, and a halo likely to cross itself skips the first try: 4% off a cold detail tile.

**Layout**

- Runs of indices in place of copied lists, whole-number shifts for the ground, eight corners at a time: a third off the
  detail mesh.
- A letter and its halo are one grown outline, so the letter need not be erased from the halo. With it Topo50's GPU data
  shrank by 15.6%, and no tile grew.
- Lists reserved by what a tile needs: 492 to 369 MB with 8 desktop workers on overview tiles, at no cost in speed.

**Drawing** (phone, full tiles, by timestamps)

- Blending off and nothing written on the plate a mark does not print on: 24% less.
- Overprinted lines sent as bends, two links to one triangle, in 16 bytes: with the first, 33% less.

**Moving**

- Tiles to load ahead are worked out only when the level or the area changes: 81 to 64 µs a frame on the desktop.
- Culling eight boxes at a time and finding runs by the 64-bit word: planning a cell 50 to 18 µs on the phone.
- Each worker has two tiles on order: first picture 115 to 91 ms with one worker.
- Uploaded sheets go back to the workers, who free them: 8% of the phone's frame time.
- The styles of both packs stay on the GPU: the longest frame of a switch back, 31 to 3 ms on the phone.
- Three workers on the phone, one less than its fast cores: a settled view in 66 ms, against 75 with four.

**On the web**

- Workers started from `index.html`, one of them compiling the module and ordering the first view: picture on the phone 864
  to 599 ms with the steps below.
- Programs, uploads and hatches readied in tasks of 10 ms between frames: first frame 79 to 9 ms.
- Vertex arrays kept for each tile: 974 to 543 GL calls a frame.
- Buffers sent back to their worker for the next tile: 9 to 28% of tile time in desktop Chrome.
- A worker at rest for ten seconds drops its module and opens a new one: 317 to 144 MB in the renderer process.
  The first instance was kept by the promise a worker had waited for at the start, until loading answered with nothing: 243
  to 163 MB in the process at rest, after moving about Topo250 on the desktop, and 207 to 154 in the phone's window.
- Its spare buffers are given back then too, not when the browser next collects garbage: 36 to 1.5 MB in the workers.

## Tried and dropped

| What | Why |
|---|---|
| Thin link-time optimisation on the phone | 12 to 15% slower |
| Profile-guided builds | 4 to 5% faster on the phone, 0 to 6% on the desktop. Left out: a profile must be kept up to date and trained on a phone |
| Lines fetched from a storage buffer | Whole tiles 2 to 5% faster, close views slower |
| Three, four or six links to a triangle | Four are 8% better on the desktop, and worse close in on the phone |
| Quads instead of triangles for lines | 7 to 32% slower on the phone |
| No discard in the line shader | 20% slower on the phone, no change on the desktop |
| Erasing marks as one triangle or strip | 3% faster, but moved more pixels than the rule allows |
| Paper composed without its quad | 6% faster on the phone; 3,579 pixels at tile edges changed plainly |
| Different ear limits for each processor | 1 to 2%, and the renderer would have to ask what it runs on |
| More spare cells, other gaps between drawn blocks, a coarser level of boxes | No gain beyond noise |
| Workers making tile cards and projections | 1% on the desktop, nothing on the phone |
| The 128-bit coordinate form on the web | 1 to 5% slower on the desktop, under 2% faster on the phone |
| Warming a web worker with a made-up tile | Its first tile came twice as fast, the picture no sooner |
| Building the web module for size | 9 to 16% smaller compressed, 9 to 29% slower |
| Lines fetched from a texture on the web | 10 to 14% slower on the phone |
| Web workers' memory grown by a page at a time, not 16 MB at first | The browser holds the same |

## Worse than Rust

- **Memory in the app.** 51 to 63 MB more by Android's count after a session of pans.
- **First paint of a cold visit to the website.** 20 ms later on Topo250 and 80 ms on Topo50 on the phone, though Topo itself
  shows half a second sooner. On a second visit it is no later.
- **Workers' memory on the web** at the first view of Topo250: 74 MB against 50, of which 24 are room that is not used yet
  and takes no memory. After moving about it is less.
- **The GPU process in Chrome** holds 5 to 11 MB more after the moves, on the desktop.
- **No x86_64.** Blood 0.0.25 does not compile for Android on it, so the app is for arm64 alone and an emulator translates it.
- **The web needs WebAssembly SIMD**, and draws with WebGL2 only. The Rust module ran without SIMD and could use WebGPU.

## Known limits

- One phone and one desktop GPU have been measured. Drivers differ: the Adreno's ignored multisampled images resolved
  straight into a small level of a texture, which cost the Rust renderer its hatches on that phone.
- In the app GPU memory is taken in blocks of 8 MB. With blocks of 32 the desktop's journey took 12% less processor time a
  frame and the longest frame of the switch back to a pack fell from 0.7 to 0.2 ms. On the phone that frame is 15 ms now
  and was 3 with the larger blocks (Rust 14). Small blocks leave less memory unused, and the app's sessions had no late
  frame. The website has no such blocks: each tile there has a WebGL buffer of its own.
- WebAssembly has no fused multiply and add, and its vectors are 128 bits wide, so the culling and layout code gains less
  there than natively.
- What a store was used for before can change the bytes that Blood makes from the same source. `web/build.sh` and
  `../../tooling/topo/build.sh` therefore start from an empty store.
- Without `--lto full` the compiler splits a large program into parts, and only its smallest functions are inlined from one
  part into another. With 0.0.25 the decoder's helpers stay calls that way, and a detail tile decodes in 1.39 ms, not
  0.77. The app, the website's module and the bench are built with it, which takes the split away. The native figures of
  the renderer above are of plain release builds by 0.0.19, which were 1 to 4% slower on the phone.
- Beside 180 degrees, over 18 open-sea tiles of Topo250, Rust's layer leaves nearly all of a cell blank and this one draws
  the sea.
