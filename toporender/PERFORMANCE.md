# Vector Topo renderer performance

This log covers the core changes merged in `5cf4886`. Additional [Android and browser measurements](../docs/field-performance.md#vector-topo) cover the phone, later viewport culling and connectivity recovery.
It is about the Rust renderer, which is no longer in the tree: check out `5cf4886`
to repeat it. The one in Blood that replaced it [has a record of its
own](blood/PERFORMANCE.md).
What building the maps takes, in Blood and in Rust, is [at the end](#building-the-maps).

This comparison uses revision `e89c405f3649dc62ab2b5d62190c3a74e81f881c`
as the baseline and the same two production packs on both builds.
The pack format stays at version 4. These changes reduce the cost of using
a tile after it arrives. Download sizes and on-disk pack sizes are unchanged.

## Where the time went

The original sampling profile put about two thirds of native preparation
time in mesh construction. Quantising the final arrays, growing buffers
and measuring every segment for dashes were expensive. A follow-up
profile with the checked-in benchmark shows where CPU time goes now.
Each column is a separate run. Shares include callees and can overlap.

| CPU samples | Detail, baseline | Detail, current | Overview, baseline | Overview, current |
|---|---:|---:|---:|---:|
| Total | 5,162 | 4,015 | 6,562 | 4,341 |
| Building the mesh | 64.7% | 46.5% | 66.7% | 52.9% |
| `hypotf64` | 5.2% | 0.3% | 5.5% | 0.3% |
| Converting to upload layout | — | 11.1% | — | 7.7% |

These profiles used gperftools at 1,000 Hz on CPU 8 with `tile_bench PACK
sizes`, repeating the detail key list 26 times or the overview list nine
times in one process. The elapsed-time measurements below ran without
the profiler.

- The pack reader reserves lists after checking the decode budget, handles
  pairs of short coordinate deltas together and uses a bounded size hint
  for decompression. The previous decode limits still apply.
- Strokes stay as references into the scene until the grid is known.
  Contours share quantised endpoints and skip dash calculations. Dashes
  still accumulate phase along the original path, including clipped parts.
  Polygon tessellation reuses scratch storage. A label's erase and print
  passes now share fill vertices, preserving the order and ink of each draw.
- Workers rebase triangle runs onto vertex buffer slices. The two-byte
  indices reserve `0xffff` for WebGL2 and use four-byte upload alignment.
  A triangle spanning too many vertices, or a mesh needing more than 128
  windows, falls back to four-byte indices. The public mesh still has
  `u32` indices. The cache charges the actual upload arrays and rasters.
- Native workers also compute an eight-byte box per 256 triangles or
  128 segments on large tiles. The cached-cell pass skips runs entirely
  outside the projected view, allowing for curvature, line width, caps and
  rounding. Short gaps stay in the draw to limit extra submissions. Paper,
  relief and the order of ink, erasure and knock-out commands are preserved.
  Drawing a whole frame directly avoids these visibility tests.
- The web worker writes the header and arrays into a standalone transferable
  `Uint8Array` without assembling a second tile in WASM memory. The page
  reads the header and stages slices from that buffer. Old four-byte
  worker messages remain readable. Ship the worker and page from the same
  build because an old reader cannot interpret the new optional index table.

## Workloads

Measured on Linux x86-64, Ryzen 9 5900X, RTX 3090 Vulkan (620.70.06),
Rust 1.98.1, wgpu 30.0.1 and Node 24.13.1. The web build used
wasm-bindgen 0.2.130 and the app's fat LTO settings without wasm-opt.
The benchmark fixes 29 keys in `tools/bench-render.py`.
It deliberately includes expensive tiles. It does not estimate the
frequency of different views in the app.

| Set | Tiles | Coverage |
|---|---:|---|
| Detail | 12 | Topo50 level 0, including Marlborough Sounds, Auckland, Wellington, Aoraki and Fiordland |
| Overview | 8 | Topo50 levels 2 and 3, including dense urban and alpine linework |
| Wide | 9 | Topo250 levels 0, 2, 3, 4, 5 and 6 |

Each key gets a warm-up and nine timed repetitions. Take the median per
key in each run, then the median across nine paired runs with build order
alternating. Times and work counts below are means of those per-key values.
Array and transfer sizes are totals. Memory figures are peaks. Measurements
were taken on a shared machine. Small changes in frame time are noisy.

## Tile preparation

Milliseconds per tile, baseline → current. Native preparation covers
decompression, decoding, meshing, dropping the scene and building the
upload layout including native visibility bounds. The separate decode and
mesh timings use independent runs, so they need not sum to preparation.
The WASM timing includes the production `worker_prepare` call and creation
of its JS result. It excludes the subsequent transfer, HTTP, page and GPU.
All of these tests exclude pack I/O, header parsing and GPU initialisation.

| Set | Decode | Mesh | Native preparation | WASM worker |
|---|---:|---:|---:|---:|
| Detail | 5.08 → 4.68 | 10.80 → 5.01 | 16.53 → 11.33 (−31.5%) | 21.87 → 14.97 (−31.6%) |
| Overview | 24.90 → 22.30 | 58.24 → 31.08 | 83.88 → 59.16 (−29.5%) | 119.21 → 78.43 (−34.2%) |
| Wide | 8.86 → 8.01 | 21.47 → 13.61 | 30.93 → 23.39 (−24.4%) | 45.77 → 33.69 (−26.4%) |

Both Topo50 sets prepared faster in all nine paired trials for both native
and WASM. The largest change was mesh time, down 53.6% on detail and
46.6% on overviews.

## Memory and transfer

GPU payload means vertices, aligned indices, segment instances and relief
samples, the bytes charged to the tile cache. Driver allocations, uniform
buffers and CPU metadata are excluded. The worker message also includes
its header. WASM memory is the maximum observed `memory.buffer.byteLength`
for a fresh worker running the group in order. This measures linear memory
capacity, which can grow and stay allocated. It excludes JS buffers and
does not measure the live heap. MB here and below means 1,000,000 bytes.

| Set | GPU payload, MB | Worker messages, MB | WASM memory, MB |
|---|---:|---:|---:|
| Detail | 62.15 → 48.11 | 62.16 → 48.11 | 50.59 → 27.33 (−46.0%) |
| Overview | 137.39 → 113.83 | 137.40 → 113.83 | 140.12 → 89.72 (−36.0%) |
| Wide | 42.81 → 36.90 | 42.82 → 36.90 | 67.44 → 32.44 (−51.9%) |

Summing the payload once for every tile in each national pack measures
cumulative upload volume. The app only holds a bounded subset at once.
No individual tile grew.

| Pack | Tiles | Baseline bytes | Current bytes | Change | Largest tile, MB |
|---|---:|---:|---:|---:|---:|
| Topo50 | 6,870 | 22,652,922,091 | 18,612,928,575 | −17.8% | 25.80 → 20.39 |
| Topo50 level 0 only | 6,252 | 17,458,560,604 | 14,233,523,004 | −18.5% | 10.47 → 7.32 |
| Topo250 | 17,748 | 1,061,081,252 | 956,368,488 | −9.9% | 11.78 → 10.99 |

A fresh native process reading the header and preparing just the Auckland
overview tile `2/54/185` peaked at 87.51 → 53.64 MB of glibc heap. Realloc
calls fell from 87,898 to 2,295. Wellington `0/218/678` peaked at
32.18 → 16.19 MB and Marlborough Sounds `0/210/679` at 15.60 → 11.28 MB.

## Rendering

The direct test draws one tile at 768 × 768 pixels. The cached-cell test
draws into 1088 × 576 at a 15° bearing with the app's Mercator placement
and a 400,000 work budget per slice. Full and close span one tile width
and a quarter of a tile width, respectively. Each repetition draws 40
direct frames or 24 cells and waits for GPU completion after each one.
Times include CPU encoding. Readback and upload are outside the timer.
Compare each column within itself, since these paths have different
submission patterns.

| Set | Direct full, ms | Direct close, ms | Cell full, ms | Cell close, ms |
|---|---:|---:|---:|---:|
| Detail | 0.418 → 0.406 | 0.272 → 0.258 | 0.356 → 0.366 | 0.255 → 0.248 |
| Overview | 0.979 → 0.916 | 0.494 → 0.502 | 0.716 → 0.737 | 0.497 → 0.338 |
| Wide | 0.402 → 0.394 | 0.261 → 0.254 | 0.343 → 0.346 | 0.251 → 0.205 |

The clearest time saving was the close overview cell, down 31.9% and
faster in every paired trial. Full-width cells cost 0.9–3.0% more on this
GPU. Testing boxes and binding extra vertex ranges can cost more than
they save when most of the geometry is visible. Individual sub-millisecond
timings varied substantially with system load. These are desktop results,
with no estimate of phone frame rate.

The renderer charges one unit per triangle index, six per line segment
and six per raster or paper quad. This measures the work the app schedules.
A slice here is a plates pass, excluding the final composition pass.

| Set | Close cell work | Close cell slices | Full cell work | Full cell slices |
|---|---:|---:|---:|---:|
| Detail | −28.2% | 2.17 → 1.75 | −4.1% | 2.17 → 2.17 |
| Overview | −66.9% | 4.13 → 2.50 | −13.3% | 4.13 → 3.88 |
| Wide | −61.2% | 1.78 → 1.33 | −5.9% | 1.78 → 1.67 |

## Local packs and build cost

The CLI and desktop viewer now keep the file open and read just the header
and selected ranges. The two viewer workers share a lock for seek and read
and can decode concurrently. The in-memory viewer entry point is unchanged.
Replacing the file by rename keeps outstanding reads on the same pack.

On BP25, four tiles from the 1,520,495,803-byte national pack, median
process peak RSS for `topo gpu` was 1,727,808 → 371,284 KiB across three
pairs. The CLI's initial read, decode and mesh stage took 2.6–3.8 s →
20.8–36.1 ms in those runs. This includes the cost of the old full-file
read and varies with the filesystem cache and machine load. The CLI also
creates a GPU device and computes a CPU reference. This comparison only
applies to local file users. The app already fetched compressed ranges.

The new code adds a small amount to each build. The production JS API and
all 15 JNI exports matched. The Android builds used NDK 28.2.13676358,
API 33, with 16 KiB load alignment for both ABIs.

| Artifact | Baseline bytes | Current bytes |
|---|---:|---:|
| WASM | 3,369,737 | 3,376,986 |
| WASM, gzip level 9 | 1,188,438 | 1,192,059 |
| Android arm64-v8a, stripped | 5,918,624 | 5,934,480 |
| Android x86_64, stripped | 6,504,128 | 6,524,760 |

## Fidelity checks

- For all 24,618 tiles, the benchmark encodes the worker output, decodes
  it and hashes the ordered triangle vertices with their ink, commands,
  quantisation grid, clipping, linework, dashes, scale and raster samples.
  It expands indices to allow shared vertices and normalises only the
  unused distance field on solid strokes. All hashes matched. The hashes
  use Rust's `DefaultHasher` for same-toolchain comparisons.
- The production WASM workers returned independent transferable buffers.
  The new reader decoded both builds' messages for all 29 keys. The
  per-key rendering inputs matched across worker versions.
- The timing harness compared the first run's 116 raw RGBA outputs byte
  for byte. All matched. A separate stress test drew four adjacent tiles
  at a time into 512 × 320 cells, with four camera centres, seven widths
  from 0.03 to 2.7 tile edges, five bearings, 1× and 4× samples, and
  alternating budgets of 400,000 and 3,200,000. All 1,120 frames matched
  direct rendering pixel for pixel within each build and had matching
  hashes between builds. Total scheduled work fell from 6,128,881,920
  to 2,000,104,332 units and plates passes from 6,440 to 2,916. This set
  deliberately includes many partial views and seams.
- The GPU images, CPU references and difference images for five 900 × 700
  windows were byte-identical to the baseline. Their sheet origins in
  pixels were BP25 (2600, 3300), BW17 (2300, 1950), BQ31 (2600, 3000),
  BA31 (2650, 3250) and BM35 (2900, 2400). BP25's GPU mean absolute
  error stayed at 1.86 against the CPU reference and 7.03 against LINZ.
- All 89 workspace tests passed with the real-pack flights enabled on
  NVIDIA Vulkan and GLSL ES 3.00 compilation required. A separate Mesa
  llvmpipe run reproduced the same failure on both builds in
  `topo-layer::tests::a_map_at_rest_matches_a_direct_render`. After an
  integer pan, three of 630,000 pixels exceeded the existing tolerance
  against a direct draw. The baseline and current images were identical
  to one another. No tolerances changed. Neither a mobile device nor a
  browser UI was exercised.

## Reproduce

Check out `5cf4886`, which still has the browser module and the script that
times it, and start in its `toporender/`. Use the same Rust toolchain and
locked dependencies for both revisions, a headless wgpu adapter, Python 3,
a recent Node with `structuredClone`, the `wasm32-unknown-unknown` target and
a wasm-bindgen CLI matching Cargo.lock. Use the default Cargo target
directories. The comparison stores raw CSVs and about 540 MiB of RGBA
readbacks under `out/paired/`. The full timing run takes several minutes.

```sh
packs="$HOME/.local/share/bushline/topo-packs"
P50="$packs/nz-topo50-20261124-d11095ba34c3.tpk"
P250="$packs/nz-topo250-20261124-6fe5c3ace70b.tpk"
sha256sum "$P50" "$P250"

base=e89c405f3649dc62ab2b5d62190c3a74e81f881c
mkdir -p out/baseline
git -C .. archive "$base" toporender web/package.json web/scripts/build-topo.sh |
  tar -x -C out/baseline
example=crates/topo-view/examples/tile_bench.rs
mkdir -p out/baseline/toporender/crates/topo-view/examples
# The original worker hands the logical mesh directly to the upload queue.
sed 's/\.into_upload()//g' "$example" > "out/baseline/toporender/$example"
(
  cd out/baseline/toporender &&
  cargo build --release --locked -p topo-view --example tile_bench &&
  sh ../web/scripts/build-topo.sh
)
cargo build --release --locked -p topo-view --example tile_bench
sh ../web/scripts/build-topo.sh

python3 tools/bench-render.py out/baseline "$P50" "$P250" out/paired --verify
python3 tools/bench-render.py out/baseline "$P50" "$P250" out/paired --runs 9 --rounds 9 --cpu 8
```

The pack SHA-256 digests, in order, were
`d11095ba34c3bd03ca2eb67512e1ce51f03ef22c9634585dce1d16e51a17c273` and
`6fe5c3ace70b4019de42e2132dfbc9eded089633f874f0489d19225d93f49305`.
Omit `--cpu 8` without Linux taskset or choose two available adjacent CPU
numbers. The first is used for native timing and both for Node. For a
smoke test use `--runs 1 --rounds 1`. Use `--report-only` with the original
round count to recheck the saved images and summarise existing CSVs.

For a single tile or a different pack, use the example directly. Keys are
level, column and row. Omitting keys for `sizes` or `verify` traverses the
entire pack. A `stress` key must have neighbours to the east, north and
northeast. `memusage` is the glibc heap profiler on this host.

```sh
for bench in out/baseline/toporender/target/release/examples/tile_bench target/release/examples/tile_bench
do
  memusage --no-timer "$bench" "$P50" sizes 2/54/185
  "$bench" "$P50" 9 0/210/679 2/54/185
done
```

The real-pack flight test needs a local BP25 pack with overviews. Build
one with `target/release/topo pack --sheet BP25 -o out/bp25-lod.tpk`
if necessary.
The CLI comparison also requires the [reference data](README.md#data-not-in-the-repo).
Run these from this directory.

```sh
cargo fmt --all -- --check
cargo clippy --release --locked --workspace --all-targets -- -D warnings
cargo clippy --release --locked -p topo-web -p topo-app --lib --target wasm32-unknown-unknown -- -D warnings
TOPO_TEST_PACK="$PWD/out/bp25-lod.tpk" TOPO_REQUIRE_GLSLANG=1 \
  cargo test --release --locked --workspace -- --include-ignored
cargo build --release --locked -p topo-cli
RAYON_NUM_THREADS=4 target/release/topo gpu --sheet BP25 --window 2600,3300,900,700 \
  --pack "$P50" --out out/paired/BP25
```

To reproduce the local-file RSS check on Linux, build `topo-cli` in
`out/baseline/toporender` too. Run each executable as a fresh process,
alternating order over three pairs. The CLI prints the load stage itself.
This Python wrapper prints the process peak in KiB.

```sh
(cd out/baseline/toporender && cargo build --release --locked -p topo-cli)
RAYON_NUM_THREADS=4 python3 - "$P50" <<'PY'
import os, subprocess, sys
bins = ["out/baseline/toporender/target/release/topo", "target/release/topo"]
for trial in range(3):
    for exe in bins:
        proc = subprocess.Popen([exe, "gpu", "--sheet", "BP25", "--window",
                                 "2600,3300,900,700", "--pack", sys.argv[1],
                                 "--out", "out/paired/BP25"])
        _, status, usage = os.wait4(proc.pid, 0)
        proc.returncode = os.waitstatus_to_exitcode(status)
        if proc.returncode:
            raise SystemExit(proc.returncode)
        print(exe, usage.ru_maxrss, "KiB")
    bins.reverse()
PY
```

## Building the maps

What `topo` and `topo-watch` took for the whole country when they replaced the Rust
programs, taken on 2026-12-29. Every file below is the same byte for byte from both, made
from the same data (release 67) and styles. What they take [now](#building-the-maps-faster)
is less.

| | | Workers | Load before | Wall | CPU | Memory held |
|---|---|---:|---:|---:|---:|---:|
| Topo50, 445 sheets, 1,528 MB | Blood | 14 | 5 | 2 min 0 s | 26 min 41 s | 2.8 GB |
| | Rust | 20 | busy, not noted | 28 min 56 s | 5 h 56 min | 12.7 GB with page cache |
| Topo250, 97 MB | Blood | 14 | 6, 18, 18 | 6.9, 7.5, 8.2 s | 84 to 102 s | 1.3 GB |
| | Rust | 14 | 14, 20 | 59.9, 54.5 s | 669, 638 s | 2.4 GB |
| Walking network, 17.6 MB | Blood | 14 | 5, 18, 20 | 1.9, 2.5, 2.1 s | 7 to 9 s | 0.7 GB |
| | Rust | 14 | 21, 20 | 8.7, 8.8 s | 17 s | 1.3 GB |
| The watch's map, 710 MB | Blood | 14 | 4 | 1 min 38 s | 21 min 38 s | 7.9 GB |
| | Blood | 5 | not noted | 3 min 15 s | 15 min 51 s | 4.6 GB |
| | Rust | 5 | 13 | 14 min 26 s | 64 min 14 s | 7.5 GB |

The two Topo50 builds ran nine hours apart, with other work beside them and other numbers
of workers, so they say what a build takes and not how much faster the program is. For
that, 40 of the 445 sheets, every eleventh by code, were built by both programs with 8
workers. They ran in two halves, Rust first in one and Blood first in the other, once
each, and the two builds of a half followed each other. The load was 8 to 36.

| 40 sheets, 234 MB | Blood | Rust | |
|---|---:|---:|---:|
| Wall | 41 s | 255 s | 6.2 times |
| CPU | 266 s | 1,953 s | 7.3 |
| Instructions in user space | 1,504 G | 13,973 G | 9.3 |
| Memory held, at most | 1.1 GB | 5.3 GB | 4.7 |

Other work on the machine moves the times by a fifth and more, and the instructions by less
than 1%. Threads that share a core make CPU time grow with the workers: the watch's map took
951 s of it with 5 and 1,298 s with 14.

**How it was measured.** A Ryzen 9 5900X (12 cores, 24 threads) with 64 GB, with other work
beside every build. The builds with 14 and with 8 workers ran at `nice 15` in a cgroup
each, those of the watch's map with 5 at `nice 10` and 19. Wall and CPU time and
instructions are the kernel's for the whole process (`wait4`, `perf_event_open`). The Rust
Topo50 is the exception: it is the build that was published, at `nice 10`, and its figures
are systemd's for its cgroup. Memory held is the peak of the process's own memory (`RssAnon`,
read every 20 ms; for the Rust watch map its peak resident memory). It leaves out the
GeoPackages, which the Blood programs map. Tools that show resident memory count those once
for each worker: 64 GB for the Topo50 build, whose cgroup never held more than 3.8 GB.

**What bounds the memory.** For Topo50 the number of workers: 5, 8 and 14 held 1.2, 1.6 and
2.8 GB. The watch's builder keeps every contour of the country in memory besides.

To repeat it, with the Rust from `3889b8b` (`cargo build --release -p topo-cli -p topo-watch`):

```sh
tools/build.sh
systemd-run --user --scope -p MemoryMax=22G -p CPUWeight=20 nice -n 15 \
  out/bin/topo pack --all-sheets --jobs 14 -o out/topo50.tpk --summary out/topo50.json
BLOOD_THREADS=14 out/bin/topo network --doc doc-tracks.geojson -o out/nz.tnk
BLOOD_THREADS=14 out/bin/topo-watch build --date 2026-12-28 \
  --places ../pebble/app/phone/places.json -o out/watch.tpk
```

`seconds` in the summary is the wall time, and systemd writes the CPU time and peak of the
cgroup to the journal when the build ends. The options for Topo250 are in `tools/national-pack.sh`.

## Building the maps, faster

Taken on 2026-12-29 on the same machine: the programs and scripts of `16c91a8a` and the
present ones in turns, two to five of each, with other work beside both (load 4 to 27).
With more than two turns the figure is the middle one.

| | | Before | Now |
|---|---|---:|---:|
| Topo50, 445 sheets, 14 workers | Wall | 121, 128 s | 108, 103 s |
| | CPU | 1,589, 1,672 s | 1,405, 1,318 s |
| | Instructions | 9,801 G | 8,023 G |
| | Size | 1,527.8 MB | 1,525.1 MB |
| 20 sheets of it, 8 workers | Wall | 12.0 s | 9.8 s |
| | CPU | 86 s | 70 s |
| the same, 20 workers | Wall | 8.1 s | 7.0 s |
| | CPU | 131 s | 109 s |
| Topo250, 14 workers | Wall | 7.0 s | 5.8 s |
| | CPU | 85 s | 72 s |
| | Instructions | 500 G | 400 G |
| | Size | 97.16 MB | 97.05 MB |
| The watch's map, 14 workers | Wall | 89, 97 s | 83, 87 s |
| | CPU | 1,175, 1,270 s | 1,084, 1,139 s |
| | Instructions | 9,854 G | 8,169 G |
| The watch's places and walks, 12 workers | Wall | 65 s | 17 s |
| | CPU | 124 s | 80 s |
| | Instructions | 1,109 G | 480 G |
| The watch's heights, 8 workers | Wall | 61, 65 s | 54, 54 s |
| | CPU | 476, 498 s | 419, 424 s |
| | Instructions | 3,800 G | 3,584 G |
| All of `watch.sh`, 12 workers | Wall | 3 min 40 s¹ | 2 min 30 s |
| `report` of 60 windows | Wall | 64 s | 2.7 s |
| | CPU | 69 s | 5.6 s |
| `compare`, 800 by 600 pixels of BW17 | Wall | 3.6 s | 0.3 s |
| `compare`, all of BW17 | Wall | 14.4 s | 10.7 s |

¹ The three rows above added up, the map with 14 workers.

The watch's map has a faster coder of its tiles as well, which came just before and is in
both columns: it took the map from 12,483 to 9,854 G instructions. Every tile of both packs
decodes to the content it had. The walking network, the watch's map, places, walks and
heights, and the pages and pictures of `report` and `compare` are the same byte for byte.

**A pack** spent 76% of its processor time in zstd, 14% on the projection, 6% on reading
the GeoPackages, and the rest on cutting, joining and coding. The workers are busy nine
tenths of the time, so the wall time is that processor time over the cores: from 8 workers
to 20 it falls by three tenths, as two threads of a core share it. zstd's level 19 now runs
with three settings of its own. On 2,056 tiles, every twelfth of both packs (509 MB, 134.4 MB
packed), each setting in turn on each tile:

| Setting of zstd | Size | CPU |
|---|---:|---:|
| Level 19 alone, as before | | 1 |
| Level 17 | +0.27% | 0.59 |
| 19, `btopt`, `minMatch` 4, `searchLog` 5, `targetLength` 256 | +0.08% | 0.62 |
| **19, `btultra`, `minMatch` 4, `searchLog` 5** | **-0.22%** | **0.80** |
| The same with `targetLength` 400 | -0.24% | 0.86 |
| 19, `minMatch` 4 | -0.22% | 0.90 |
| The smallest of these for each tile | -0.36% | all of them |

Another twelfth of the tiles came out 0.16% smaller with the settings taken, and the whole
of Topo50 0.18%. The two faster settings make smaller tiles too on BW17 in the Alps, but
larger ones over the country. A tile is made once and fetched often, so size went first.
Tiles decode as fast as before (all 30 of BW17's in 42.5 ms, 43.4 before). The style and
tiles below 256 KiB are smaller by the level alone and have it. Networks have it too: they
are named by their bytes.

**The watch's map** divided the relief sample by sample in the first pass of its blur, a
sixth of its processor time; that pass now takes eight at once. **The places** spent three
quarters of their time in one regular expression that began its search again at every letter
of a sentence. **The heights** have a check that now stops when it has seen enough.
**`report` and `compare`** read whole contours, hundreds of kilometres long, of which a
window shows a few; they now ask the index of long lines that packs are built with.

**Tried and left out.** Level 22 (0.04% smaller, 1.4 times the CPU), blocks of 64 KiB
(0.06% larger with the settings above), other hash and chain lengths and zstd's splitter
of blocks (0 to 0.4% larger). A writer of our own, which chose matches by what each
block's symbols really cost, in five rounds and with up to 4,096 attempts at each place,
came to 0.1 to 0.2% less than zstd in a hundred times the time. The watch's heights made
beside its places and map: 135, 141 and 175 s for all three, and one after another 145, 145
and 224 s, but 2,200 s of CPU in place of 1,400.

**What is left.** The projection of LINZ's degrees to metres, a seventh of a pack and a
quarter of the watch's map. It calls the C library sixteen times for each point, and
anything quicker moves some points by the last bit. The watch's builder does it over again
for the same forests, seas and coasts in each window: keeping the largest of them in memory
would save about a tenth of its processor time, for 130 MB and some 150 lines. The index
of a pack is not compressed: of the 182 kB that a client reads first of Topo250, 167 kB are
the index, for 17,748 tiles of which 14,745 are open sea.
