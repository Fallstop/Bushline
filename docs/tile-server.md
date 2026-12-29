# Self-hosted tile server

`tileserver/` is one program in [Blood](https://github.com/anomalyco/blood), `bushline-tiles`: it serves a store of map releases, makes releases and sweeps what none of them needs. It implements [tile API v1](tile-api.md); the clients and the server coordinate through that committed contract. [Every change on `main` that passes CI is published](#publishing-the-image) for the live server.

Archives follow the [PMTiles v3 specification](https://github.com/protomaps/PMTiles/blob/main/spec/v3/spec.md). `tileserver/package.lock` pins the only package beside the standard library, Blood's own `http`, by its hash; the server takes the HTTP/2 framing from it. There is no image codec and no tile compressor. Blood and its packages are under the MIT licence, and so is musl, which the image's program is linked with.

| Folder | What is in it |
| --- | --- |
| `server/` | processes, connections, HTTP/1.1 and HTTP/2, the request log |
| `wire/` | requests and answers: heads, targets, ranges, conditions, dates |
| `store/` | what the server knows of the store: verified metadata, open archives, address pages |
| `pmtiles/` | archives: headers, directories, tile numbers |
| `publish/` | `assemble` and `gc` |
| `bench/` | `tiles-bench`, which measures a server ([tile-server-performance.md](tile-server-performance.md)) |
| `scripts/` | builds, fixtures, checks and benchmarks |

Tests are in the `*_tests.blood` files beside the code.

## Run locally

```sh
export BUSHLINE_DATA_DIR="$HOME/.local/share/bushline/tiles"
export BUSHLINE_FIXTURE_ROOT=/path/to/main-checkout
./tileserver/scripts/fixture.sh
"$(tileserver/scripts/build.sh)" serve
```

`scripts/build.sh` builds the program into `build/tileserver/` and prints its path. It needs Linux on x86-64, Clang 16 or newer, lld and git. `tooling/blood.sh` fetches the pinned compiler if it is not installed.

The fixture script reads only the three existing archives under the supplied checkout's `data/`. It writes objects and metadata into `BUSHLINE_DATA_DIR`, which otherwise defaults to `~/.local/share/bushline/tiles`. It never reads `.env`. The scripts run Python through [uv](https://docs.astral.sh/uv/). Generated objects are never committed. The fixture is **partial development coverage**, not nationwide data or a navigation-ready offline pack.

`BUSHLINE_LISTEN` defaults to `127.0.0.1:8088`; `serve --listen` overrides it. `--data-dir` comes before the command and overrides `BUSHLINE_DATA_DIR`. `--workers` or `BUSHLINE_WORKERS` sets the number of processes that answer; the default is one for every six processors, from two to four. The log is a line of JSON for each request, with method, path, status and elapsed microseconds. When something in the store cannot be served, a line of level `WARN` before it names the file and says what is wrong with it. `BUSHLINE_LOG`, or `RUST_LOG` as deployments already set it, filters it by level: `info` is the default, `warn` leaves the requests out, and `target=level` works too. `/healthz` is outside `/v1`: GET/HEAD return 200 with JSON `{}` only when metadata can be loaded consistently; otherwise 503. Health does not scan every object's contents.

The server accepts HTTP/1.1 and HTTP/2 prior-knowledge h2c. TLS and HTTP/3 belong at a reverse proxy. Preserve validators, ranges, identity archive bytes and `no-transform`; do not add HTTP compression to archive responses. No rate limiter or browser CORS policy is installed.

For Docker:

```sh
docker build -f tileserver/Dockerfile -t bushline-tiles:local .
tileserver/scripts/docker-smoke.sh
docker compose -f tileserver/compose.yaml up --build
```

The image is built from the root of a checkout, because `tooling/` brings the compiler; `tileserver/Dockerfile.dockerignore` keeps everything else out. The smoke test has the image assemble a tiny release and then checks it run the way Compose runs it. With `BUSHLINE_DATA_DIR` set it checks the image over that store instead, which it only reads.

Compose mounts data read-only and binds the published port to loopback. The container runs as UID/GID 65534, with a read-only root filesystem and no capabilities. Ensure directory traversal and file-read permissions permit that UID. The image is the statically linked program alone on `scratch` (4.1 MB, 1.4 MB to pull), so there is no shell to `docker exec`. `BUSHLINE_LISTEN` is a numeric address or `localhost`; other names are not looked up. `serve` stops on SIGTERM as well as SIGINT, closing idle connections and giving requests in flight eight seconds to finish before it exits regardless. Connections have `TCP_NODELAY`: with Nagle's algorithm, one small HTTP/2 response in a hundred waited 40 ms for the client's delayed ACK. The server is for Linux only.

`compose.yaml` also carries the static file server for `/topo/` (vector Topo packs and the walking network, with their JSON pointers) behind the `topo` profile, configured by `tileserver/Caddyfile`: content-named `.tpk` and `.tnk` files are immutable and read by range, and every `.json` pointer is `no-cache`. It also runs as UID/GID 65534, so the pack directory must be readable by that user. A reverse proxy routes `/topo/` to it and everything else to `tiles`.

## Development release and long-lived dev server

`tileserver/scripts/dev-release.sh` builds the development release: **NZ-wide OSM vector** plus the Anchorage Topo50 and aerial fixtures. It extracts Protomaps build `20261031` (schema 4.15.2, the schema the app's style accepts) for bbox `166.3,-47.4,178.7,-34.3` at z0–14 into `$BUSHLINE_SOURCES_DIR` (default `~/.local/share/bushline/sources`) and checks it against a pinned SHA-256; re-extraction was measured to be byte-identical. Measured on 2026-11-01: 36 range requests, 328 MB transferred, a 314 MB archive with 599,348 tiles; assembled with `cellZoom` 10 into 1,836 cells. The Chatham Islands are excluded until the client supports antimeridian bounds.

```sh
BUSHLINE_FIXTURE_ROOT="$PWD" BUSHLINE_RELEASE=2026.11-nz1 ./tileserver/scripts/dev-release.sh
```

A long-lived development server runs as its own Docker Compose project kept **outside the repository**, because it names a personal hostname and tunnel: the `tiles` service (built with the root of a checkout as context and `tileserver/Dockerfile`, data mounted read-only, published on `127.0.0.1:8088`) and a pinned `cloudflare/cloudflared` service with a dedicated named tunnel, both `restart: unless-stopped`. Create the tunnel with its own config file. `cloudflared tunnel route dns` honours a `tunnel:` key in `~/.cloudflared/config.yml` over its argument, so pass an explicit `--config` and the new tunnel's UUID, and check the logged tunnel ID.

Verified through the tunnel: metadata hashes, `206`/`If-Range`/`416` archive ranges with strong ETags intact, `304` on the release, `204` outside coverage, and `Content-Encoding: gzip` MVT for clients that accept gzip (Cloudflare decompresses for clients that do not; archives are never encoded). Point a debug build at it with `-Pbushline.apiOrigin=<origin>`; keep the origin in the ignored `.env` as `BUSHLINE_API_ORIGIN`.

### Publishing the image

CI publishes the image it has checked as `ghcr.io/fallstop/bushline-tiles`. The live server follows the tag `main`, so **a push to `main` that changes the tile server deploys it**. A push that changes nothing the image is built from restarts nothing. Each published commit has a tag of its own, its first eight characters: to go back at once, have the server run an earlier one; to go back for good, revert the change on `main`. The maps are not in the image and are published apart from it.

### Changing the running version, and going back

Keep the image that runs now under a tag of its own (`docker tag bushline-tiles:dev bushline-tiles:prev`) before the new one takes its tag. Run the new image beside it on a spare loopback port over the same store, compare the two with [`compare.py`](tile-server-performance.md#method), then start it with `docker compose up -d --no-build tiles`. To go back, give the kept image its old tag again and run the same command. A store made or changed by either version is served by the other.

Until the end of 2026 the server was another program, in Rust. The last commit that has it is `3889b8b`: `git archive 3889b8b tileserver` gives its sources, and there the image is built with `docker build tileserver`. Its answers differ from those of this one in the bytes and ETags of gzip JSON, and the names of dataset objects change once with the first release this one publishes, as gzip packs them differently. Clients then fetch those files again.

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
dataset-objects/<lowercase-sha256-of-the-content>.geojson.zst
media-objects/<lowercase-sha256>.avif
live/doc-alerts.json
```

`live/` holds data that changes without a release ([tile-api.md](tile-api.md#live-data)). The DOC alerts refresh (`tooling/maps/doc-guide-refresh.sh`) is its only writer and replaces the file by rename; `assemble` and `gc` never touch it, and the serving process still needs only read access. A missing file is a `404`, an invalid or oversized one a `503`, and each version is read once and kept by its inode, size and times.

Dataset objects and media objects have their own directories so a `gc` built before them, which only scans `objects/`, can never delete them. A `.media.json` file is the server-side index of a dataset's photos ([tile-api.md](tile-api.md#dataset-media)); it is pinned by the descriptor and never served.

The `.geojson.zst` files are the only ones that no release names and that may be missing: clients then get a `404` and fetch the gzip form. Their name is the hash of what is in them. The server opens one when it is asked for, hashes it then for its ETag and keeps it open like other objects, so a file that is added, replaced by a rename or removed counts from the next request on, without a restart or a new release. A `gc` built before them removes them all; the `store` command [below](#assemble-configuration) brings them back.

`current.json` contains the exact `/v1/release` JSON bytes. A release's immutable `release.json` preserves its original publication record. Only the current pointer's `retained` list determines access to older releases; older pointers' own retained lists are not followed recursively. Object access uses the union of references from that set of releases. Unlisted files remain inaccessible even if they exist on disk.

Each request stats the current pointer and is answered from one snapshot: all metadata of the served releases, verified, and the list of their objects. Publication renames a new pointer into place, which changes its inode, so a new release is seen by the next request, without a timer or restart. Building a snapshot verifies metadata SHA-256, byte sizes, limits, IDs, URLs, index order and uniqueness, and coordinate and zoom bounds. While the store is consistent, at most once a second (`RECHECK_NS`) a request also compares every metadata file's inode, size and times with the verified ones; any difference rebuilds the snapshot. Metadata routes send the bytes verified at load, never the disk's, so an edit in place to a published file (which a store never needs) cannot be served: within that second the verified copy still is, after it requests fail closed with 503. While the store is inconsistent every request looks again and fails, so recovery is seen by the next request. An invalid new pointer gives 503 instead of silently continuing to serve the old release. Answers under way finish from the files they began with.

`assemble` writes content-addressed objects, fsyncs them, stages and fsyncs metadata, renames the immutable release directory, reads the whole release back as the server will, and finally fsyncs and atomically renames `current.json`. An object the store already has is not written again. The cells of a layer and the photos of a dataset are written eight at a time, as a release otherwise spends most of its time waiting for one fsync after another. `assemble` and `gc` hold a lock on `.writer.lock` in the store, so a second one waits until the first is done, also if it is the version in Rust. The serving process needs only read access. Never edit published files in place. An interrupted build can leave unreferenced objects, temporary files or `releases/.stage`; they are never served, the next `assemble` starts its staging folder afresh, and `gc --delete` removes what is left among the objects and releases. Existing release IDs are rejected.

Keep dropped objects and release directories until in-flight reads have drained. Nothing deletes them until somebody runs `gc --delete`. `--retain` specifies the **complete** retained set for the new pointer, not an incremental addition. Without it, all older releases immediately become inaccessible to new requests. To roll back, atomically restore a previously verified pointer whose metadata/objects remain present: copy the older release's `release.json` beside `current.json` and rename it over that. The older pointer needs the releases it retained in its day too. When `gc --delete` has removed one of them, every request gets 503 with that pointer, so sweep only when no way back is wanted, and look at `/healthz` after a rollback.

### How requests are answered

The process that is started serves nothing itself. It opens the port and starts the workers, which share it, and starts another when one ends, more and more slowly (up to five seconds) if new ones die young or cannot be started. It says so on standard error. A worker that dies takes its own connections along and nobody else's. `SIGTERM` closes the port for all of them, and they finish as described above.

A worker is one thread that owns its connections (HTTP/1.1 or HTTP/2, at most 10,000) and all it has cached, so nothing in it is locked, and 16 threads that wait for the disk and compress. The thread answers a request at once when everything for it is in memory: the snapshot, the archive with its directory, and the tile's pages in the page cache. It also opens a file or an archive itself, and decodes a leaf directory of up to 16 KiB, if the kernel has all of it in memory: `openat2` with `RESOLVE_CACHED` and `preadv2` with `RWF_NOWAIT` do not wait for a disk, and say so when they would have to. Whatever would have to wait goes to the other threads, and requests for the same thing wait for it together. On a file system that cannot tell what is cached, such as tmpfs or overlayfs, every first read goes that way.

A tile is found by its number along the Hilbert curve in the archive's root and leaf directories, and its stored bytes are sent. It is never decoded, packed or kept in memory by the server. Its ETag is the SHA-256 of its bytes, so the first request for a tile reads and hashes it: in the thread that answers if the page cache has the tile and it is no larger than 512 KiB, else in one of the others. The hashes are kept in one table for all workers, a file in memory with 131,072 places (5 MiB at most), so each tile is hashed once and not once by each worker. A place holds one hash and a newer tile takes it over; each entry is sealed with a hash of the archive, the tile's place in it and the ETag, so one that is half written or of another tile is not taken for good. If the kernel gives no such file, the server works without the table and hashes a tile for each request. A tile whose hash is known goes from the page cache to the socket with `sendfile`. Archives opened for tiles are marked `POSIX_FADV_RANDOM`: with readahead a cold list of requests read nearly twice the bytes it served from disk.

Each worker keeps:

| What | At most |
| --- | --- |
| open archives with their root directories | 512, the one used longest ago goes first |
| decoded leaf directories | 24 of an archive, each up to 256 KiB, and 256 MiB of all; others are decoded for the one lookup |
| open files for whole objects | 64 |
| address pages | 512, and 8 being built at a time |

An open file is checked with `fstat` on each use: an object that was deleted, replaced or changed in size is opened again by its path, and a missing one fails. An object deleted from `objects/` while another hard link to it exists keeps being served until its file is closed; nothing in the pipeline hard-links objects. The root directories the publisher writes have at most 16 KiB. `serve` raises its soft limit of open files to the hard one (at most 65,536), as containers commonly start at 1,024.

Whole objects of every kind under `/v1/o/` go out with `sendfile`, at most 256 KiB before the next connection gets its turn, and only what the page cache has; the rest is read by the other threads first. A client that stops reading holds up nobody and is let go after ten minutes. There is no rate limit between downloads and tiles. The JSON routes can also be sent gzip-encoded ([tile-api.md](tile-api.md#json-content-coding)); the first request for a file's gzip form makes it, and it is kept for the life of the snapshot. Measurements are in [tile-server-performance.md](tile-server-performance.md).

Directories and archive metadata are capped at 16 MiB, decoded; a tile at 32 MiB. Release and layer JSON are capped at 256 KiB; cell indexes at 8 MiB. A listed archive missing from storage returns 404 on the object route, matching the backend contract; a tile requiring it returns 503. Missing/invalid publication metadata and object size mismatches return 503. All errors are bodyless and `no-store`.

## Assemble configuration

```sh
"$(tileserver/scripts/build.sh)" assemble \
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

Beside each `path`, assemble looks for `<path>.zst`, the [zstd form](tile-api.md#the-same-file-as-zstd). It refuses one that is not a single fitting frame or holds anything but that very file, and warns when there is none and the store has none either. The builders of the datasets write these files with `tooling/maps/dataset_zstd.py`, which takes about two minutes of processor time for all of them, most of it for the place names, and uses [python-zstandard](https://github.com/indygreg/python-zstandard) (BSD-3-Clause, with libzstd under the same licence). By hand:

```sh
# Beside files that are to be published
uv run --project tooling/maps --locked python tooling/maps/dataset_zstd.py beside path/to/file.geojson
# Into a store that is published already, for the current and the retained releases
uv run --project tooling/maps --locked python tooling/maps/dataset_zstd.py store "$BUSHLINE_DATA_DIR"
```

The second command holds the writer's lock and only adds files, each under its name once it is complete, synced and read back. It leaves everything else in the store as it is, so clients keep every address and cache, and it does nothing when no file is missing. If one that is there is damaged it says so and fails: remove that file and run it again.

The eight files of `2026.12-nz18` are 5,965,948 bytes as gzip and 3,892,611 as zstd. Plain level 19 gives 3,916,125 in a tenth of the time.

`bushline-tiles gc` lists objects, dataset objects (in zstd too) and media objects that no current or retained release references; `gc --delete` removes them. It refuses to run within 10 minutes of a `current.json` change so in-flight reads of the previous pointer can drain. The folders of releases that are neither current nor retained go too, so a release cannot be retained again after that.

Before publishing, cross-check a store with the app's own parsers: `BUSHLINE_RELEASE_STORE=<data dir> [BUSHLINE_RELEASE=<id>] ./gradlew :shared:jvmTest --tests '*ReleaseStoreTest'`. It verifies every layer JSON and cell index hash and size, parses them with the shared tile API rules, and checks every referenced object's size and SHA-256.

Splitting expands run-length entries into actual Hilbert IDs, partitions below/at `cellZoom`, and writes sorted PMTiles v3 directories with adaptive leaf fanout. Payload bytes are copied unchanged, including gzip MVT. Objects contain canonical raster `{}` metadata or vector `vector_layers`, header bounds computed from their own tiles, and no release-specific data. Therefore changing a release name or tiles in another cell does not change an unchanged cell's object hash. PMTiles files themselves need not match the input archive's layout or hash. Cells advertise their actual min/max stored zoom; no missing zoom is synthesized. Cells are sorted by x then y. Aerial at minzoom/cellZoom 12 has no overview.

Committed fixtures are `tileserver/fixtures/{osm,topo50,aerial}.json`. The script overrides only input paths. Default release ID is `2026.11-dev1`; override with `BUSHLINE_FIXTURE_RELEASE` for later builds. Additional CLI flags, including `--retain`, are forwarded.

## Fixture rights and fidelity

Attribution/licence/source facts were copied from the two source manifests and checked against Anchorage processing/validation records and the retained licence notices. This pipeline rearranges existing approved fixture bytes; it does not fetch hosted tiles or original imagery. No public OSM tile server is used.

- OSM: Protomaps v4.15.2 dated 2026-10-31, OSM replication timestamp retained, ODbL-1.0/Produced Work attribution and licence links, plus Natural Earth public-domain credit. The archive's vector-layer schema is retained.
- Topo50: BP25 GeoTif v1-05, LINZ CC BY 4.0 credit and modifications retained. Its HTTP modification date is explicitly **not** a survey date. Existing PNG bytes remain PNG; untested AVIF q75 conversion is outside assemble.
- Aerial: Tasman District Council licensor, Aerial Surveys producer, LINZ host/processor, CC BY 4.0, NZ capture dates 6 December 2024–27 March 2025. AVIF graded by zoom (q35 at z18, q50 z17, q65 z16, q80 z12–15), AOM speed 8, 8-bit 4:2:0 and lossless alpha settings remain recorded. Source resolution is 0.25 m; the original fixture explicitly records z18's 1.109× resampling and 0.2255 m output pixels. Assemble preserves that caveat and performs no additional upsampling. These are historic aerial photos, not current conditions.

The source manifests and provenance remain development inputs in the main checkout. Fixture layer descriptions retain partial-coverage and readiness caveats. This server does not provide a MapLibre style, glyphs, sprites, routing or elevation data and does not make an offline navigation-readiness claim.

## Tests and checks

```sh
PATH="$(tooling/blood.sh):$PATH"
cd tileserver
blood pkg fetch
blood check
blood lint
blood test
uv run --no-project scripts/process-test.py "$(scripts/build.sh)"
```

The tests make small stores and run real servers on loopback ports. They keep their files in `/var/tmp`, which has to be on a disk, as the tests also check what is answered from the page cache. They cover the publisher, the store's rules and damaged stores, conditions, ranges, HTTP/1.1 and HTTP/2, releases that change under a running server, and clients that do not read. The last command checks the program as a whole: that workers which die are replaced, that a log nobody reads harms nothing, and that all processes end together. CI runs all of this, builds the image and runs the smoke test.

With the fixture's archives at hand, compare every tile a server gives with the archive it came from:

```sh
export BUSHLINE_FIXTURE_ROOT=/path/to/main-checkout BUSHLINE_DATA_DIR=/path/to/empty-folder
./tileserver/scripts/fixture.sh
"$(tileserver/scripts/build.sh)" serve &
checker="$PWD/tileserver/scripts/check-tiles.py"
(cd "$BUSHLINE_FIXTURE_ROOT" && uv run --no-project "$checker" http://127.0.0.1:8088 tileserver/fixtures/{osm,topo50,aerial}.json)
```

These are 72 OSM, 183 PNG and 750 AVIF tiles; all 1,005 matched on 2026-12-29.

## Contract questions

1. TileJSON's `tileSize` for MVT has no source pixel dimensions (the source manifest says null). The fixture declares 512 as the renderer convention; raster sizes are factual 256/512. The contract requires one tile size but does not define vector semantics.
2. The API allows 204 tiles and also says all immutable responses have strong ETags. Empty tiles use SHA-256 of empty bytes as their validator; matching If-None-Match returns 304. Neither contract defines a distinct no-data validator.
3. `published` is passed through from the assembler's explicit argument. The contract supplies an RFC3339 example without a formal grammar or timestamp validation rule.
4. The contract has no empty-overview representation. When there are no stored tiles below `cellZoom`, overview is omitted; ordinary inputs with minzoom equal to cellZoom follow the explicit rule.
5. Cell `sourceIds` cannot be spatially inferred from the specified small layer config. All configured sources are conservatively listed; no false survey precision is invented.

## Known gaps and limits

- No nationwide assembly, reverse-proxy deployment, Android decode/projection test, device performance or battery test is claimed. The existing aerial fixture's resampling caveat is retained; nationwide source-resolution policy remains unchanged.
- PMTiles input internal compression supports none/gzip; Brotli/zstd archives must first be repackaged without changing tile payloads. Accepted tile formats/compression match the API (PNG/WebP/AVIF/MVT, gzip only for MVT). Deeply nested directories beyond four levels and oversized directories/metadata are rejected.
- `assemble` holds the directory of the archive it is splitting in memory, and copies tiles a piece at a time. Deduplication is of whole objects, not within an archive.
- The store is trusted, immutable, operator-managed storage. Metadata hashes are checked on load; object hashes are computed on publication. Serving checks object sizes and archive structure, not a full SHA-256 scan per read. Same-size on-disk payload corruption needs filesystem integrity monitoring or an external scrub. Do not mutate objects under their content-addressed names.
- One writer at a time, kept by a lock; a waiting `assemble` or `gc` says nothing while it waits. Sweeping is the manual `gc` command. Retention is an access policy, not disk reclamation.
- Except for the hashes of tiles, workers do not share what they know: a file made unreadable while the store is served is still served by a worker that has it open and is 503 from the others, and the limit on address pages being built is for each.
