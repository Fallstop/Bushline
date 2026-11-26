# Self-hosted tile server

`tileserver/` is a standalone Cargo workspace with the `bushline-tiles` binary and a library used by its integration tests. It implements [tile API v1](tile-api.md); the Android client and the server coordinate through that committed contract. No remote host or deployment is configured.

The reader/writer follows the [PMTiles v3 specification](https://github.com/protomaps/PMTiles/blob/main/spec/v3/spec.md). Direct dependency versions are exact and Cargo.lock pins transitive versions. Tokio/Axum supply h1/h2c; serde handles bounded JSON; SHA-256 identifies bytes; flate2 decodes internal gzip directories/metadata only; lru bounds handle/directory retention; tokio-util streams archives; clap and tracing provide CLI/configuration and JSON request logs. There is no image codec or tile compressor dependency.

## Run locally

```sh
export BUSHLINE_DATA_DIR="$HOME/.local/share/bushline/tiles"
export BUSHLINE_FIXTURE_ROOT=/path/to/main-checkout
./tileserver/scripts/fixture.sh
cargo run --locked --release --manifest-path tileserver/Cargo.toml -- serve
```

The fixture script reads only the three existing archives under the supplied checkout's `data/`. It writes objects and metadata into `BUSHLINE_DATA_DIR`, which otherwise defaults to `~/.local/share/bushline/tiles`. It never reads `.env`. Python 3 is needed only by the development scripts. Generated objects are never committed. The fixture is **partial development coverage**, not nationwide data or a navigation-ready offline pack.

`BUSHLINE_LISTEN` defaults to `127.0.0.1:8088`; `serve --listen` overrides it. `--data-dir` is a global CLI option, before the subcommand. `RUST_LOG` controls structured JSON logs; the default is `info`, including method, path, status and elapsed microseconds for each request. `/healthz` is outside `/v1`: GET/HEAD return 200 with JSON `{}` only when metadata can be loaded consistently; otherwise 503. Health does not scan every object's contents.

The server accepts HTTP/1.1 and HTTP/2 prior-knowledge h2c. TLS and HTTP/3 belong at a reverse proxy. Preserve validators, ranges, identity archive bytes and `no-transform`; do not add HTTP compression to archive responses. No rate limiter or browser CORS policy is installed.

For Docker:

```sh
docker build -t bushline-tiles:local tileserver
BUSHLINE_DATA_DIR="$HOME/.local/share/bushline/tiles" ./tileserver/scripts/docker-smoke.sh
# From tileserver/, after assembling the fixture:
docker compose up --build
```

Compose mounts data read-only and binds the published port to loopback. The container runs as UID/GID 65534, with a read-only root filesystem and no capabilities. Ensure directory traversal and file-read permissions permit that UID. The image is the statically linked binary alone on `scratch` (10 MB; it was 122 MB on `debian:bookworm-slim`), so there is no shell to `docker exec`, and `BUSHLINE_LISTEN` must be a numeric address: a static binary cannot resolve host names. `serve` stops on SIGTERM as well as SIGINT, closing idle connections and giving requests in flight eight seconds to finish before it exits regardless; before, as PID 1 it ignored SIGTERM and every `docker stop` waited ten seconds to kill it. Connections are accepted with `TCP_NODELAY`: with Nagle's algorithm, one small HTTP/2 response in a hundred waited 40 ms for the client's delayed ACK. All reads are positional (`pread`, Linux `preadv2`). This implementation is Linux-only.

`compose.yaml` also carries the static file server for `/topo/` (vector Topo packs and the walking network, with their JSON pointers) behind the `topo` profile, configured by `tileserver/Caddyfile`: content-named `.tpk` and `.tnk` files are immutable and read by range, and every `.json` pointer is `no-cache`. It also runs as UID/GID 65534, so the pack directory must be readable by that user. A reverse proxy routes `/topo/` to it and everything else to `tiles`.

## Development release and long-lived dev server

`tileserver/scripts/dev-release.sh` builds the development release: **NZ-wide OSM vector** plus the Anchorage Topo50 and aerial fixtures. It extracts Protomaps build `20261031` (schema 4.15.2, the schema the app's style accepts) for bbox `166.3,-47.4,178.7,-34.3` at z0–14 into `$BUSHLINE_SOURCES_DIR` (default `~/.local/share/bushline/sources`) and checks it against a pinned SHA-256; re-extraction was measured to be byte-identical. Measured on 2026-11-01: 36 range requests, 328 MB transferred, a 314 MB archive with 599,348 tiles; assembled with `cellZoom` 10 into 1,836 cells. The Chatham Islands are excluded until the client supports antimeridian bounds.

```sh
BUSHLINE_FIXTURE_ROOT="$PWD" BUSHLINE_RELEASE=2026.11-nz1 ./tileserver/scripts/dev-release.sh
```

A long-lived development server runs as its own Docker Compose project kept **outside the repository**, because it names a personal hostname and tunnel: the `tiles` service (built from `tileserver/`, data mounted read-only, published on `127.0.0.1:8088`) and a pinned `cloudflare/cloudflared` service with a dedicated named tunnel, both `restart: unless-stopped`. Create the tunnel with its own config file. `cloudflared tunnel route dns` honours a `tunnel:` key in `~/.cloudflared/config.yml` over its argument, so pass an explicit `--config` and the new tunnel's UUID, and check the logged tunnel ID.

Verified through the tunnel: metadata hashes, `206`/`If-Range`/`416` archive ranges with strong ETags intact, `304` on the release, `204` outside coverage, and `Content-Encoding: gzip` MVT for clients that accept gzip (Cloudflare decompresses for clients that do not; archives are never encoded). Point a debug build at it with `-Pbushline.apiOrigin=<origin>`; keep the origin in the ignored `.env` as `BUSHLINE_API_ORIGIN`.

## Store layout and publication

```text
current.json
objects/<lowercase-sha256>.pmtiles
releases/<release>/release.json
releases/<release>/layers/<layer>.json
releases/<release>/layers/<layer>/cells.json
releases/<release>/datasets/<dataset>.json
releases/<release>/datasets/<dataset>.media.json
dataset-objects/<lowercase-sha256>.geojson.gz
media-objects/<lowercase-sha256>.avif
live/doc-alerts.json
```

`live/` holds data that changes without a release ([tile-api.md](tile-api.md#live-data)). The DOC alerts refresh (`tooling/maps/doc-guide-refresh.sh`) is its only writer and replaces the file by rename; `assemble` and `gc` never touch it, and the serving process still needs only read access. A missing file is a `404`, an invalid or oversized one a `503`, and each version is read once and kept by its inode, size and times.

Dataset objects and media objects have their own directories so a `gc` built before them, which only scans `objects/`, can never delete them. A `.media.json` file is the server-side index of a dataset's photos ([tile-api.md](tile-api.md#dataset-media)); it is pinned by the descriptor and never served.

`current.json` contains the exact `/v1/release` JSON bytes. A release's immutable `release.json` preserves its original publication record. Only the current pointer's `retained` list determines access to older releases; older pointers' own retained lists are not followed recursively. Object access uses the union of references from that set of releases. Unlisted files remain inaccessible even if they exist on disk.

Each request stats the current pointer and obtains one `Arc` snapshot containing all verified layer/index metadata and the object allowlist. Publication renames a new pointer into place, which changes its inode, so a pointer change is detected on the next request, without a timer or restart. Snapshot construction verifies metadata SHA-256, byte sizes, limits, IDs, URLs, index order/uniqueness and coordinate/zoom bounds before installing it. While the store is consistent, at most once a second (`store::RECHECK`) a request also re-reads the pointer and compares every metadata file's inode, size and times with the verified ones; any difference rebuilds the snapshot. Metadata routes serve the bytes verified at load, never the disk's, so an edit in place to a published file (which a store never needs) cannot be served: within that second the verified copy still is, after it requests fail closed with 503. While the store is inconsistent every request rebuilds and fails, as before, so recovery is seen by the next request. An invalid new pointer fails closed with 503 instead of silently continuing to serve the old current release. In-flight requests keep their existing snapshot through completion.

`assemble` writes content-addressed objects, fsyncs them, stages and fsyncs metadata, renames the immutable release directory, validates the candidate, and finally fsyncs and atomically renames `current.json`. Publication should have one writer; the serving process needs only read access. Never edit published files in place. An interrupted build can leave unreferenced objects or `.stage-*`/temporary files; they are never served. Remove abandoned staging files before retrying within the same long-running library process. Existing release IDs are rejected.

Keep dropped objects and release directories until in-flight reads have drained. No automatic garbage collector deletes them. `--retain` specifies the **complete** retained set for the new pointer, not an incremental addition. Without it, all older releases immediately become inaccessible to new requests. To roll back, atomically restore a previously verified pointer whose metadata/objects remain present.

Tile requests look up PMTiles cumulative Hilbert IDs through root/leaf directories and send the stored bytes with positional reads. Archives the server opens for this (`Archive::open_for_tiles`) are marked `POSIX_FADV_RANDOM`: with readahead a cold request list read nearly twice the bytes it served from disk. `assemble` and the other build tools copy archives front to back and keep readahead. There is no tile decode or re-encode, and no tile-payload cache. The archive-handle cache holds 512 parsed archives in 16 independently locked LRU shards; each archive caches its root and up to 24 decoded leaves of at most 256 KiB each (a national aerial cell has 22). Larger leaves are read without retention. A cached handle is checked with `fstat` on each use: an object whose link count reached zero (deleted or renamed over) or whose size changed is reopened by path, and a missing one fails. An object deleted from `objects/` while another hard link to it exists keeps being served from the open handle until it is evicted; nothing in the pipeline hard-links objects.

Memory and descriptors are bounded: the roots the writer produces are uncompressed and at most 16 KiB encoded (about 128 KiB decoded) per open archive, decoded leaves across all archives share a 256 MiB budget (`archive::LEAF_BUDGET`) past which leaves are decoded per lookup and not kept, and the national store's largest archives decode to 175 KiB in total. The caches keep up to 576 files open, so `serve` raises its soft `RLIMIT_NOFILE` to the hard limit (at most 65,536) at start; containers commonly start at 1,024. A separate LRU holds 64 handles for streaming full/ranged objects of every kind, validated the same way. Outstanding requests can keep evicted handles alive.

A request is answered on the async worker that received it when everything it needs is in memory: the snapshot, the open archive, its directory, and the tile's pages in the OS page cache (`preadv2` with `RWF_NOWAIT`, tiles up to 1 MiB). Anything that would wait for disk (a snapshot recheck, an archive not yet open, a directory leaf or tile not cached) runs in Tokio's blocking pool instead.

Whole objects under `/v1/o/` are one table of kinds in `routes.rs` (suffix, store directory, media type, and the snapshot's allowlist), served through one handle cache (`Store::file`), so a new kind of object is a new row. Bodies stream in chunks of up to 256 KiB (`stream::RangeReader`) by positional reads on the shared handle, so concurrent ranges of one object cannot disturb each other: pages already in the page cache are copied on the async worker, which is given back to other requests after each chunk, and the rest are read on the blocking pool. A client that stops reading holds one chunk plus what the HTTP layer has queued for its socket, about 0.7 MiB in all (it was about 64 KiB when chunks were 4 KiB), and there is no rate limit between downloads and tiles. The JSON routes can also be sent gzip-encoded ([tile-api.md](tile-api.md#json-content-coding)); a representation is compressed by the first request that asks for it and kept for the life of the snapshot. Measurements are in [tile-server-performance.md](tile-server-performance.md).

Directory/PMTiles metadata decoding is capped at 16 MiB (including decoded entry storage); tile buffers are sized to the requested tile. Release and layer JSON are capped at 256 KiB; cell indexes at 8 MiB. A listed archive missing from storage returns 404 on the object route, matching the backend contract; a tile requiring it returns 503. Missing/invalid publication metadata and object size mismatches return 503. All errors are bodyless and `no-store`.

## Assemble configuration

```sh
cargo run --locked --release --manifest-path tileserver/Cargo.toml -- assemble \
  --release 2026.11-dev2 --published 2026-11-01T00:00:00Z \
  --config /path/to/osm.json --config /path/to/aerial.json \
  --retain 2026.11-dev1
```

Repeat `--config` for each layer and `--retain` for each older release. Supply an explicit UTC publication timestamp so rebuild inputs are reproducible. Config JSON rejects unknown fields:

```json
{
  "id": "aerial",
  "name": "Development imagery",
  "input": "/path/to/source.pmtiles",
  "cellZoom": 12,
  "attribution": "Use the actual source attribution",
  "sources": [{ "id": "survey-id", "licence": "CC-BY-4.0" }],
  "encoding": { "codec": "aom", "qualityByZoom": { "17": 50, "18": 35 } },
  "tileSize": 512,
  "schema": null,
  "description": "Development coverage only"
}
```

`input` resolves against the process working directory, not the config's directory. The format, tile compression, zoom limits and layer bounds come from the input header; vector `vector_layers` comes from archive metadata. Vector configs must supply `schema`. Sources and encoding are preserved verbatim. All configured source IDs are attached to every cell; assemble cannot infer per-tile survey ownership. Build separate appropriately scoped inputs/configs when that distinction matters.

Instead of `input`, a config may give `"cells": "/path/to/manifest.json"` (exactly one of the two): `{"overview": "<path>" | null, "cells": [{"x": 4016, "y": 2559, "path": "<archive>", "sourceIds": ["<layer source id>"]}]}`. Each prebuilt archive must hold only tiles at or above `cellZoom` inside its own cell, and the overview only tiles below it. Every `sourceIds` entry must name a configured source, so per-cell provenance can be precise. All archives must share tile type and compression. Layer zooms come from the tiles and bounds from the union of archive headers. Archives are rewritten through the same canonical writer, so a cell's object hash does not depend on which path produced it. The national pipeline uses this mode ([coverage-pipeline.md](coverage-pipeline.md)).

Repeat `--dataset /path/to/dataset.json` to publish datasets with the release ([tile-api.md](tile-api.md#datasets)). The config rejects unknown fields: `{"id", "name", "snapshotDate", "attribution", "sources", "files": [{"id", "path"}], "media": {"dir"}}`, where the optional `media.dir` holds the AVIF objects the files link to, each named by its SHA-256. Assemble parses each GeoJSON file (a FeatureCollection with unique string feature IDs, at most 64 MiB), gzips it at the best level with a zero timestamp so identical input gives an identical object, and checks the descriptor against the client's rules. `tooling/maps/doc_national.py` writes the DOC config; see [doc-national.md](doc-national.md).

`bushline-tiles gc` lists objects, dataset objects and media objects that no current or retained release references; `gc --delete` removes them. It refuses to run within 10 minutes of a `current.json` change so in-flight reads of the previous pointer can drain. Release directories are left in place.

Before publishing, cross-check a store with the app's own parsers: `BUSHLINE_RELEASE_STORE=<data dir> [BUSHLINE_RELEASE=<id>] ./gradlew :shared:jvmTest --tests '*ReleaseStoreTest'`. It verifies every layer JSON and cell index hash and size, parses them with the shared tile API rules, and checks every referenced object's size and SHA-256.

Splitting expands run-length entries into actual Hilbert IDs, partitions below/at `cellZoom`, and writes sorted PMTiles v3 directories with adaptive leaf fanout. Payload bytes are copied unchanged, including gzip MVT. Objects contain canonical raster `{}` metadata or vector `vector_layers`, header bounds computed from their own tiles, and no release-specific data. Therefore changing a release name or tiles in another cell does not change an unchanged cell's object hash. PMTiles files themselves need not match the input archive's layout or hash. Cells advertise their actual min/max stored zoom; no missing zoom is synthesized. Cells are sorted by x then y. Aerial at minzoom/cellZoom 12 has no overview.

Committed fixtures are `tileserver/fixtures/{osm,topo50,aerial}.json`. The script overrides only input paths. Default release ID is `2026.11-dev1`; override with `BUSHLINE_FIXTURE_RELEASE` for later builds. Additional CLI flags, including `--retain`, are forwarded.

## Fixture rights and fidelity

Attribution/licence/source facts were copied from the two source manifests and checked against Anchorage processing/validation records and the retained licence notices. This pipeline rearranges existing approved fixture bytes; it does not fetch hosted tiles or original imagery. No public OSM tile server is used.

- OSM: Protomaps v4.15.2 dated 2026-10-31, OSM replication timestamp retained, ODbL-1.0/Produced Work attribution and licence links, plus Natural Earth public-domain credit. The archive's vector-layer schema is retained.
- Topo50: BP25 GeoTif v1-05, LINZ CC BY 4.0 credit and modifications retained. Its HTTP modification date is explicitly **not** a survey date. Existing PNG bytes remain PNG; untested AVIF q75 conversion is outside assemble.
- Aerial: Tasman District Council licensor, Aerial Surveys producer, LINZ host/processor, CC BY 4.0, NZ capture dates 6 December 2024–27 March 2025. AVIF graded by zoom (q35 at z18, q50 z17, q65 z16, q80 z12–15), AOM speed 8, 8-bit 4:2:0 and lossless alpha settings remain recorded. Source resolution is 0.25 m; the original fixture explicitly records z18's 1.109× resampling and 0.2255 m output pixels. Assemble preserves that caveat and performs no additional upsampling. These are historic aerial photos, not current conditions.

The source manifests and provenance remain development inputs in the main checkout. Fixture layer descriptions retain partial-coverage and readiness caveats. This server does not provide a MapLibre style, glyphs, sprites, routing or elevation data and does not make an offline navigation-readiness claim.

## Validation and measured results

Run:

```sh
cargo fmt --manifest-path tileserver/Cargo.toml --check
cargo clippy --locked --manifest-path tileserver/Cargo.toml --all-targets -- -D warnings
cargo test --locked --manifest-path tileserver/Cargo.toml
BUSHLINE_FIXTURE_ROOT=/path/to/main-checkout \
  cargo test --locked --manifest-path tileserver/Cargo.toml -- --include-ignored --nocapture
```

The normal CI suite uses generated tiny PMTiles inputs and real ephemeral TCP listeners. The opt-in fixture test requires ignored local data and is run separately, not skipped as evidence of correctness. Both were run successfully during implementation. It checks every one of the 72 OSM, 183 PNG and 750 AVIF input tiles against assembled archives and actual HTTP responses: **1,005 tiles**, with **12 byte-deterministic object hashes** across two releases. Synthetic tests also check distinct cell maxzoom, immutable IDs, leaf directories with 20,000 entries and concurrent positional readers.

Archive HTTP tests port the removed Worker's 27 parameterized cases to `/v1/o/*`, including its 100,003-byte transport fixture and an empty-object edge case. Coverage includes clamping, suffix/open/one-byte ranges, oversized decimal offsets, malformed/inverted/multiple/long ranges, ignored date conditions, strong/weak/list/star validators, If-Match precedence, If-Range mismatch before unsatisfiable-range handling, HEAD, bodyless 304 without Content-Length, resume reconstruction, headers, size mismatch and unpublished/missing artifacts. Other tests cover 200/204/404/405/503, exact gzip bytes, metadata conditions, h2c, pointer swaps under requests, retained/dropped releases and objects, corrupt/oversized/missing metadata, paths, encoded paths and queries.

Docker was built locally and the non-root/read-only container smoke test verifies health, release, all three layers, full archive SHA-256, byte ranges and live tiles.

Measured on 2026-11-01: **48,132 requests/s**, **p50 0.259 ms**, **p99 1.482 ms**, **zero errors** across **320,000 requests** at concurrency **16** in **6.648 s**, after 100 warmup requests. The request was the 852-byte aerial z18/257097/163806 tile, with warm OS page cache and directory/handle caches. Raw results and context: [warm-aerial.json](../tileserver/benchmarks/warm-aerial.json).

Machine: AMD Ryzen 9 5900X (12 cores / 24 logical CPUs), 62 GiB visible RAM, x86_64 Linux 7.2.9-1-MANJARO, Rust 1.98.1 release build. The native Linux server and Rust client shared the machine; HTTP/1.1 loopback, no TLS/proxy, info-level JSON request logs written to a local file, no CPU pinning. This single repeated small tile is a warm-read smoke measurement, not a claim about cold reads, large tiles, nationwide workloads, uplink capacity, Android performance or battery. That `load` example has since become the request-mix replayer described in [tile-server-performance.md](tile-server-performance.md), which holds the current numbers for the national store.

## Contract questions

1. TileJSON's `tileSize` for MVT has no source pixel dimensions (the source manifest says null). The fixture declares 512 as the renderer convention; raster sizes are factual 256/512. The contract requires one tile size but does not define vector semantics.
2. The API allows 204 tiles and also says all immutable responses have strong ETags. Empty tiles use SHA-256 of empty bytes as their validator; matching If-None-Match returns 304. Neither contract defines a distinct no-data validator.
3. `published` is passed through from the assembler's explicit argument. The contract supplies an RFC3339 example without a formal grammar or timestamp validation rule.
4. The contract has no empty-overview representation. When there are no stored tiles below `cellZoom`, overview is omitted; ordinary inputs with minzoom equal to cellZoom follow the explicit rule.
5. Cell `sourceIds` cannot be spatially inferred from the specified small layer config. All configured sources are conservatively listed; no false survey precision is invented.

## Known gaps and limits

- No nationwide assembly, reverse-proxy deployment, Android decode/projection test, device performance or battery test is claimed. The existing aerial fixture's resampling caveat is retained; nationwide source-resolution policy remains unchanged.
- PMTiles input internal compression supports none/gzip; Brotli/zstd archives must first be repackaged without changing tile payloads. Accepted tile formats/compression match the API (PNG/WebP/AVIF/MVT, gzip only for MVT). Deeply nested directories beyond four levels and oversized directories/metadata are rejected.
- Assembly indexes all input tile entries and all groups in memory; it streams tile payloads individually but is not yet an external-sort nationwide build pipeline. Very large overview indexes need memory sizing. Deduplication is at whole-object level, not within the rewritten archive.
- The store is trusted, immutable, operator-managed storage. Metadata hashes are checked on load; object hashes are computed on publication. Serving checks object sizes and archive structure, not a full SHA-256 scan per read. Same-size on-disk payload corruption needs filesystem integrity monitoring or an external scrub. Do not mutate objects under their content-addressed names.
- One publication writer at a time; no cross-process publication lock. Garbage collection is the manual `gc` command. Failed attempts may leave staging data. Retention is an access policy, not disk reclamation.
- Cargo.lock uses valid compact TOML package tables to keep every committed file below 400 lines; unlocked Cargo commands may regenerate its formatting.
