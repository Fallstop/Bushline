# Relief predictor measurements

Measured 2026-11-10 on this shared workstation, release build. Both complete
sheets include the default overview levels 2 and 3. All sizes below are bytes.

For every tile, decode the version-3 baseline, encode it with and without its
rasters (also removing raster draw items), and compress each at zstd level 19.
Repeat with fixed left, up, average, PNG Paeth and JPEG-LS MED residuals.
Residual arithmetic wraps modulo 256; missing neighbours are zero. The
per-tile CSVs and experiment executables remain in ignored `out/`.

| Compressed tile blocks, summed over all levels | BP25 (26 tiles) | BW17 (30 tiles) |
|---|---:|---:|
| Without rasters | 2,907,329 | 7,317,136 |
| Raw rasters | 5,097,059 | 10,620,014 |
| Left | 4,878,886 | 10,245,631 |
| Up | 4,567,543 | 9,906,894 |
| Average | 4,694,760 | 10,002,671 |
| Paeth | 4,632,562 | 9,925,801 |
| MED | 4,565,148 | 9,827,509 |

MED wins across all levels on both sheets and needs no per-row filter tags.
Up is slightly smaller on BP25 level 0 alone (2,973,387 versus 2,988,537),
but MED wins on BW17 level 0 (6,696,534 versus 6,724,547).

The marginal raster contribution is the difference between compression with
and without rasters, including their metadata and effects on zstd's dictionary:

| Level-0 tile blocks | BP25 | BW17 |
|---|---:|---:|
| Without rasters | 1,553,611 | 4,499,298 |
| Raw rasters included | 3,475,369 | 7,406,395 |
| MED rasters included | 2,988,537 | 6,696,534 |
| Marginal raster bytes before | 1,921,758 | 2,907,097 |
| Marginal raster bytes after | 1,434,926 | 2,197,236 |

| Complete pack, including style and index | BP25 | BW17 |
|---|---:|---:|
| Version 3 | 5,125,354 | 10,649,046 |
| Version 4 | 4,593,442 | 9,856,540 |
| Saved | 531,912 (10.4%) | 792,506 (7.4%) |

BP25 was freshly built using `topo pack --sheet BP25 -o out/new.tpk`.
BW17's initial vector build took 290.6 seconds. Its new pack was instead
assembled from the baseline's decompressed tile blocks, transforming only the
raster byte ranges before writing the pack. Every transformed raster on both
sheets was inverted and compared sample-for-sample. For BP25, that repacked
file also matches the fresh `topo pack` output byte-for-byte.

`topo gpu --sheet BP25 --window 2600,3300,900,700 --pack ... --out ...`
produces byte-identical GPU PNGs before and after. Both report MAE 1.85,
bad>32 1.02%, bad>64 0.09% against CPU, with the same 636,164 triangles,
177,897 line segments and 97 draw calls.

Decode restores samples only after `check::tile` has validated nonzero bounded
dimensions and the exact sample count. Reconstruction iterates rows to avoid
a division per sample. Unit/integration tests cover 1x1, 1xN, Nx1, rectangular
random data, extremes, wraparound and malformed dimensions/sample counts.

Five alternating baseline/new GPU runs after the row-iteration optimization:

| Run | Version 3 decode + mesh (ms) | Version 4 decode + mesh (ms) |
|---|---:|---:|
| 1 | 116.7 | 143.0 |
| 2 | 175.5 | 98.9 |
| 3 | 82.7 | 24.5 |
| 4 | 19.4 | 18.7 |
| 5 | 17.7 | 19.4 |
| Median | 82.7 | 24.5 |

The workstation was shared and load changed substantially during the runs.
These observations show no consistent regression, but do not establish a
speedup or phone performance. Earlier loaded baseline runs were
232.2/310.5/288.3 ms; the first implementation's alternating runs were
24.5/19.9/17.7 ms before and 29.8/20.5/154.9 ms after. Those prompted the
row-iteration optimization and the final comparison above.

Validation: `cargo fmt`, `cargo clippy --workspace --release --all-targets --
-D warnings`, and `cargo test --workspace --release` passed. Build/checks used
`-j 2`. No source samples, generated packs or rendered images are committed.

Self-review ledger (no delegated review, as instructed):

| Finding | Resolution |
|---|---|
| Inverse prediction could index malformed dimensions before validation | Restore samples only after `check::tile`; malformed-dimension tests pass |
| Per-sample modulo in decode adds unnecessary work | Iterate validated rows; reran tests and GPU timing |
| BW17 source rebuild consumed 290.6 seconds | Transform existing raw tile blocks; verify every sample; BP25 fresh/repacked files match exactly |
| Shared-machine timing varies widely | Record all paired samples; make no speedup or phone claim |
