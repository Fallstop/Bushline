# Tile server performance

Measurements of `tileserver/` against the national development store, and how to repeat them. Server behaviour is described in [tile-server.md](tile-server.md); the API it must keep is [tile-api.md](tile-api.md).

## Method

Everything here reads the store and never writes to it. A benchmarked binary runs on a spare loopback port, beside whatever is serving the store. `tiles-bench` is built by `tileserver/scripts/build.sh bench`, which prints its path.

- `tiles-bench sample <store> --out requests.txt --objects objects.txt` writes a request list by sampling map viewports: a layer and zoom drawn from the mix the development server logged between 2026-11-03 and 2026-11-24 (59,809 tile requests out of 79,623), a random cell of that layer, a random tile in it, and the 4 × 3 block of tiles from there. About every second viewport is preceded by the metadata an app start fetches (release pointer, layer JSON, cell indexes, dataset descriptors), in the logged proportions. Cells are drawn uniformly, so the list is scattered over the country: harder on the archive cache than one person panning.
- `tiles-bench load <origin> --urls requests.txt --concurrency 16 --server-pid <pid>` replays the list in order across its workers, reads every body in full, and reports latency percentiles overall and per request class, plus the CPU time per request and resident memory of the server and the processes it started, from `/proc`. Memory the processes share is counted for each of them. CPU per request stays comparable when the machine is too busy for latency to be.
- `tileserver/scripts/bench.sh old=<binary> new="$(tileserver/scripts/build.sh)"` starts each binary, warms it with one pass, then alternates measured passes between them and keeps each pass's JSON under `BENCH_OUT`. `BENCH_MODE=cold` restarts the server and drops the sampled archives from the page cache (`scripts/evict-page-cache.py`, `posix_fadvise`, no root needed) before each pass, so every archive is opened and read for the first time.
- `uv run --no-project tileserver/scripts/compare.py <deployed origin> <new origin> --urls requests.txt` replays a list against two servers and fails on any difference in status, headers (other than `Date`) or body. Gzip bodies are compared unpacked, and the ETag of each is checked against its own bytes, as two compressors rarely agree on the bytes. A spread of the requests is repeated as `HEAD`, as matching and stale `If-None-Match`, with `Accept-Encoding: gzip`, and with four `Range` forms.

Machine: AMD Ryzen 9 5900X (12 cores / 24 threads), 62 GiB RAM, NVMe with btrfs. Server and load generator share the machine over loopback, with no proxy or TLS, and the server writes its info-level request log to a file. Other work runs on the machine too, so builds take turns pass by pass, and each table says what the load average was. Absolute throughput here is bounded by the load generator and loopback copying as much as by the server; a real deployment is bounded by its uplink long before these request rates.

## What cold reads and the workers cost

Measured on 2026-12-29 too, after the comparison below: the same machine, store and list of 47,049 requests, 16,000 of them with 1 connection. "Rust" is `3889b8b`, "first" is the first server in Blood (`1e5826bc`), "now" is the one this section describes; both in Blood are the programs out of their images. The three took turns pass by pass at `nice` 5. Each figure is the median of the passes, and every pass is in `tileserver/benchmarks/2026-12-29-shared-tags.json`. Memory is PSS, which counts what processes share once.

Rust → first → now:

| Condition | Passes | Load average | Server CPU per request | p50 | p99 | p99.9 | Memory |
| --- | --- | --- | --- | --- | --- | --- | --- |
| The mix, warm, 16 connections | 7 | 18–24 | 155 → 84 → 54 µs | 0.318 → 0.282 → 0.193 ms | 3.86 → 2.58 → 1.11 ms | 7.49 → 5.11 → 2.96 ms | 70 → 90 → 56 MiB |
| Warm, 1 connection | 7 | 13–16 | 79 → 43 → 35 µs | 0.064 → 0.045 → 0.040 ms | 0.32 → 0.27 → 0.21 ms | 0.44 → 0.38 → 0.32 ms | 46 → 66 → 43 MiB |
| Warm, 64 connections | 5 | 13–14 | 152 → 65 → 39 µs | 0.871 → 0.885 → 0.678 ms | 2.56 → 2.78 → 1.67 ms | 3.86 → 3.57 → 2.27 ms | 107 → 74 → 52 MiB |
| Cold, 16 connections | 16 | 23–39 | 190 → 136 → 113 µs | 0.341 → 0.364 → 0.259 ms | 2.23 → 2.38 → 1.91 ms | 6.83 → 7.19 → 7.06 ms | 64 → 89 → 56 MiB |
| Cold tiles, 128 connections | 5 | 25–35 | 348 → 209 → 158 µs | 4.061 → 4.154 → 2.623 ms | 16.80 → 16.53 → 13.99 ms | 48.60 → 23.06 → 24.00 ms | 140 → 90 → 57 MiB |
| Small vector tiles, 8 connections | 7 | 14 | 63 → 45 → 28 µs | 0.091 → 0.089 → 0.061 ms | 0.20 → 0.23 → 0.16 ms | 0.29 → 0.32 → 0.25 ms | 48 → 79 → 57 MiB |
| Small vector tiles, 8 streams of one h2c connection | 5 | 20 | 72 → 21 → 14 µs | 0.168 → 0.136 → 0.114 ms | 0.41 → 0.42 → 0.25 ms | 0.80 → 7.18 → 0.39 ms | 48 → 68 → 51 MiB |

The median cold read is now faster than from the server in Rust, and one in a hundred too. One in a thousand still takes about 7 ms from all three: that is several large tiles waiting for the disk together.

**Who notices.** Nobody who comes through the tunnel: a tile takes about 36 ms there ([below](#through-the-tunnel-and-rollout)), and less than 1% of that has been the server's part for long. What is saved is processor time and memory of the machine that serves. The one thing a person waits less for is publishing.

What a profile (`perf`, `strace`, `/proc/<pid>/schedstat`) of the first server showed, and what was done about it, the largest first:

1. **Each worker opened every archive for itself, on another thread.** With 512 open archives in each of four workers and 3,160 in the list, a pass opened some 14,400 archives, where the server in Rust with its one process opened 3,260. Each opening went to a thread that waits for the disk and back, although the kernel nearly always had all of it in memory. The thread that answers now does it itself if the kernel can without waiting (`openat2` with `RESOLVE_CACHED`, `preadv2` with `RWF_NOWAIT`). Tiles at 16 connections, new servers, archives in the page cache: 92 → 78 µs of CPU, p50 0.250 → 0.172 ms.
2. **Each worker hashed every tile for itself.** SHA-256 was more than half of the CPU time outside the kernel. The tags are now in one table that the workers share. The mix, warm: 47 → 41 µs, p50 0.171 → 0.158 ms, 89 → 51 MiB.
3. **A tile that was not in memory was read twice and hashed on the thread that answers**, which had no time left in a cold pass. The thread that waits for the disk now hashes what it reads, and the tile goes out with `sendfile`. Cold tiles at 16 connections: p99 2.17 → 1.74 ms, the same CPU time.
4. **The head of an answer went out as a packet of its own.** With `MSG_MORE` it shares one with the start of the file: 68 → 63 µs on the mix, p50 0.288 → 0.245 ms at a load average of 37 to 40.
5. **Buffers of the threads that wait for the disk** were made for the largest pieces they ever read. Pages are now warmed 64 KiB at a time instead of 256: 68 → 56 MiB after cold passes, and downloads of 48 MB with the archives dropped from the page cache are no slower (four connections, medians of five passes: 11.1 → 10.6 ms at a load average of 20).

**Memory after much use**, by the memory cgroup (anonymous and shared pages), at rest, after 47,049 warm requests, and after as many again at 128 connections: Rust 33, 59 and 99 MiB; first 28, 83 and 83 MiB; now 28, 53 and 54 MiB, of which the table of tags is 5. After cold requests the last two are 87 and 88 → 59 and 61 MiB.

**At 128 connections** neither photos nor JSON are slower than from the server in Rust. Seven passes, Rust, first and now: photos 114, 66 and 29 µs of CPU, p50 1.66, 1.54 and 0.68 ms (8,000 requests, load average 10); JSON 74, 42 and 44 µs, p50 1.52, 1.35 and 1.43 ms (16,000 requests, load average 7), so JSON gained nothing.

**Publishing.** A new release spent its time waiting for the disk to confirm one file after another. Eight are now hashed, written and synced at the same time. Two rounds in turns, real inputs, seconds of wall time, first → now; the objects are the same bytes:

| Input | A new store | Again, all of it there |
| --- | --- | --- |
| OpenStreetMap, 314 MB split into 1,836 cells | 26.7 and 28.5 → 5.2 and 5.7 | 1.3 and 1.3 → 0.5 and 0.7 |
| Topo50, 547 cells given one by one, 2.9 GB | 13.1 and 15.5 → 2.4 and 3.1 | 6.5 and 8.6 → 1.0 and 1.4 |
| 4,036 photos, 99 MB, and the satellite layer | 50.5 and 53.9 → 10.8 and 12.3 | 1.2 and 2.1 → 0.4 and 0.5 |

The CPU time for a new store stays about the same, 6 to 11 s. The peak of memory grows by some 5 to 20 MiB, to at most 71 MiB. Cells given one by one are now all checked before the first of them is written.

**Starting and size.** From exec to the first `200` on `/v1/release` it still takes about 45 ms at a load average of 30 (15 starts, twice, medians: 43 and 51 → 47 and 50 ms; Rust 114 ms). The program in the image is 2,551,944 → 2,625,672 bytes, the image 3.87 → 3.97 MB, 1.3 MB to pull.

Tried, or looked at, and left:

- *Reading ahead before advising the kernel.* The first version of number 1 told the kernel that reads are random only after the first read. Even a read that does not wait starts the kernel's readahead, and cold p99 rose from 1.71 to 2.51 ms. The advice now comes first.
- *Asking the kernel for the whole of a cold tile* (`POSIX_FADV_WILLNEED`) before reading it in pieces of 64 KiB. Cold tiles at 16 connections, 11 passes twice: p99 1.56 → 1.41 and 1.69 → 1.57 ms, but the median cold download of 48 MB took 16.4 ms instead of 11.3. Pieces of 256 KiB gave p99 1.45 ms for 12 MiB more memory.
- *At most 1 or 4 new connections for a worker at a time*, so that they spread evenly: 128 connections that arrive together spread the same with 1, 4 and 64. A port for each worker (`SO_REUSEPORT`) would let a second server start on the same port unnoticed.
- *Knowing beforehand what is cold.* A read that would have to wait costs the thread that answers 0.02 to 0.04 ms before it says so. Remembering which archives are cold would save that, for more code than it is worth.
- *The log.* A line for each request costs 5 to 6 µs, now a tenth of a warm tile. It goes out in one write for each turn of the loop; collecting it for longer would lose lines when a worker dies.
- *A table of tags with two places for each tile.* About one tile in ten of this scattered list loses its place to another, which costs at most 2 µs a request on average.
- *One check of the release pointer for each turn of the loop* instead of each request would save about 1 µs.

## The first server in Blood against the one in Rust

Measured on 2026-12-29, Linux 7.3.9. "Before" is the last server in Rust (`3889b8b`, static musl build as in its image), "after" is the first in Blood, the program out of its image. The store was release `2026.12-nz18` with one retained release: 5 layers, 3 datasets, 9,066 archives, 304 GiB. The list has 47,049 requests (42,890 `200`, 4,159 `204`) of 82 KB on average. Both ran at `nice` 10, seven passes each, five in the last row. Raw results are in `tileserver/benchmarks/2026-12-29-*.json`, where the builds are labelled `3889b8b` and `blood`. Every figure is the median of the passes, before → after:

| Condition | Load average | Requests/s | p50 | p99 | p99.9 | Server CPU per request | RSS at the end |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Warm, 16 connections | 14–17 | 47,138 → 49,513 | 0.253 → 0.247 ms | 1.42 → 1.31 ms | 2.42 → 2.11 ms | 155 → 82 µs | 67 → 82 MiB |
| Warm, 1 connection | 13–17 | 9,064 → 13,926 | 0.072 → 0.050 ms | 0.45 → 0.35 ms | 1.10 → 0.65 ms | 89 → 52 µs | 45 → 61 MiB |
| Warm, 64 connections | 13–21 | 38,817 → 47,072 | 1.26 → 1.08 ms | 5.95 → 5.28 ms | 10.3 → 7.6 ms | 202 → 90 µs | 116 → 83 MiB |
| Cold, 16 connections | 20–22 | 33,463 → 29,750 | 0.324 → 0.363 ms | 2.16 → 2.52 ms | 4.47 → 9.16 ms | 211 → 143 µs | 64 → 98 MiB |
| Small vector tiles, 8 connections | 16 | 69,389 → 71,505 | 0.105 → 0.100 ms | 0.28 → 0.32 ms | 0.66 → 0.55 ms | 70 → 50 µs | 51 → 88 MiB |
| Small vector tiles, 8 streams of one h2c connection | 16–20 | 42,618 → 57,119 | 0.171 → 0.127 ms | 0.46 → 0.34 ms | 1.47 → 0.82 ms | 75 → 19 µs | 51 → 76 MiB |
| The mix while four downloads of 8 MB/s run | 24–29 | 26,903 → 26,150 | 0.403 → 0.408 ms | 3.19 → 3.13 ms | 5.62 → 5.57 ms | 161 → 124 µs | 76 → 82 MiB |

The generator takes most of the machine at these rates, so CPU per request says more about the server than requests per second. RSS is the sum over the processes, and pages of the program they share are counted in each.

**Cold reads were slower.** With the archives dropped from the page cache and the server just started, the median request takes 0.04 ms longer and one in a thousand twice as long, for a third less CPU. Most of the slow ones are the first request of a connection. Reading an archive's header, its directory and the tile in one turn of a disk thread instead of three was tried and gained nothing. The reason was found afterwards, and the median cold read is now faster than from the server in Rust: see [above](#what-cold-reads-and-the-workers-cost).

**Archive downloads.** Eight 48 MB aerial cells, four connections, seven passes at a load average of 16: 5,885 → 11,576 MB/s and 31 → 6.7 ms of server CPU per download from the page cache, 2,919 → 4,476 MB/s and 56 → 30 ms with the archives dropped from it. Bodies now go out with `sendfile`.

**The fixed cost of a request.** 100,000 requests at 16 connections, five passes in turns, load average 13, medians of server CPU: `404` 19.2 → 7.7 µs, `/healthz` 25.5 → 9.0 µs, an empty tile 28.2 → 8.9 µs, a tile of 95 bytes 38.9 → 16.9 µs.

**Starting and stopping.** From exec to the first `200` on `/v1/release`, 15 starts of each: 70 → 34 ms. An idle server ends 14 → 2.4 ms after SIGTERM. The first gzip request for the aerial cell index takes 22.7 → 11.1 ms, for 320,053 → 276,813 bytes.

**Memory and size.** At rest over this store all processes together hold 37.0 → 30.5 MiB (PSS). In a container, by its memory cgroup: 34 → 32 MiB at rest, 68 → 74 MiB after 94,098 requests. Held to 48 MiB, the old image was killed under the mix; the new one lost workers three times, 14 requests with them, and went on. The program is 7,452,592 → 2,545,736 bytes, the image 10.2 → 3.9 MB.

**Same answers.** `compare.py` found no difference between the two over 43,045 responses for 20,085 paths of a list of the same kind.

Everything below is about the server in Rust, as it was measured then: how its request path was found and changed. The figures are not to be compared with the table above, as the store, the kernel and the load differ. The tools were then examples of its Cargo package, with the same options.

## Where the time went

Machine as above, with Linux 7.2.9 and Rust 1.98.1 release builds. The store is release `2026.11-nz15` with one retained release: 5 layers, 9,066 archives, 304 GiB. The 46,263-request list averages 82 KiB per response (41,903 `200`, 4,360 `204`) over 3,192 archives. The workstation was also rebuilding map packs during this work, at a load average of 6 to 40.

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

## Round 2: downloads, connections, cold reads, metadata size, restarts

Same machine and store. "Round 1" is `15384fa`; "final" is the code merged with this section (labelled `r4` in two files; the readahead hint was afterwards limited to archives opened for serving, which is what the cold comparison measured). Each figure is the median over the passes in the named file under `tileserver/benchmarks/`; the load average was 16–34 unless stated, so compare builds within a row, not rows with each other.

**Archive downloads.** Eight 48 MB aerial cells, four connections, bodies read in full, three passes:

| Build | Warm (`…-archives-warm-4.json`) | Server CPU per download | Cold (`…-archives-cold-4.json`) | Server CPU per download |
| --- | --- | --- | --- | --- |
| Baseline `56aa9f8` | 707 MB/s | 241 ms | 619 MB/s | 256 ms |
| Round 1 | 691 MB/s | 242 ms | not run | not run |
| Final | 1,393 MB/s | 55 ms | 1,081 MB/s | 84 ms |

A download used to be read 4 KiB at a time, each chunk a round trip to the blocking pool through a second descriptor opened via `/proc/self/fd`. It is now read in chunks of up to 256 KiB by positional reads on the shared handle, straight from the page cache when the pages are there, and the task gives its worker back after every such chunk. A full or ranged body has the same SHA-256 from both builds (`compare`, and `sha256sum` of `curl` output). A phone's download is bounded by its radio, so what this buys in practice is CPU: under a quarter of it per byte served.

**Tiles while downloads run** (`…-during-downloads.json`, three passes at load 27–34): the mix at 16 connections while four `curl --limit-rate 8M` loops download archives, about what this server's uplink carries. Round 1 → final: p50 1.20 → 0.84 ms, p99 8.35 → 6.98 ms, server CPU per request 327 → 247 µs. With the four downloads unthrottled on loopback instead (`…-during-unthrottled.json`, load 30–82, the machine saturated by the test itself), tiles slow down under both builds and the passes disagree with each other: the final build moved more download bytes in every pass (1.6, 39 and 5.9 times as many, from the server's `wchar` counter, printed only), and its tile p99 was better in one pass and worse in two. There is no rate limit or priority between downloads and tiles; a deployment whose clients can pull archives at gigabytes per second would want one.

**HTTP/2 and Nagle** (`…-h2-small-8.json`, three passes): small vector tiles as 8 concurrent streams of one h2c connection. Without `TCP_NODELAY` one request in a hundred waited for the client's delayed ACK: p99 41.1 ms and 8,081 req/s. With it: p99 1.9 ms and 20,561 req/s. A single stream at a time went from 498 to 8,765 req/s (printed summary only). HTTP/1.1 with 8 or 16 connections showed no difference either way. The one case that favoured Nagle was a saturated connection of 32 streams of 82 KiB responses (15,177–15,602 vs 17,913–18,759 req/s over four passes each, printed summaries): fewer, fuller segments. The proxy in front of the development server speaks HTTP/1.1 to it, so this matters to direct h2c clients and to any future HTTP/2 proxy.

**Cold tile reads** (`…-readahead-cold-16.json`, five passes, builds differing only in the hint): archives opened for tile reads are marked `POSIX_FADV_RANDOM`. Default readahead → hint: 11,477 → 13,827 req/s, p50 0.98 → 0.86 ms, p99 6.36 → 4.76 ms, p99.9 10.7 → 7.7 ms, server CPU per request 301 → 263 µs. The reason is in `/proc/<pid>/io`: to serve the same cold list (1,870 MB of responses, about half of them metadata from memory) the server read 1,716 and 1,865 MB from disk with readahead and 989 and 1,011 MB with the hint (two passes each). The store is five times the machine's memory, so pages nobody asked for push out ones somebody will.

**The mix** (`…-final-warm-16.json`, five passes): round 1 → final 15,330 → 18,784 req/s, p50 0.70 → 0.61 ms, p99 4.82 → 3.41 ms, 259 → 226 µs CPU per request. The passes overlap, so read this as "not slower".

**Metadata size.** With `Accept-Encoding: gzip`, the 13 metadata files an app start fetches for the current release (pointer, 5 layer JSON, 5 cell indexes, 2 dataset descriptors) are 2,233,134 bytes stored and 528,646 as the server's gzip (level 6), 24% of it; the aerial cell index alone is 1,183,317 → 320,053. Measured by fetching each both ways from the server and summing body lengths. Requests that do not ask for gzip get the stored bytes as before. The first gzip request for the aerial index took 22.5 ms (compressed on the blocking pool), later ones 0.3 ms (`curl -w %{time_total}`). Compressing every file when a snapshot loads was tried first and rejected: it raised exec-to-first-response from 63 ms to 152 ms and would add the same to the pause every request takes when a release is published.

**Restarts and size.** Timed with `date` around `docker stop`: 10.3 s on the old image, because PID 1 ignored SIGTERM until Docker killed it, and 0.3 s now with no request in flight (requests in flight get up to 8 s). Deploying round 1, which had to stop the old image, took 2.9 s from `docker compose up -t 1` to the first healthy response. From exec to the first `200` on `/v1/release`, polling every 0.5 ms: 60 ms (median of 7 starts; the baseline measured 63–72 ms over three such sets), because the snapshot starts loading before the first request arrives. `docker images` reports 10 MB for the image instead of 122 MB.

## Baseline to final in one run

The two ends compared directly (`3e7749f` against `56aa9f8`), alternating, while other work held the machine at a load average of 27–50; `…-end-to-end-*.json`, medians:

| Condition | Requests/s | p50 | p99 | p99.9 | Server CPU per request | RSS |
| --- | --- | --- | --- | --- | --- | --- |
| Warm, 16 connections, five passes | 3,384 → 5,680 | 3.32 → 1.84 ms | 22.2 → 15.3 ms | 37.1 → 25.4 ms | 415 → 233 µs | 87 → 64 MiB |
| Warm, 1 connection, three passes | 4,390 → 6,813 | 0.172 → 0.103 ms | 1.33 → 0.82 ms | 2.17 → 1.48 ms | 171 → 87 µs | 39 → 44 MiB |
| Cold, 16 connections, five passes | 14,743 → 22,674 | 0.862 → 0.485 ms | 3.93 → 2.99 ms | 5.81 → 5.45 ms | 336 → 235 µs | 67 → 56 MiB |

The warm row is slower in absolute terms than the cold one only because the machine was busier when it ran. On the quietest run, which compared the baseline with round 1 only, the warm figures were 20,158 → 44,020 req/s and p50 0.746 → 0.271 ms.

The same comparison on a quiet machine, 23:29 NZDT the same day: load average 1.4 before it started and 3–7 during it, most of that the benchmark. Three passes each, `…-quiet-*.json`, medians:

| Condition | Requests/s | p50 | p99 | p99.9 | Server CPU per request | RSS |
| --- | --- | --- | --- | --- | --- | --- |
| Warm, 16 connections | 19,959 → 42,218 | 0.747 → 0.284 ms | 2.16 → 1.47 ms | 3.11 → 2.22 ms | 216 → 149 µs | 72 → 56 MiB |
| Warm, 1 connection | 4,432 → 6,915 | 0.172 → 0.101 ms | 1.29 → 0.66 ms | 1.97 → 1.41 ms | 169 → 85 µs | 40 → 44 MiB |
| Cold, 16 connections | 16,721 → 27,487 | 0.800 → 0.398 ms | 3.26 → 2.53 ms | 4.74 → 4.47 ms | 299 → 223 µs | 66 → 57 MiB |

The same run included main at `12ee017`, which adds dataset media objects (`3d16e02`: a third row of object kinds and a media allowlist in the snapshot). Its medians were 39,745, 6,621 and 26,521 req/s and 155, 88 and 229 µs of CPU per request; its passes overlap the final build's in every condition, so it is not measurably different. `compare` found no difference from the deployed build over 12,909 responses.

## Through the tunnel, and rollout

The development server is reached through a Cloudflare tunnel, which speaks HTTP/1.1 to it. Measured from the server's own desk with `curl`, so both directions share one uplink:

- 119 topo50 z13 tiles (mean 88 KB) one after another on one HTTP/2 connection: p50 36 ms, p90 57 ms, p99 234 ms. The same requests on loopback: p50 0.21 ms; the handler's own logged time for them, 0.1 ms. Server time is under 1% of what a client waits for.
- A 48 MB archive: 7.1 and 8.1 MB/s, with the tunnel process using 0.73–0.84 s of CPU per download, about 13% of one core. The uplink is the limit, not the proxy or the server.
- The aerial cell index (1,183,317 bytes) took 0.19–0.21 s before round 2 whatever the client asked for. After it, 0.07 s for a gzip client (320,053 bytes on the wire), and the same for an identity client, because the edge now asks the origin for gzip and decodes it. The 12 metadata files of the release are 2,231,936 → 528,084 bytes for a gzip client.

Each rollout ran the new image beside the live one on a spare port first (`compare`: 12,899 responses, none different beyond the `Vary` header and negotiated gzip of round 2), then recorded status, headers and body hash for 676 local and 260 public requests before the swap and again after it. Bodies and statuses were identical both times. After round 2, JSON fetched through the tunnel with `Accept-Encoding: identity`, as released app builds do, has no `Content-Encoding`, matches the release's SHA-256 and length, and differs in two headers: no `Content-Length`, and a weak ETag of the gzip representation. Revalidating `/v1/release` with the ETag received returns `304`. Restarts took 2.9 s and 3.1 s with the old image's ten-second stop cut short, and 1.1 s once the running image handled SIGTERM.

## What changed

1. **One stat per request for the release pointer.** A published pointer is renamed into place, so its inode changes; a request now stats `current.json`, compares inode, size and times with the snapshot's, and shares the snapshot through a read lock. The per-file comparison of all metadata still runs, at most once a second. Metadata routes serve the bytes verified when the snapshot was built instead of re-reading and re-hashing the file on every request (the 1.2 MB aerial cell index was hashed on each fetch). Tile bodies are no longer copied before being handed to the HTTP layer.
2. **Warm requests answered on the async worker.** When the snapshot is current, the archive is open, its directory is decoded and the tile's pages are in the page cache (`preadv2` with `RWF_NOWAIT`), the request never leaves the thread that read it. Anything that would touch disk falls back to the blocking pool as before. The archive cache grew from 32 entries behind one mutex to 512 in 16 shards, with a per-archive lock taken only while that archive is opened, and validates a cached handle with `fstat` rather than a path lookup. The process raises its own open-file limit at start, and decoded directory leaves share one 256 MiB budget.
3. **Round 2.** Chunked, cursorless archive streaming that yields between chunks; one table of object kinds behind one handle cache, answered inline when the handle is cached; negotiated gzip for JSON; `TCP_NODELAY`; no readahead on tile archives; SIGTERM with a drain deadline; a static binary on `scratch`; a capped container log.

## Not changed then, and why

- **Request logs are still written from the request's thread.** They cost about 9 µs of CPU per request (info against warn level: 141 vs 131 µs on the mix, 59 vs 50 µs on small tiles; printed summaries of three alternating passes). Collecting lines in memory for a writer thread recovered about 3 µs of that on small tiles, nothing measurable on the mix, and cost 10 MiB of resident memory, so it was dropped.
- **The fixed cost of a request is the HTTP layer and the kernel.** A `404` that never touches the store costs 24 µs of server CPU, `/healthz` 31 µs, an empty tile (`204`) 36 µs (200,000 requests each at 16 connections, printed summaries). The 12 µs between the first and the last is all the routing, lookup, hashing and allocation there is to trim, against 150–260 µs for a mix request that mostly moves 82 KiB.
- **The snapshot keeps parsed JSON for every cell** (about 33 MiB of anonymous memory after start, for two releases of about 9,000 cells each). A compact cell record would save perhaps half of it; no request is slower for it.
- **Tile ETags are still the SHA-256 of the tile.** Hashing is now the largest single piece of user CPU in a warm tile request: about 26 µs of 146 µs on this list when timed inside the handler, and a throwaway build with a constant-time validator used about 15 µs less server CPU per request over four alternating passes (166–187 vs 152–167 µs, one outlier excluded, printed summaries), with no visible change in latency. A validator derived from the archive hash, offset and length would need no hashing and no read for `HEAD` or `304`, but it changes a header value that clients may hold, for no gain in correctness or cacheability, so it is left as a decision for the API's owners.
- **Tiles are read with `pread`, not mapped.** Mapping would save one copy of the tile but makes a page fault block an async worker and turns a truncated object into `SIGBUS`. The copy measured 15 µs per request.
