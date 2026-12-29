# Web performance

The original loading and rendering experiments follow. For the later local-first search, reference tiles, offline basemaps, recovery and GPU measurements see [field performance](field-performance.md).

How fast the web app (`web/`) loads and moves, how that is measured, and what each change bought. The latest
figures for loading are under [Loading, measured again](#loading-measured-again).
Started 2026-11-24. Everything before [The Blood renderer](#the-blood-renderer) was measured with the renderer
the site had until 2026-12-24, which was written in Rust. Its browser module is no longer in the tree. Its own
first measurements (2026-11-16/17) are in the git history of `web/` and `toporender/crates`.

## Measuring

```sh
cd web
pnpm build && pnpm exec vite preview --port 4173        # or any deployed build
node scripts/bench.mjs --url http://localhost:4173 --view topo50 --runs 3 --move
node scripts/bench.mjs --url … --device phone --cpu 4 --net fast4g
```

`scripts/bench.mjs` drives headless Chrome (`google-chrome-stable`, ANGLE on Vulkan) with
playwright-core. Each run is a new browser profile: a **cold** load, then a **warm** load in the same
profile after the service worker has registered. It reports, in ms since navigation start:

| Milestone | Meaning |
| --- | --- |
| `fcp` | First contentful paint (the app's shell). |
| `mapFirstRender` | MapLibre's first frame. |
| `topoReady` | The vector Topo renderer is compiled, has its pack header and can draw. |
| `topoFirstTile` | The first frame that holds a vector tile. |
| `topoComplete` | Every tile of the view is drawn (the layer's `drawing` state). The headline figure. |
| `docDrawn` | A DOC track, hut or campsite is on screen. |
| `blockingMs` | Total blocking time: what each main-thread task spends past 50 ms. |

It also sums bytes over the wire by kind and, with `--move`, replays a scripted pan and zoom (linear
easing, 0.9 s per step) and reports gaps between animation frames and the layer's own time per frame.

Views: `topo50` is zoom 13 in the Marlborough Sounds (the densest Topo50 scale), `topo250` zoom 9.5,
`country` the first visit's whole-country view (OpenStreetMap; too wide for vector Topo).
`--device phone` is a 412 x 915 viewport at 2.625 device pixels per pixel. `--cpu 4` slows the page's
main thread four times (workers are not slowed, so worker-bound steps look better than on a real
phone). `--net fast4g` is Chrome DevTools' preset: 9 Mbit/s down, 165 ms latency; it does reach
requests made by workers (checked: a 3.4 MB fetch took 3.2 s on the page and in a worker).

**Noise.** All of this round ran on a workstation with another job holding its load average between
12 and 39 on 24 cores, so absolute times are inflated and vary run to run. Comparisons are A/B: two
builds served side by side, measured in alternation, medians over all runs with the range given.
Bytes, request counts and long-task counts do not depend on the load. Apart from the Blood renderer's
figures at the end, nothing here was measured on a real phone, and the GPU is a desktop one: frame-time
figures say what the main thread costs, not what a phone's GPU does.

## Where it stood (live site, before this round)

Main at `ea74462`, 2026-11-24, three runs each, medians.

| View and conditions | `fcp` | `topoReady` | `topoComplete` | `blockingMs` | Bytes, cold | Bytes, warm |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| topo50, desktop | 260 | 391 | 686 | 185 | 8.1 MB | 3.4 MB |
| topo50, phone, CPU x4, fast 4G | 1,276 | 3,835 | 5,449 | 1,186 | 7.2 MB | 1.4 kB |
| topo250, desktop | 248 | 423 | 1,104 | 169 | 10.8 MB | 1.0 MB |
| country, desktop (map idle 1,355) | 288 | - | - | 116 | 5.8 MB | 2.5 kB |

A cold topo50 load was 1.12 MB of renderer (wasm, compressed), 0.42 MB of script, 0.19 MB of fonts,
2.7 MB of DOC data and place names, and 2.8 to 4.1 MB of pack ranges (two 256 kB header requests,
then tiles). Panning and zooming held 60 frames a second on this machine in every run (frame gap p95
16.7 ms, the layer's own time p95 1.9 ms on the desktop, 5.9 ms on the slowed phone profile), so
this round went after loading.

## What changed

In the order they landed. "Local" is the A/B described above; the deployed site's figures are under "Live" below.

### DOC layers load in MapLibre's worker

The DOC tracks, huts and campsites reach MapLibre as `blob:` URLs so that its worker would fetch and
parse them. MapLibre's worker treats any URL with `://` that is not http(s) as a protocol only the
page knows, so it asked the page to fetch each one: the page parsed the collection and cloned it to
the worker (465,000 values in all), and MapLibre 6 then cloned what it had loaded back to the page.
The worker now fetches the blob through a protocol of its own (`maplibre.worker.ts`) and keeps it.

### Vector tiles are kept from the first visit

The service worker kept pack ranges, but it only takes control after the first visit has fetched its
tiles, so the second visit downloaded them again (3.4 MB above) and could not start offline; its
clean-up also kept one pack at a time, so Topo50 and Topo250 emptied each other's cache. The page and
its tile workers now use the Cache API themselves (`packCache.ts`).

Both together, topo50 on the phone profile with CPU x4 and an unthrottled network, nine runs a side
in three alternating rounds (load average 18 to 33), median and range:

| | `topoReady` | `topoComplete` | Long tasks | `blockingMs` | Longest task |
| --- | ---: | ---: | ---: | ---: | ---: |
| Cold, before | 1,737 (1,458-3,087) | 2,788 (2,320-4,501) | 14 | 1,343 (864-2,543) | 503 |
| Cold, after | 1,189 (1,109-1,780) | 1,955 (1,644-3,003) | 10 | 743 (452-1,468) | 378 |
| Warm, before | 1,632 (1,330-2,494) | 2,650 (2,106-4,081) | 13 | 1,209 (826-2,380) | 499 |
| Warm, after | 930 (858-1,116) | 1,648 (1,479-1,956) | 9 | 609 (519-863) | 325 |

On the desktop profile, three runs: the second visit's transfer fell from 3.2 MB to 5 kB and its
`topoComplete` from 848 to 517 ms.

### Vector Topo starts with the page, and first on a slow link

The renderer, the pack pointers and the pack header were asked for only once the map and its style
existed. Now the pointers and (opening on a view vector Topo draws) the renderer are requested from
`index.html`, and the header as soon as the app's code runs (`topoBoot.ts`). In the request log of a
cold phone-profile load on fast 4G the renderer's download began at 219 ms instead of 896 ms.

What the first view does not need no longer shares the link with it. Topo250's header (256 kB)
waits for Topo50's first view unless the map opens on Topo250. On a link that was slow to deliver
the app's own code (`lib/link.ts`: under about 12 Mbit/s, judged from Resource Timing), DOC's
1.5 MB follows the basemap's first view, and tiles ahead (one of them 1.3 MB) and Topo250 follow
DOC. On a fast link DOC still loads alongside, as before.

Phone profile, CPU x4, six runs a side in two alternating rounds, medians:

| | `topoReady` | `topoComplete` | `docDrawn` |
| --- | ---: | ---: | ---: |
| Unthrottled, cold, before | 937 and 940 | 1,419 and 1,423 | 1,313 and 1,473 |
| Unthrottled, cold, after | 631 and 650 | 1,243 and 1,436 | 1,229 and 1,452 |
| Fast 4G, cold, before | 6,472 and 6,451 | 7,084 and 6,863 | 2,650 and 2,578 |
| Fast 4G, cold, after | 4,804 and 4,772 | 5,910 and 5,880 | 6,866 and 6,847 |

The 4G rows are from the local preview server, which sends the renderer uncompressed (3.4 MB, three
times what the deployed site sends), so they overstate both the times and the gain; and they were
taken before the renderer's request moved into `index.html`. The trade is visible in the last
column: on a slow link the tracks and huts now arrive a second after the basemap instead of four
seconds before it, drawn over an empty sea.

Two faults went with it. A map opening zoomed out on Topo250 was called "too wide" for a moment by
Topo50 alone, which showed (and fetched) OpenStreetMap until Topo250 attached; the layer now waits
for Topo250 there. And between 640 and 2,560 m per pixel the page guessed vector Topo would draw
when it would not, leaving a blank map until the renderer arrived to say so (map idle 1,498 ms to
721 ms on the desktop profile at zoom 6.5, two runs).

### A fast zoom asks for no tiles until it slows

Every pack level a zoom passed through was downloaded, decoded and uploaded, and usually gone before
it could show. A zoom faster than 1.5 octaves of scale a second that has already covered more than an
octave now asks for nothing new until it slows (`zoom_hold` in `toporender/blood/web/layer.blood`). One step (a double tap,
the zoom buttons) is an octave and loads as it goes, as before. Pack bytes requested during one
animated zoom, desktop profile, against what the view it ends on needs:

| Zoom | Before | After | Opening there directly |
| --- | ---: | ---: | ---: |
| 13 to 10 in 0.8 s | 7.02 MB | 5.19 MB | 3.26 MB |
| 13 to 8 in 1.5 s | 12.38 MB | 5.88 MB | 3.95 MB |
| 9 to 13.5 in 1.5 s | 5.44 MB | 3.28 MB | 2.26 MB |
| 13 to 8 in 4 s (eased; fast only in the middle) | 15.67 MB | 12.91 MB | 3.95 MB |
| 13 to 12 in 0.3 s (one step) | 2.62 MB | 2.62 MB | - |

Holding from the first fast frame instead reached the "directly" column in the first three rows,
but delayed the tiles of a single step until its animation ended; that was not taken.

### A first visit shows its map before fetching vector Topo's renderer

A first visit opens on the whole country, which vector Topo does not draw. Two things made that slow.
The page guessed, from the zoom alone and against a stale limit (2,560 m per pixel where the layer's
is 640), that vector Topo would draw, so it hid OpenStreetMap until the renderer had downloaded,
compiled and said otherwise: a phone on 4G looked at bare sea for the length of a megabyte download.
And once the guess was right, the renderer and both pack headers were still fetched at once, beside
the tiles, type and relief on screen. Now the renderer starts at once only where vector Topo draws,
and otherwise after DOC; on a slow link DOC in turn follows the map's own first view. Figures under
"Live" (`osmDrawn`).

### Smaller things

- **Brotli made at build time.** Cloudflare compresses as it sends, at a low setting. The deploy now
  leaves a Brotli 11 copy beside each script, stylesheet and the renderer, and the Worker serves it:
  renderer 1,123 kB to 867 kB, MapLibre 289 to 234 kB, its worker 146 to 122 kB, React 69 to 59 kB.
- **The ruler** redrew its canvas on every frame of any pan with north or south in it: 3.5 to 3.9% of
  the page thread's work in two profiles of a scripted pan (CPU x4), 0.1% after.
- **Tile workers start with the early boot.** Made with the layer, they were still loading when its
  first frame asked for tiles, and the page finished its own set-up and then waited on them. A warm
  load on the desktop profile is complete in 339 to 344 ms where it took 380 to 397 (three rounds of
  four runs); on the phone profile with the CPU slowed, 20 to 80 ms sooner. Cold loads, which wait on
  the download, are unchanged.
- **Elevation workers** (two) start on first use; vector Topo draws no relief.
- **Pack pointers carry `headBytes`**, so the first request asks for the header exactly (121 kB and
  182 kB) instead of 256 kB each.

## Live

The deployed site, phone profile, CPU x4, fast 4G, three runs each, medians; measured within the
same hour on a quiet machine (load average 1 to 10). "Before" is main at `a4bb039`; the three pushes
are `e694a0f` (DOC in the worker, the pack cache, the early start and slow-link order, the first zoom
hold), `e3fc100` (first-visit order, the ruler, review fixes) and `a671081` (Brotli).

| Cold load | Before | `e694a0f` | `e3fc100` | `a671081` |
| --- | ---: | ---: | ---: | ---: |
| topo50 `topoReady` | 3,850 | 2,406 | 2,445 | 2,046 |
| topo50 `topoComplete` | 5,254 | 3,502 | 3,643 | 3,139 |
| topo50 `docDrawn` | 2,408 | 4,388 | 4,561 | 3,998 |
| topo50 `blockingMs` | 657 | 287 | 418 | 285 |
| topo50 bytes until 3 s after complete | 7.21 MB | 4.82 MB | 4.82 MB | 4.48 MB |
| country `osmDrawn` (first visit) | 5,296 | 2,531 | 2,120 | 2,037 |

| Warm load | Before | `e694a0f` | `e3fc100` | `a671081` |
| --- | ---: | ---: | ---: | ---: |
| topo50 `topoComplete` | 1,889 | 1,291 | 2,586 (load 10) | 1,409 |
| topo50 `blockingMs` | 590 | 246 | 978 (load 10) | 281 |
| country `osmDrawn` | 1,758 | 1,066 | 1,239 | 1,028 |

After the last push of the round (`e545be2`: early tile workers and review fixes) the same three
runs gave 3,161 ms cold and 1,342 ms warm for topo50 `topoComplete`, and 2,018 ms for the first
visit's `osmDrawn`.

So on a phone-class device on 4G a shared link to a Topo view is complete in 3.1 s where it took
5.3 s, and a first visit has a map in 2.0 s where it took 5.3 s. The price is the one described
above: on such a link the DOC overlay now follows the basemap (4.0 s) instead of preceding it (2.4 s).

Desktop profile, unthrottled, three runs: topo50 `topoComplete` 580 to 552 ms cold (428 and 494 in
between; within noise of each other) and 550 to 420 ms warm; a second visit transfers 4.6 kB where it
transferred 3.45 MB. topo250, against the morning's baseline: 1,104 to 554 ms cold, 906 to 452 ms
warm, and 1.0 MB to 4.6 kB on the second visit. The scripted pan and zoom still held every frame
(gap p95 16.7 ms, the layer's own time p95 under 1 ms).

Other checks on the deployed site: a second visit with the network off now draws vector Topo (it
failed before, having no header or tiles kept); Chrome is sent the Brotli copies (renderer
868,382 bytes, was 1,123 kB; scripts 336 kB in all, was 415 kB) and a client that takes only gzip or
nothing gets the edge's own encoding as before; time to first byte through the Worker is the same
30 ms as the static path once warm.

Moving the map, on the deployed site after these changes (one run each, quiet machine): on the phone
profile with the CPU slowed four times every frame of the scripted pan and zoom was on time (gap p99
16.8 ms, the layer's own time p95 2 to 4 ms), with or without the 4G limit; on 4G, 13 of 331 frames
of the pan over new ground had a tile still on its way. Six rounds of pans and zooms across both
packs (about 400 tiles fetched) left the JavaScript heap where it started (12.5 MB after the first
round and after the sixth) and the tiles' GPU memory between 4 and 123 MB with the view.

## The Blood renderer

Since 2026-12-24 the site draws Topo with the renderer written in Blood, and starts its tile workers from
`index.html`. The figures compare it with the site before, on a OnePlus 6T in Chrome: medians of five rounds
in turn. "Picture" is the end of the first frame with no visible tile missing.

| Milliseconds, before / now | Topo50 cold | Topo50 warm | Topo250 cold | Topo250 warm |
| --- | ---: | ---: | ---: | ---: |
| Picture | 1170 / 642 | 1154 / 491 | 1280 / 596 | 1249 / 494 |
| First contentful paint | 380 / 460 | 384 / 364 | 380 / 400 | 372 / 364 |
| Main thread blocked | 442 / 108 | 447 / 88 | 269 / 101 | 284 / 62 |
| Longest layer frame at the start | 341 / 7 | 369 / 7 | 267 / 13 | 275 / 12 |

On the desktop's phone profile (CPU x4) the picture came after 840 ms instead of 1342 on Topo50, cold, and after
2395 instead of 3195 with fast 4G. A settled frame with its GPU work takes 38 ms on the phone instead of 45 on
Topo50, and 46 instead of 55 on Topo250. The module is 0.76 MB instead of 3.40, or 211 kB instead of 878 with
Brotli 11.

Worse than before: the first paint of a cold visit, by 20 ms on Topo250 and 80 on Topo50. The workers' modules
also show more memory at a first view of Topo250, 74 MB instead of 50, but about 24 of that is room not yet used,
which takes none. After moving about it is the lower of the two.

The other tables, what each change gave and what was dropped are in
[toporender/blood/PERFORMANCE.md](../toporender/blood/PERFORMANCE.md).

## Loading, measured again

2026-12-29. The site before this round (`1e5826bc`) and after it were loaded in turns, in a new order each round,
on the workstation (24 threads, load average 5 to 40). A local server sent both as the Worker does: HTTP/2 and the
Brotli copies. "Phone" is the phone profile with the CPU slowed four times. "4G" is a link of 9 Mbit/s
down and 1.5 up with a round trip of 60 ms, TCP's slow start, and answers in the order of the priorities the
browser asks for. The link of `bench.mjs --net fast4g` is as fast, but it only delays each answer.

"Picture" is `topoComplete`, or `osmDrawn` for the country, which is what a first visit opens on. Medians, ms.

| View | Window, link | Pairs | First paint, before / after | Picture, before / after | Difference of the picture, 95% interval |
| --- | --- | ---: | ---: | ---: | ---: |
| Country | phone, 4G | 40 | 1,096 / 1,070 | 2,057 / 1,571 | -372 [-452, -289] |
| Country | desktop, 4G | 32 | 864 / 860 | 1,841 / 1,466 | -321 [-1,706, -276] |
| Country | phone, `fast4g` of the bench | 7 | 1,084 / 1,084 | 2,082 / 1,611 | -394 [-521, -381] |
| Country | phone, no limit | 28 | 414 / 386 | 1,010 / 916 | -109 [-131, -58] |
| Country | desktop, no limit | 8 | 128 / 132 | 312 / 281 | -29 [-75, 24] |
| Topo50 | phone, 4G | 19 | 1,076 / 1,080 | 2,476 / 2,496 | -1 [-23, 33] |
| Topo250 | phone, 4G | 4 | 1,018 / 1,028 | 2,817 / 2,818 | 10 [-29, 21] |
| Topo50 | phone, no limit | 31 | 392 / 384 | 799 / 789 | -28 [-62, 26] |
| Topo250 | phone, no limit | 14 | 368 / 364 | 751 / 753 | 0 [-45, 68] |
| Topo50 | desktop, no limit | 7 | 164 / 164 | 264 / 265 | -11 [-30, 1] |
| Topo250 | desktop, no limit | 7 | 152 / 144 | 234 / 227 | -2 [-23, 7] |

So a first visit has its map sooner, and a link to a view of Topo opens as before: nothing was kept that changes it.
On 4G the country before came in two groups: near 1.8 s, and in a third of the visits (60 of 185) near 3.3. After, none
of 139 visits was in the second.
A screenshot of the country in both windows and of Topo50 on the phone is the same to the pixel.

The site as it was before the routing moved to Blood (`3889b8b`) took turns with them in most of these runs. No
difference between it and `1e5826bc` held from one run to the next.

### What changed

- **A first visit's map comes before place names and the guide.** Both were asked for as soon as the data started
  when the map opened on the country. Asking for the guide also let go of DOC's layers, which a slow link is meant
  to hold back until the basemap shows, so in a third of the visits 1.4 MB of tracks went ahead of the script
  of MapLibre's worker, and the map came after 3.3 s instead of 1.8. Now both wait on every opening that gets a map.
  Alone: 190 ms sooner in the median [107, 1,284] (eleven pairs, 4G). DOC's tracks now follow the map, near 3.2 s:
  285 ms later than before [160, 331] (eighteen pairs). So do vector Topo's renderer, which gets ready in the
  background, and the answers to a search typed in the first second or two.
- **That script is asked for with the app's own requests** where MapLibre draws the opening view, not when the map
  is made. Another 51 ms [43, 113] in the same runs.
- **So are the letters of the map's labels**, which its worker asks for only on reading a tile: 81 ms [55, 104]
  (twelve pairs, 4G), and nothing without a limit on the link.
- **A lost worker script is fetched again.** When only that script failed, the map stayed empty (or, on a view of
  Topo, without DOC's layers) until the page was loaded again. Now it is fetched until it arrives and MapLibre starts another
  worker: after one failure, without a limit on the link, the map is there about a second late.
- **The credits fetch an index of cells only for a layer with more than one licensor.** OpenStreetMap's is 72 kB and
  names one. A first visit downloads 7.31 MB instead of 7.38, most of it after the map is there.

### Where the time goes now

- **On 4G a view of Topo is there when its bytes are.** For Topo50 on the phone profile that is 1.97 MB: tiles
  944 kB, scripts 516 (138 of them the workers'), renderer 208, pack header 122, fonts 107, layer descriptions 58.
- **Without a limit on the link it is the page's thread**, so a warm visit takes as long as a cold one: 780 ms and
  787 for Topo50 on the phone profile, although the service worker had to start for the warm one. Of those 0.8 s,
  running the scripts takes 60 ms, React's first render 150, MapLibre's set-up 100, its style 130 (half of it
  OpenStreetMap's layers, which are not showing), its first frame 100, and Topo's programs and first uploads 80.
- **Starting the tile workers from `index.html`** brought Topo250's picture 147 ms sooner [49, 408] and delayed the
  first paint by 12 ms, which is within the noise [-68, 40] (ten pairs, phone, no limit).

### Tried and not kept

Differences against the build without it, median of the pairs with its 95% interval, on the phone profile.

| | Pairs | Effect |
| --- | ---: | --- |
| Scripts, renderer and header at a low priority, so that the pointers and the tile worker's script overtake them on 4G | 35 | Topo50's picture 78 ms sooner [62, 89] and DOC 83, but the first paint 36 later [8, 84] |
| The same, but of the scripts only MapLibre's | 20 | Picture 122 ms sooner [83, 161], first paint 48 later [24, 80] |
| The service worker leaves `/assets/` to the browser's own routing | 11 | Warm Topo50, worker stopped before: 16 ms sooner [-50, 53], so nothing |
| MapLibre's worker made early on views of Topo as well | 7 | Picture 53 ms later on 4G [-8, 70] |
| MapLibre's worker script asked for in `index.html` | 7 | Country: first paint 100 ms later [64, 188], picture 200 later than from the app's code |

## DOC's data as zstd

2026-12-29. DOC's data and the place names, eight files of GeoJSON, come as zstd where the tile server has them so
([tile-api.md](tile-api.md)). They are 3.89 MB instead of 5.97 as gzip, and a first visit downloads 5.27 MB instead of
7.31. Measured as [above](#loading-measured-again), builds in turns, load average 1 to 9. "Ready" is when the data
worker can use the file. Medians, ms, and the median of the paired differences with its 95% interval.

| View, window, link (pairs) | Tracks ready | Place names ready | Guide ready |
| --- | ---: | ---: | ---: |
| Country, phone, 4G (8) | 3,157 / 2,635 | 6,718 / 5,528 | 8,421 / 6,272 |
| | -522 [-528, -503] | -1,190 [-1,204, -1,169] | -2,146 [-2,162, -2,142] |
| Country, desktop, 4G (8) | 3,249 / 2,725 | 6,808 / 5,631 | 8,512 / 6,352 |
| | -532 [-563, -494] | -1,183 [-1,239, -1,155] | -2,159 [-2,212, -2,126] |
| Topo50, phone, 4G (8) | 4,281 / 3,759 | 8,601 / 7,189 | 10,485 / 8,323 |
| | -517 [-529, -511] | -1,404 [-1,426, -1,391] | -2,166 [-2,181, -2,146] |
| Country, desktop, no limit (12) | 224 / 220 | 465 / 419 | 466 / 415 |
| | -9 [-10, -3] | -45 [-54, -38] | -50 [-55, -38] |
| Country, phone, no limit (26) | 468 / 468 | 802 / 753 | 802 / 756 |
| | 2 [-3, 6] | -47 [-55, -40] | -47 [-56, -40] |

The map itself comes as before. On the phone's profile its picture of the country differs by 0 ms [-7, 14] on 4G and 2
[-6, 7] without a limit, the first paint by -6 [-12, 0] and 2 [-4, 6], and Topo50's picture without a limit by 10
[-3, 17] (24 pairs). Asking a tile server that has no zstd files costs DOC's data 0.1 s on 4G.

A page cannot count on the browser to unpack zstd (Chrome 159 has gzip alone for that), so the site brings a decoder:
Blood's, in a WebAssembly module of its own, fetched with the first file. The eight real files in Chrome, medians of six
rounds: milliseconds to unpack them all, and the most memory the page's process took for it in the worker.

| | Data worker | A page's thread slowed four times | Memory, MB | To download |
| --- | ---: | ---: | ---: | ---: |
| Browser's gzip | 87 | 335 | 84 | |
| Blood's zstd | 38 | 158 | 51 | 28 kB |
| fzstd, in JavaScript | 514 | 2,020 | 94 | 4 kB |

On a slow phone fzstd would have spent on the tracks the half second that the smaller file saves on 4G. The map's module
has the same decoder, but is 211 kB, and on a first visit it comes after DOC's data. Fetching the decoder with the
descriptor of the files, before them, changed nothing (13 pairs on 4G, 26 without a limit).

The files take turns in one instance of the decoder, which goes after five seconds without one. With an instance for
each file the page's process held 25 MB more at its most on the phone's profile, 283 MB, where it held 258 with gzip and
now holds 253. After 45 seconds it is at 132 to 135 in every case (medians of four rounds).

A gzip that a visitor already has, in the browser's cache or in an offline map, is used and not fetched again as zstd.

Measured again on 2026-12-30 with the server, the site and the packed files put together, against the main before them, load
average 0 to 8. On 4G, six pairs each, the tracks were ready 508 ms sooner on the phone's profile and 544 on the desktop, place
names 1,173 and 1,224, the guide 2,130 and 2,204. A first visit came to 5,266,211 bytes instead of 7,310,176 on the phone's
profile, 3,892,611 of them the eight files, which were 5,965,948. The phone's picture of the country came 3 ms [-1, 4]
later on 4G, of 1,360, over 48 pairs that ended with it, and 4 [-2, 9] of 564 over 40 without a limit; the site's scripts
are 1.1 kB longer. After 45 seconds the page's process held 133 MB there and 154 on the desktop, 136 and 156 before (four rounds).

## Once the site is open

Measured on 29 December 2026 in Chrome 159 on the workstation (load average 4 to 30), builds in turn.

**Moving the map.** No frame of a scripted pan came late, on the desktop profile or on the phone's with the CPU slowed
four times. Of the page thread's 4.4 ms a frame on Topo250, desktop, unslowed:

| MapLibre | The browser's own | Vector Topo | Garbage collection | The rest |
| ---: | ---: | ---: | ---: | ---: |
| 1.76 | 1.05 | 0.85 | 0.26 | 0.49 |

MapLibre also makes nearly all of the garbage, 616 kB a frame; vector Topo makes about 5.

Vector Topo's own time a frame on Topo250, milliseconds, median / 95th percentile / longest, three rounds:

| | Pan over new ground | The same ground again | Zoom |
| --- | ---: | ---: | ---: |
| Desktop | 0.2 / 0.8 / 3.2 | 0.2 / 0.7 / 2.9 | 0.4 / 3.4 / 11.0 |
| Phone's window, CPU slowed four times | 0.7 / 1.9 / 5.2 | 0.6 / 1.7 / 5.7 | 0.7 / 4.1 / 15.3 |

One frame of the zoom came late. Nothing here was worth a change, and the changes below leave these times and the
pictures as they were.

**Memory.** What the page's process holds to itself, Topo250, five moves and then no touch. Medians of three rounds, MB:

| Before / after | Desktop | Phone's window |
| --- | ---: | ---: |
| First view | 352 / 312 | 272 / 300 |
| After the moves | 386 / 378 | 331 / 321 |
| 14 s later | 367 / 254 | 313 / 234 |
| 44 s later | 243 / 163 | 207 / 154 |

The first two rows vary by up to 70 MB from run to run, so they say nothing; the last by less than 10.

- A tile worker that rests for ten seconds opens a fresh instance of the module, but the promise it had waited for at
  the start held the first one, so its memory, about 80 MB in all, was never freed. Loading the module now answers with
  nothing.
- Buffers that a tile worker keeps for the next tile, and the files the data worker has read, are given back when they
  are done with. An idle worker may not collect its garbage for minutes. In the tile workers 36 MB became 1.5, and
  in the data worker at the first view it is about half of what it was.
- The data worker's own objects are now the largest heap, 38 to 60 MB: the DOC data and 45,646 place names.

**Planning a route.** The planner waited for the link a tile at a time. A leg of 102 km took 6.0 s on 4G and takes 1.7,
and legs over 400 km came to nothing where they now take 4.5 to 5.2 s. The tables are in
[toporender/NETWORK.md](../toporender/NETWORK.md#in-the-browser).

Tried or weighed, and left:

| What | Why |
| --- | --- |
| Workers' memory grown by a page at a time, not 16 MB at first | The process holds the same |
| Asking for 64 or 128 MB and giving it back, so that the browser collects sooner | No difference |
| MapLibre with symbols that fade in (`fadeDuration`), which would spare it placing them on every frame | 7% of the page's frame, and labels would look different |
| Place names packed into one string and arrays | They hold 14 MB. The search would have to be written round it |
| The browser's own zstd for tile blocks | Under 10% of a detail tile by estimate, and browsers without it would still need the present code |

## Left alone, and why

- **The pack headers are not compressed.** With Brotli 11 Topo50's would be 84 kB instead of 122 and Topo250's 66
  instead of 182: by their size about 30 and 110 ms on 4G. Browsers ask for ranges without compression, so it needs a
  route of its own in the Worker or another form of pack.
- **Pages that a first view does not show** are about a third of the app's own script, some 25 kB compressed.
  Loaded when opened, they would save about 20 ms on 4G and could fail to open without a connection.
- **The pointers in the HTML itself** would save a round trip. The offline copy of the page is checked against
  its hash, and the page would have to be made again at every publish.
- **Topo250's tiles are large**: one zoom 9.5 view is 4 to 9 MB (single tiles of 1.0 and 1.6 MB).
  That is the pack's levels and tile size, which belong to the pack's publisher.
- **Real devices.** Neither the first round nor the last ran anything on a phone. The Blood renderer's figures did.
