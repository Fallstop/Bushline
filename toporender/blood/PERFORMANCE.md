# Performance

Measured 2026-12-23 and 24: means over the tile groups of `../tools/bench-render.py`, each tile's figure being its
best median over the rounds. Milliseconds.

## Now

Rust and Blood in the same run on one core, a big one on the phone. "Nothing kept" is a run of its own.

| Prepare / decode / mesh | Detail | Overview | Wide |
|---|---|---|---|
| Desktop, Rust | 10.56 / 4.58 / 4.60 | 53.13 / 20.52 / 27.74 | 22.30 / 7.70 / 13.21 |
| Desktop, Blood | 1.52 / 0.75 / 0.71 | 10.84 / 3.71 / 6.63 | 5.20 / 1.42 / 3.66 |
| Desktop, Blood, nothing kept between runs | 3.58 / 0.78 / 2.71 | 12.66 / 4.03 / 8.06 | 5.51 / 1.48 / 3.88 |
| OnePlus 6T, Rust | 34.98 / 13.92 / 16.47 | 170.41 / 67.82 / 90.64 | 70.44 / 27.81 / 38.76 |
| OnePlus 6T, Blood | 6.28 / 2.45 / 3.24 | 37.01 / 12.09 / 24.18 | 16.20 / 4.58 / 11.29 |
| OnePlus 6T, Blood, nothing kept | 12.42 / 3.32 / 8.81 | 46.73 / 15.73 / 30.77 | 19.60 / 6.05 / 13.03 |

The phone's app is built with `--lto full` (`tooling/topo/build.sh`), these figures without. The compiler
splits a build by the size of its packages, so a change elsewhere can leave the raster helpers as calls and
slow decoding: that cost 14 to 33% once. Full link-time optimisation takes the split away. Best of 6 on the
phone, prepare: 6.06 / 36.35 / 16.00 ms.

| GPU, 768 px square, 4 samples: full / close | Detail | Overview | Wide |
|---|---|---|---|
| RTX 3090, Rust | 0.378 / 0.227 | 0.904 / 0.352 | 0.369 / 0.190 |
| RTX 3090, Blood | 0.157 / 0.104 | 0.416 / 0.172 | 0.149 / 0.091 |

Journeys of the two layers (`bench PACK travel`) do not compare equal work: Rust draws the whole ring of cells
ahead while zooming in, Blood while zooming out.

Map cells differ from Rust's by more than rounding in one known place: beside 180 degrees, over 18 open-sea
tiles of Topo250, Rust's layer leaves nearly all of the cell blank and Blood draws the sea.

## The initial build, before any tuning

| Prepare / decode / mesh | Detail | Overview | Wide |
|---|---|---|---|
| Desktop, Rust | 11.08 / 4.69 / 5.06 | 54.66 / 21.06 / 28.85 | 22.65 / 7.74 / 13.32 |
| Desktop, Blood initial | 7.51 / 3.95 / 2.68 | 39.86 / 11.71 / 24.86 | 18.11 / 4.51 / 14.09 |
| Desktop, Blood initial, nothing kept between runs | 9.45 / 3.99 / 4.44 | 44.10 / 12.00 / 27.08 | 18.66 / 4.55 / 13.10 |
| OnePlus 6T, Rust | 35.60 / 14.00 / 16.70 | 178.76 / 70.12 / 95.68 | 71.16 / 27.99 / 39.17 |
| OnePlus 6T, Blood initial | 21.78 / 7.98 / 9.60 | 104.42 / 26.46 / 66.87 | 45.58 / 10.76 / 31.77 |
| OnePlus 6T, Blood initial, nothing kept | 32.37 / 9.35 / 18.76 | 129.83 / 33.76 / 84.56 | 53.74 / 13.58 / 36.82 |

| GPU, 768 px square, 4 samples: full / close | Detail | Overview | Wide |
|---|---|---|---|
| RTX 3090, Rust | 0.404 / 0.243 | 0.923 / 0.375 | 0.381 / 0.202 |
| RTX 3090, Blood initial | 0.340 / 0.177 | 0.839 / 0.282 | 0.319 / 0.136 |
