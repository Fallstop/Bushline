# Tile server performance

Measurements of `tileserver/` against the national development store, and how to repeat them. Server behaviour is described in [tile-server.md](tile-server.md); the API it must keep is [tile-api.md](tile-api.md).

## Method

Everything here reads the store and never writes to it. A benchmarked binary runs as its own process on a spare loopback port, beside whatever is serving the store.

- `cargo run --release --example sample -- <store> --out requests.txt --objects objects.txt` writes a request list by sampling map viewports: a layer and zoom drawn from the mix the development server logged between 2026-11-03 and 2026-11-24 (59,809 tile requests out of 79,623), a random cell of that layer, a random tile in it, and the 4 × 3 block of tiles from there. About every second viewport is preceded by the metadata an app start fetches (release pointer, layer JSON, cell indexes, dataset descriptors), in the logged proportions. Cells are drawn uniformly, so the list is scattered over the country: harder on the archive cache than one person panning.
- `cargo run --release --example load -- <origin> --urls requests.txt --concurrency 16 --server-pid <pid>` replays the list in order across its workers, reads every body in full, and reports latency percentiles overall and per request class, plus the server's CPU time per request and resident memory from `/proc`. CPU per request stays comparable when the machine is too busy for latency to be.
- `tileserver/scripts/bench.sh old=<binary> new=<binary>` starts each binary, warms it with one pass, then alternates measured passes between them and keeps each pass's JSON under `BENCH_OUT`. `BENCH_MODE=cold` restarts the server and drops the sampled archives from the page cache (`scripts/evict-page-cache.py`, `posix_fadvise`, no root needed) before each pass, so every archive is opened and read for the first time.
- `cargo run --release --example compare -- <deployed origin> <new origin> --urls requests.txt` replays a list against two servers and fails on any difference in status, headers (other than `Date`) or body. A spread of the requests is repeated as `HEAD`, as matching and stale `If-None-Match`, with `Accept-Encoding: gzip`, and with four `Range` forms.

Machine: AMD Ryzen 9 5900X (12 cores / 24 threads), 62 GiB RAM, NVMe with btrfs, Linux 7.2.9, Rust 1.98.1 release builds. Server and load generator share the machine over loopback, with no proxy or TLS, and the server writes its info-level request log to a file. The store is release `2026.11-nz15` with one retained release: 5 layers, 9,066 archives, 304 GiB. The 46,263-request list averages 82 KiB per response (41,903 `200`, 4,360 `204`) over 3,192 archives.

The workstation was also rebuilding map packs during this work, at a load average of 6 to 40. Numbers are therefore from back-to-back alternating passes, and each table says what the load was. Absolute throughput here is bounded by the load generator and loopback copying as much as by the server; a real deployment is bounded by its uplink long before these request rates.

## Where the time went

Timing each stage of the request handler in a throwaway build of the baseline (`56aa9f8`), warm, 16 connections: of 680 µs spent per request, **568 µs was `Store::snapshot`**. Every request re-read `current.json` and then stat'ed every release record, layer JSON, cell index and dataset descriptor (26 files on this store) while holding the one snapshot mutex, so requests queued behind each other. The tile itself cost 15 µs to read, 31 µs to hash for its ETag and copy, 7 µs to log.

With that gone, the same timing showed a warm request spending 240–430 µs of wall time on the round trip to Tokio's blocking pool for about 100 µs of work, and the archive cache (32 entries, one mutex held while opening files) costing 32 µs per tile on the scattered list.

## Results

Raw `load` output for every pass below is in `tileserver/benchmarks/2026-11-24-*.json`. Each figure is the median of that column over the passes. All three builds ran in one `bench.sh` invocation, alternating, at a load average of 20–25.

Warm, 16 HTTP/1.1 connections, three passes each (`2026-11-24-warm-16.json`):

| Build | Requests/s | p50 | p99 | p99.9 | Server CPU per request | RSS |
| --- | --- | --- | --- | --- | --- | --- |
| Baseline `56aa9f8` | 13,967 | 0.914 ms | 4.99 ms | 11.00 ms | 266 µs | 86 MiB |
| Pointer checked with one stat | 13,922 | 0.751 ms | 5.90 ms | 12.58 ms | 183 µs | 58 MiB |
| + warm requests answered inline | 30,057 | 0.388 ms | 2.30 ms | 4.25 ms | 155 µs | 58 MiB |

Same builds, other conditions (baseline → pointer → inline):

| Condition | Requests/s | p50 | p99 | Server CPU per request |
| --- | --- | --- | --- | --- |
| Warm, 1 connection, two passes (`…-warm-1.json`) | 4,368 → 6,957 → 8,016 | 0.176 → 0.105 → 0.089 ms | 1.25 → 0.55 → 0.52 ms | 170 → 94 → 75 µs |
| Cold, 16 connections, three passes (`…-cold-16.json`) | 15,699 → 21,577 → 24,354 | 0.831 → 0.528 → 0.444 ms | 3.53 → 3.18 → 2.84 ms | 311 → 223 → 227 µs |

Cold p99.9 did not improve (5.19 → 4.61 → 7.17 ms): a first touch is still an open, a directory read and a tile read from disk, and at this load the tail is the machine's.

An earlier run of the same three builds, at a load average of 6–8, is kept here because it is the quietest the machine got; only the tool's printed summaries were kept, not its JSON. Warm, 16 connections, the middle pass of three by requests/s: baseline 20,158 req/s, p50 0.746 ms, p99 2.07 ms, 203 µs CPU; pointer 41,260 req/s, 0.297 ms, 1.45 ms, 163 µs; inline 44,020 req/s, 0.271 ms, 1.46 ms, 146 µs. With 64 connections: 19,894 → 41,743 req/s, p50 3.16 → 1.31 ms. With 32 streams on one h2c connection: 15,953 → 17,435 req/s, which is one connection's framing on both ends rather than the handler; the released app and the website reach the server through a proxy that speaks HTTP/1.1 to it.

Resident memory fell because metadata is held once instead of being re-read into a new buffer on every request. These lists touch a few directory leaves per archive; the caches' upper bound is in [tile-server.md](tile-server.md).

`compare` found no difference between the deployed baseline and the new build over 12,899 responses (6,019 paths including four 48 MB archives, the dataset objects, unknown and out-of-range paths).

## Round 2: downloads, metadata size, restarts

Same machine and store, load average 6–9.

**Archive downloads.** Eight 48 MB aerial cells, four connections, bodies read in full (`2026-11-24-archives-warm-4.json`, `…-archives-cold-4.json`; medians of three passes):

| Build | Warm throughput | Warm server CPU per download | Cold throughput | Cold server CPU per download |
| --- | --- | --- | --- | --- |
| Baseline `56aa9f8` | 848 MB/s | 224 ms | 839 MB/s | 235 ms |
| Round 1 (`15384fa`) | 904 MB/s | 208 ms | not run | not run |
| Round 2 | 2,006 MB/s | 25 ms | 1,431 MB/s | 59 ms |

A download used to be read 4 KiB at a time, each chunk a round trip to the blocking pool through a second descriptor opened via `/proc/self/fd`. It is now read in chunks of up to 256 KiB with `pread`-style calls on the shared handle, straight from the page cache when the pages are there. One `curl` of one cell went from 225–270 MB/s to 2,260 MB/s; a full or ranged body has the same SHA-256 from both builds. A phone's download is bounded by its radio, so what this buys in practice is the CPU: a ninth of it per byte served.

**The mix is unchanged** by round 2 (`2026-11-24-round2-warm-16.json`: 36,942 vs 34,811 req/s, 155 vs 159 µs CPU per request, round 1 vs round 2, inside the pass-to-pass spread).

**Metadata size.** With `Accept-Encoding: gzip`, the metadata an app start fetches for the current release (pointer, 5 layer JSON, 5 cell indexes, 2 dataset descriptors) is 2,233,134 bytes stored and 528,646 as the server's gzip (level 6), 24% of it; the aerial cell index alone is 1,183,317 → 320,053. Requests that do not ask for gzip get the stored bytes as before. The first gzip request for the aerial index took 22.5 ms (compressed on the blocking pool), later ones 0.3 ms. Compressing every file when a snapshot loads was tried first and rejected: it raised exec-to-first-response from 63 ms to 152 ms and would add the same to the pause every request takes when a release is published.

**Restarts.** `docker stop` on the old image took 10.3 s, because PID 1 ignored SIGTERM until Docker killed it; it now takes 0.3 s. The first deployment of round 1, which had to stop the old image, was down for 2.9 s (with `-t 1`). From exec to the first `200` on `/v1/release` is 60 ms (median of 7 starts; the baseline measured 63–72 ms over three such sets): the snapshot now starts loading before the first request arrives. The image is 10 MB instead of 122 MB.

## What changed

1. **One stat per request for the release pointer.** A published pointer is renamed into place, so its inode changes; a request now stats `current.json`, compares inode, size and times with the snapshot's, and shares the snapshot through a read lock. The per-file comparison of all metadata still runs, at most once a second. Metadata routes serve the bytes verified when the snapshot was built instead of re-reading and re-hashing the file on every request (the 1.2 MB aerial cell index was hashed on each fetch). Tile bodies are no longer copied before being handed to the HTTP layer.
2. **Warm requests answered on the async worker.** When the snapshot is current, the archive is open, its directory is decoded and the tile's pages are in the page cache (`preadv2` with `RWF_NOWAIT`), the request never leaves the thread that read it. Anything that would touch disk falls back to the blocking pool as before. The archive cache grew from 32 entries behind one mutex to 512 in 16 shards, with a per-archive lock taken only while that archive is opened, and validates a cached handle with `fstat` rather than a path lookup. The process raises its own open-file limit at start, and decoded directory leaves share one 256 MiB budget.

3. **Round 2.** Chunked, cursorless archive streaming; one table of object kinds behind one handle cache, answered inline when the handle is cached; negotiated gzip for JSON; SIGTERM; a static binary on `scratch`; a capped container log.

## Not changed, and why

- **`TCP_NODELAY` is left off.** Measured over four alternating passes each: no difference on HTTP/1.1 (16 connections, 36,513–41,411 vs 36,863–42,708 req/s), and with 32 streams on one h2c connection it was slower every time (15,177–15,602 vs 17,913–18,759 req/s, p50 1.9 vs 1.56 ms). What it removes is a single 40 ms stall, seen in a few of the 46,263-request passes.
- **Request logs are still written from the request's thread.** They cost about 9 µs of CPU per request (info against warn level: 141 vs 131 µs on the mix, 59 vs 50 µs on small tiles). Collecting lines in memory for a writer thread recovered about 3 µs of that on small tiles, nothing measurable on the mix, and cost 10 MiB of resident memory, so it was dropped.

- **Tile ETags are still the SHA-256 of the tile.** Hashing is now the largest single piece of user CPU in a warm tile request (about 26 µs of 146 µs on this list). A validator derived from the archive hash, offset and length would need no hashing and no read for `HEAD` or `304`, but it changes a header value that clients may hold, for no gain in correctness or cacheability, so it is left as a decision for the API's owners.
- **Tiles are read with `pread`, not mapped.** Mapping would save one copy of the tile but makes a page fault block an async worker and turns a truncated object into `SIGBUS`. The copy measured 15 µs per request.
