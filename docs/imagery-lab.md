# Offline comparative imagery benchmark

This is the non-UI producer for the [imagery explorer contract](imagery-explorer-contract.md).
The runnable tool is `tooling/imagery-lab/run.sh`; public output is
`data/imagery-lab/public/benchmark.json`, plus `assets/`. Existing full-park AVIF
experiment outputs remain unchanged. No imagery, dependencies, NAS, Git or deployment
operations are required. The parent owns review and publication; Opus owns the viewer.

## Scope and sources

The benchmark executes **88 core modes plus six bounded probes**, each on three
1024 × 1024 m EPSG:2193 scenes. All modes retain the same north-west pixel-grid origin
and ground extent. Tile rows run north to south. AVIF qualities 25/35/45/55/65/75 use
AOM speed 8, 4:2:0; WebP qualities 40/55/70/80/90 use method 4. Both use 0.25 and
0.5 m pixels and 256/512/1024/2048 px tiles. At 1024 px, the probes change only AVIF
speed to 6, AVIF chroma to 4:4:4, or WebP method to 6, at AVIF q45/WebP q80 and both
pixel spacings. **Quality numbers are not comparable across codecs.**

Imagery comes directly from the 54 retained SHA-256-pinned LINZ Tasman 2024–2025
0.25 m RGB COGs described in [the source experiment](abel-tasman-avif.md).
All 54 whole-file checksums and sizes are checked before preparation and in the
independent final validation. No source overview or previously encoded tile is used.
The native DOC park pixel-centre mask is applied. Sources and the boundary permit
CC BY 4.0 redistribution; attribution and public source links are in the public JSON.

| Scene | Bounds NZTM: left, bottom, right, top | Inspected content |
| --- | --- | --- |
| Anchorage | 1604352, 5465600, 1605376, 5466624 | Hut roof, visible sandy path/clearing, forest and beach |
| Forest | 1602304, 5465600, 1603328, 5466624 | Dense canopy, sunlit ridge, shaded gullies west of Anchorage |
| Coast | 1605120, 5466112, 1606144, 5467136 | Wooded headland and exposed rocky shore northeast of Anchorage |

Hotspots were selected from actual native source imagery and scene inspection,
not inferred from filenames. They identify visible features, not traversability.
The coastal candidate was moved away from a predominantly empty offshore area.
The bay, sea and non-park land are transparent because of the park mask, not a claim
that captured imagery is missing. `missingSourcePixels` is zero for every scene.

## Resolution, transparency and reference

Native crops are 4096² pixels, precisely aligned to the originals. The coarser
2048² image is a direct original-source 2×2 area average: RGB is weighted by
original alpha and rounded to nearest integer, half up. Output alpha is the minimum
of the four original binary alphas. This conservative support rule prevents filling
source/mask holes, while slightly eroding the park edge. Transparent RGB is set to
zero. No generation uses a lossy intermediate. Full-resolution original PNG
references are emitted as 64 lossless 512 px tiles per scene, with the same mask.
Every output tile, including entirely transparent tiles, is published.

AVIF uses Pillow/libavif, AOM, full-range 8-bit input, one codec thread, disabled
autotiling and explicit lossless alpha (`a:lossless=1`). WebP uses lossy colour,
`alpha_quality=100`, `exact=True`, and the specified method. Each decoded alpha
plane must equal the same-resolution source exactly; dimensions must match.
Same-resolution valid-pixel RGB RMSE/MAE are in byte units (0–255). RMSE is an
error magnitude, **not a perceptual quality score**. Comparing RMSE across
resolutions does not measure the detail lost by downsampling.

## Timing and byte accounting

Four persistent worker processes encode one tile per job. Memory-mapped prepared
arrays avoid copying whole scenes into each worker; preparation uses a 64 MiB GDAL
cache. Encode and decode each use one codec thread. Every section/mode batch has
an actual measured `wallS`: prepared-array reads, encode, decode, alpha verification,
RGB metrics, file hashes/writes, checkpoint writes and worker dispatch. Native COG
reads, masking, downsampling and reference PNG preparation are separate costs.

`encodeSumS` and `decodeSumS` sum elapsed calls across tiles. `taskElapsedSumS` sums
whole tile task elapsed time through hashing/metrics, before its final checkpoint
write. None is CPU time or parallel wall time. Encoding includes input-image creation
and writing the temporary encoded file; decoding includes file open and RGBA
materialization. `processingWallS` measures the full runner, including scene-array
hash verification, dispatch and result/checkpoint bookkeeping. `batchWallSumS` is
the sum of original measured batch walls. Shared-machine load and warm caches may
affect these one-pass desktop results. They do not measure browser or phone decode,
network latency, rendering, battery or cold-start production performance.

File `bytes` is the actual encoded file length. `containerOverheadBytes` is measured
as AVIF bytes outside top-level `mdat` payloads, or WebP bytes outside VP8/VP8L/ALPH
chunk payloads, including RIFF/chunk framing and odd-byte padding. `mediaPayloadBytes`
is the remainder, including compressed colour and alpha, not RGB alone.
`payloadBitsPerValidPixel` and `fileBitsPerValidPixel` divide the respective totals
by valid pixel count and multiply by eight. These include the cost of empty tiles;
they are policy-specific compression measures. Filesystem allocation, references,
JSON inventories and network headers are not codec container overhead.

## Exact aggregate-estimate fields

Every mode has an entry in `estimates`:

- `modeId`: join key into `modes`; `baseOnly`: always true.
- `sampledValidAreaKm2`: sum of same-resolution valid pixel counts × resolution² / 1e6.
- `sampledFootprintKm2`: three complete scene squares, 3.145728 km², including transparent area.
- `perValidKm2`: rate fields described below, per valid km².
- `park`: `areaKm2=235.615549`, plus the scaled rate fields.
- `national`: `areaKm2=268000`, plus the scaled rate fields; an illustrative scenario.

Each rate/scenario field is an object `{central, min, max}`. Fields and units:

| Field | Rate unit | Scenario unit |
| --- | --- | --- |
| `bytes` | encoded bytes / valid km² | encoded bytes |
| `containerOverheadBytes` | container bytes / valid km² | container bytes, already included in bytes |
| `mediaPayloadBytes` | compressed media bytes / valid km² | compressed media bytes |
| `processingSeconds` | measured batch wall seconds / valid km² | estimated elapsed processing seconds |
| `encodeTaskSeconds` | elapsed encode task-sum seconds / valid km² | estimated encode task-sum seconds |
| `decodeTaskSeconds` | elapsed decode task-sum seconds / valid km² | estimated decode task-sum seconds |
| `tileCount` | files / valid km² | expected fractional file count, not a tiling plan |

For quantity Q and scene valid area A, central rate = ΣQ / ΣA;
minimum/maximum rates = min/max(Q_scene / A_scene).
Each target quantity = target valid km² × rate. Ranges show observed scene
variability, **not confidence intervals or national prediction bounds**.
Processing uses actual four-worker batch throughput. No division of task sums by
four, invented speedup, CPU-time claim, or old q35 overview multiplier is used.

The area denominator excludes transparent pixels, but the numerator includes every
encoded tile, including transparent pixels and empty tiles. Scaling therefore assumes
the same transparent-padding/empty-tile cost per valid km² as the sample. It neither
counts sea as measured coverage nor treats mask overhead as free. The actual park
or a contiguous national grid may have very different boundary overhead. Conservative
0.5 m support makes the valid-area denominator slightly smaller than at 0.25 m.

The **268,000 km²** target is hypothetical, not a national coverage measurement or
representative national sample, and does not imply 0.25 m coverage everywhere.
Source download, source preprocessing, overviews/pyramids, JSON/index overhead,
reference PNGs, hosting and network transfer remain separate costs. These estimates
are base imagery processing/storage scenarios, not end-to-end rollout promises.

## Reproduction and checkpoint safety

Use the existing maps environment without synchronization or downloads:

```sh
cd $HOME/Documents/projects/Bushline
./tooling/imagery-lab/run.sh --workers 4
UV_PYTHON_DOWNLOADS=never uv run --offline --no-sync --project tooling/maps \
  python -m unittest discover -s tooling/imagery-lab -p 'test_*.py' -v
UV_PYTHON_DOWNLOADS=never uv run --offline --no-sync --project tooling/maps \
  python tooling/imagery-lab/validate.py
```

`prepare.py` verifies all originals, prepares arrays and reference tiles.
`run.py` executes or verifies reusable batches. `publish.py` writes the sanitized
bundle and estimates; it never uploads. `validate.py` independently verifies all
assets, decoded pixels, totals and estimates. The shell entrypoint skips preparation
if its manifest already exists. To inspect/rebuild public JSON without encoding,
run `publish.py` through the same `uv run --offline --no-sync --project tooling/maps`.

Private work checkpoints pin the execution scripts, imported original `raster.py`,
prepared manifest/array hashes, maps lock and runtime codec versions. Reuse validates
all encoded bytes/hashes and preserves the original batch/task/run timings. It
writes only a separate reuse-run measurement. A run with tile or batch checkpoints
but no completed `run.json` fails closed before dispatch or publication: archive its
encoded tiles and all tile/batch checkpoints before a fresh timed run. Completed
runs also refuse to regenerate a missing batch checkpoint; restore the original
evidence or archive the run. Never combine reuse with a new original wall time or
machine identity.
A changed build identity requires a new output revision or archiving the complete
work/output trees. Do not modify the old AVIF experiment to resolve a mismatch.

Bulk public and work trees are ignored by `data/imagery-lab/.gitignore`; code, this
report and the small measured summary remain reviewable. Public JSON contains no
private paths or receipts. `assets/inventory.json` publishes every image's relative
URL, byte length and SHA-256. Publish only the public tree, not `work/`.

## Measured results

Completed 1 November 2026 on AMD Ryzen 9 5900X (24 logical CPUs, 62.70 GiB RAM), Linux. Four worker processes, one codec thread each; no GPU. Python 3.12.14, Pillow 12.0.0, libavif 1.3.0, AOM 3.12.1, dav1d 1.5.1, libwebp 1.6.0, rasterio 1.4.3/GDAL 3.9.3, NumPy 2.5.4.

All 282 batches completed under the corrected runner: **145.63 s actual processing wall**, with **144.99 s** summed batch walls. Original preparation measured **27.49 s**, including **3.93 s** to verify source hashes; this rerun reused those unchanged prepared arrays and references. Encode elapsed-task sum was **297.55 s**; decode elapsed-task sum **36.73 s**. Largest worker RSS high-water was **444.59 MiB**, not a process-tree peak. Load averages (1/5/15 min) were **3.95/2.78/4.50** at start and **5.68/4.66/5.02** at end; the host was shared and no CPU isolation was imposed.

The native valid areas are **0.491965875 km² Anchorage**, **1.0246175625 km² forest**, and **0.3165273125 km² coast** (46.92%, 97.72%, 30.19% of their square footprints). All park-mask pixels have source coverage.

Below are pooled measurements across the three scenes at 1024 px. MB/GB use decimal units. Park/national estimates are base-only central scenarios, with full observed ranges in JSON and CSV. National hours are measured-throughput processing extrapolations, not encode task sums. Rows are not matched-perceptual-quality comparisons.

| Codec/quality | m/px | Sample MB | RGB RMSE | Batch wall s | Park MB | Park processing s | NZ GB | NZ processing h |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| AVIF q25 | 0.25 | 0.416 | 6.88 | 1.690 | 53.51 | 217.2 | 60.86 | 68.6 |
| AVIF q35 | 0.25 | 0.646 | 5.66 | 1.682 | 83.06 | 216.2 | 94.47 | 68.3 |
| AVIF q45 | 0.25 | 1.010 | 4.56 | 1.814 | 129.83 | 233.2 | 147.67 | 73.7 |
| AVIF q55 | 0.25 | 1.609 | 3.58 | 1.975 | 206.76 | 253.9 | 235.18 | 80.2 |
| AVIF q65 | 0.25 | 2.276 | 2.95 | 2.160 | 292.54 | 277.6 | 332.75 | 87.7 |
| AVIF q75 | 0.25 | 2.979 | 2.53 | 2.510 | 382.87 | 322.6 | 435.50 | 101.9 |
| WEBP q40 | 0.25 | 1.290 | 4.51 | 1.406 | 165.75 | 180.7 | 188.53 | 57.1 |
| WEBP q55 | 0.25 | 1.607 | 4.03 | 1.413 | 206.53 | 181.7 | 234.91 | 57.4 |
| WEBP q70 | 0.25 | 1.962 | 3.62 | 1.491 | 252.12 | 191.6 | 286.78 | 60.6 |
| WEBP q80 | 0.25 | 2.627 | 3.07 | 1.490 | 337.65 | 191.5 | 384.06 | 60.5 |
| WEBP q90 | 0.25 | 4.675 | 2.14 | 1.593 | 600.84 | 204.7 | 683.42 | 64.7 |
| AVIF q25 | 0.5 | 0.144 | 8.50 | 0.505 | 18.51 | 64.9 | 21.06 | 20.5 |
| AVIF q35 | 0.5 | 0.226 | 7.18 | 0.528 | 29.12 | 67.9 | 33.12 | 21.4 |
| AVIF q45 | 0.5 | 0.368 | 5.90 | 0.565 | 47.33 | 72.6 | 53.84 | 22.9 |
| AVIF q55 | 0.5 | 0.620 | 4.62 | 0.653 | 79.74 | 83.9 | 90.70 | 26.5 |
| AVIF q65 | 0.5 | 0.917 | 3.69 | 0.768 | 117.90 | 98.7 | 134.11 | 31.2 |
| AVIF q75 | 0.5 | 1.229 | 3.03 | 0.896 | 158.08 | 115.2 | 179.81 | 36.4 |
| WEBP q40 | 0.5 | 0.442 | 5.75 | 0.406 | 56.78 | 52.2 | 64.59 | 16.5 |
| WEBP q55 | 0.5 | 0.568 | 5.17 | 0.434 | 73.11 | 55.8 | 83.16 | 17.6 |
| WEBP q70 | 0.5 | 0.714 | 4.62 | 0.441 | 91.84 | 56.7 | 104.46 | 17.9 |
| WEBP q80 | 0.5 | 0.990 | 3.82 | 0.466 | 127.26 | 59.9 | 144.75 | 18.9 |
| WEBP q90 | 0.5 | 1.761 | 2.47 | 0.492 | 226.42 | 63.3 | 257.54 | 20.0 |

### Tile-size effects

Pooled sample totals; overhead is already included in file MB. Smaller tiles multiply file/container overhead and job dispatch, but can reduce offscreen fetch/decode work in an explorer. That network/UI advantage is not measured here. Bigger tiles cover more ground and can change codec efficiency; fully transparent tiles remain included.

| Codec/quality | m/px | Tile px | Files | File MB | Container kB | Batch wall s |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| AVIF q45 | 0.25 | 256 | 768 | 1.402 | 270.10 | 2.125 |
| WEBP q80 | 0.25 | 256 | 768 | 2.793 | 25.57 | 1.731 |
| AVIF q45 | 0.25 | 512 | 192 | 1.138 | 69.54 | 2.139 |
| WEBP q80 | 0.25 | 512 | 192 | 2.683 | 6.73 | 1.263 |
| AVIF q45 | 0.25 | 1024 | 48 | 1.010 | 18.00 | 1.814 |
| WEBP q80 | 0.25 | 1024 | 48 | 2.627 | 1.78 | 1.490 |
| AVIF q45 | 0.25 | 2048 | 12 | 0.981 | 4.70 | 2.291 |
| WEBP q80 | 0.25 | 2048 | 12 | 2.543 | 0.48 | 1.952 |
| AVIF q45 | 0.5 | 256 | 192 | 0.467 | 69.54 | 0.591 |
| WEBP q80 | 0.5 | 256 | 192 | 1.051 | 6.73 | 0.371 |
| AVIF q45 | 0.5 | 512 | 48 | 0.406 | 18.00 | 0.625 |
| WEBP q80 | 0.5 | 512 | 48 | 1.019 | 1.78 | 0.371 |
| AVIF q45 | 0.5 | 1024 | 12 | 0.368 | 4.70 | 0.565 |
| WEBP q80 | 0.5 | 1024 | 12 | 0.990 | 0.48 | 0.466 |
| AVIF q45 | 0.5 | 2048 | 3 | 0.357 | 1.29 | 1.822 |
| WEBP q80 | 0.5 | 2048 | 3 | 0.970 | 0.14 | 1.479 |

At 0.5 m/2048 px there is only one tile per scene, so **one job is active per batch despite the four-worker cap**. Its measured throughput includes this underutilization. The estimates deliberately do not assume a fourfold national speedup; full-scale scheduling could behave differently. `maxConcurrentTiles` exposes the per-batch limit.

### Bounded encoder probes

Each probe changes one option relative to the 1024 px baseline at the same codec/quality/resolution. Relative bytes and wall time below are ratios to that baseline; one pass under changing shared load is not a controlled speed ranking.

| Probe | m/px | Byte ratio | Wall ratio | RGB RMSE |
| --- | ---: | ---: | ---: | ---: |
| AVIF q45 speed 6 | 0.25 | 1.054 | 2.790 | 4.25 |
| AVIF q45 4:4:4 | 0.25 | 1.064 | 1.095 | 4.31 |
| WebP q80 method 6 | 0.25 | 0.964 | 4.813 | 3.10 |
| AVIF q45 speed 6 | 0.5 | 1.086 | 3.343 | 5.33 |
| AVIF q45 4:4:4 | 0.5 | 1.067 | 1.116 | 5.60 |
| WebP q80 method 6 | 0.5 | 0.930 | 5.740 | 3.91 |

At 1024 px, 0.5 m AVIF q45 central park storage is **47.33 MB versus 129.83 MB** at 0.25 m; WebP q80 is **127.26 MB versus 337.65 MB**. Fewer pixels reduce storage, but the source footprint of each pixel doubles and fine detail is removed before encoding. These are not equivalent-quality alternatives.

Inspection of aligned actual original/q25/q75 AVIF hut crops shows q25 visibly smoothing and blocking canopy/roof detail; q75 retains more texture but remains lossy. This is a qualitative observation of that crop, not a general perceptual ranking.

Exact results and all **94 mode estimates with ranges** are in the public bundle and [mode-summary.csv](../data/imagery-lab/mode-summary.csv). The compact [measured summary](../data/imagery-lab/measured-summary.json) retains hardware, timing and validation evidence for review.

## Validation and handoff

Eleven regression tests pass: full matrix/file budget, conservative alpha-aware
averaging and holes, exact alpha across codecs/probes, corruption rejection,
checkpoint identity and timing preservation, byte framing/padding, valid-pixel
error weighting, pooled-area/observed-wall estimate arithmetic, and interrupted-run
recovery that cannot replace original timing with checkpoint reuse.

Independent validation of the corrected run took **162.38 s**. It checked all 54 source hashes, rebuilt
all native scenes, independently formed 0.5 m references, checked separate native
windows and every original PNG tile, then decoded **every** encoded tile to verify
dimensions, exact alpha and recomputed RGB errors. It independently parsed payload
sizes and matched the complete expected asset inventory, aggregate bytes and all
94 estimate formulas/ranges. Public JSON was screened for local paths and receipts.

The final bundle has **14,399 files / 175,716,741 bytes (175.72 MB)**:

- 14,205 actual AVIF/WebP files: **127,342,234 bytes**, including **3,001,368 bytes**
  of container overhead; compressed media payload is **124,340,866 bytes**.
- 192 original 512 px PNG reference tiles: **45,063,572 bytes**.
- Two public JSON files: **3,310,935 bytes**.
- Largest file: **2,731,560 bytes** (the asset inventory JSON), below 25 MiB.

Full checkpoint reuse preserved **14,491 original evidence files byte for byte**,
including all task/batch timings, results and the original run. It reused all 282
batches in **0.781 s runner wall** (**1.627 s whole audit**); these reuse durations
do not replace the measured processing time. Reproduce the audit and compact
summary after a completed run:

```sh
UV_PYTHON_DOWNLOADS=never uv run --offline --no-sync --project tooling/maps \
  python tooling/imagery-lab/reuse_check.py
UV_PYTHON_DOWNLOADS=never uv run --offline --no-sync --project tooling/maps \
  python tooling/imagery-lab/summarize.py
```

Public manifest SHA-256:
`649b5006674a3a95629e86390a0be2c34bd04ba105fad671f8de0d32f3a0d62d`.
Asset inventory SHA-256:
`b41788395ed746a5d4b4e553c6b78a7207af39fdef778d003d876ea7572f12e8`.
Re-publishing regenerates the manifest timestamp; original measurement timestamps
and durations stay pinned. `work/validation.json` records the audited bundle hash.

The viewer can consume `public/benchmark.json` and the complete `public/assets/`
tree directly using the shared contract. No UI, Android/shared/server, old AVIF
experiment, Git, acquisition, NAS or deployment changes were made. The only shared
contract edit is the additive aggregate-estimates description. Parent integration
still owns sloop, actual browser/interaction verification and publication.

The corrected runner was remeasured after sloop found an interrupted-run timing defect. The initial run (163.05 s) remains archived with its original code and evidence. Every image hash, byte count, source section and RGB error is identical between runs; timings and their scaled estimates differ under shared-machine load. The public bundle uses the corrected run.

Sloop is complete: fresh round-two review returned LGTM after checking all eleven tests, current and archived identities, every tile checkpoint, batch timing aggregates, CSV/estimate/report consistency, and public hashes/totals. See [review ledger](imagery-lab-review.md). Viewer interaction review and publication remain separate.
