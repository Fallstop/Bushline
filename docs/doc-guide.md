# DOC guide dataset

The clients now use the same guide for map picks, search, track details, nearby stops and matching alerts. Media requires a cached image or a connection. See [reference data measurements](field-performance.md#search-and-reference-data) for the client storage and rendering changes.

What DOC says about each hut, campsite and walk, joined to Bushline's DOC snapshot (`doc-national.md`): DOC's descriptions, key details, current alerts and the hero and gallery photos whose licence allows reuse, re-encoded as small AVIF files served by the tile server. It ships as a separate dataset, `doc-guide`, so the national tracks and huts stay small and unchanged. Its alerts are a file of their own in each release, and between releases a daily job keeps a live copy current outside releases (see Refresh).

## Sources

| Source | What it gives | Licence |
| --- | --- | --- |
| DOC API (`api.doc.govt.nz/v2`): `/huts`, `/campsites`, their `/{id}/detail` and `/alerts` | Category, bunks, facilities, access, landscape, activities, dogs, bookability, road-end distance, DOC's introduction, current alerts | The same facts DOC publishes under CC BY 4.0 on its website and open data. The API's own terms sit behind the developer portal login and were not read (see Open questions). |
| DOC API, tracks (`api.doc.govt.nz/v1`, since `/v2/tracks` is a 404): `/tracks`, `/tracks/{assetId}/detail`, `/tracks/alerts` | Each track's line (NZTM2000), distance, walking time and its category, track category, dogs, wheelchair and buggy access, mountain biking and kayaking times, place, regions, permitted activities, introduction, page link; current alerts | As above. |
| DOC website pages, via the permanent links (`/link/<guid>.aspx`) the API and ArcGIS layer give | Introduction, key details, accordion sections (getting there, what to expect, fees and bookings), hero and gallery photos with DOC's printed credit and licence | Text: CC BY 4.0 (DOC copyright page). Photos: per-photo label, below. |
| ArcGIS `DOC_Walking_Experiences` (item `e3f63067394a46238c92f9aed63ff78b`) | Walk points (DOC's pins), name, difficulty, completion time and page link | CC BY 4.0. The layer is marked deprecated; it is still the only open source that links walks to their pages. |

DOC's alerts API (`/v2/alerts`, 349 alerts on 2026-11-26) gives each alert's summary, HTML description, dates and regions but names no hut, campsite or track, so it cannot be attached to a feature and is not harvested. The per-kind `/alerts` lists above carry the same notices keyed by asset.

The API key is read from `DOC_API_KEY` or a file named by `DOC_API_KEY_FILE` and is never written to the harvest or the lock.

## Pipeline

All three steps run from the repository root with `uv run --project tooling/maps --locked python …`. Data lives under `BUSHLINE_DOC_GUIDE_DIR` (default `data/doc-guide/`); the national snapshot under `BUSHLINE_DOC_NATIONAL_DIR` (default `data/doc-national/`).

1. **Harvest**, `tooling/maps/doc_guide_fetch.py all --date D`. One paced pass: 1 s between API requests, 2 s between website requests, a plain `Bushline-DOC-guide/1.0` user agent. Every response goes gzipped into `raw/D/` and onto `manifest.jsonl` (URL, status, bytes, SHA-256, time), so a rerun resumes where it stopped. Dead links (400, 404, 410) are recorded, not retried. A 200 that carries an error document (ArcGIS reports overload that way) is retried and never recorded. A full pass is about 5,500 requests and three to four hours (the API answers in about 0.75 s, so a paced API request takes 1.75 s).
   - The steps run alone too: `api` (huts, campsites and tracks), `tracks`, `alerts` (the three alert lists), `walks` (ArcGIS), `pages`.
   - `seed --date D --from D0` starts `D` from an earlier harvest: hard links to its responses and its manifest records with their original times, except the alert lists, which `D` then fetches fresh. The 2026-11-26 snapshot is the 2026-11-24 harvest seeded this way plus the tracks API, the alert lists and the pages of tracks the earlier pass had no link to; its lock's `fetchStarted` says so.
2. **Photos**, `tooling/maps/doc_guide_photos.py --date D`. Fetches every reusable hero and gallery photo (same pacing and manifest) and writes two AVIF variants of each to `work/avif/<sha256>.avif`, listed in `work/D/photos.json` with the encoder versions. A photo whose source bytes another date's `photos.json` already encoded with the identical encoder is reused, not encoded again.
3. **Build**, `tooling/maps/doc_guide.py build --date D --doc-lock tooling/maps/lock/doc-<date>.json`. Parses the pages (cached by page hash and parser version), joins them to the national snapshot, writes `out/D/guide-{huts,campsites,walks,alerts}.geojson` with their zstd forms, copies exactly the linked AVIF objects to `out/D/media/`, writes `out/D/dataset.json` for `assemble --dataset`, and pins it all in `tooling/maps/lock/doc-guide-D.json`. Walks are joined in `doc_guide_tracks.py` and alerts built in `doc_guide_alerts.py`, which also runs the daily refresh. It refuses to run without encoded photos unless given `--no-photos`. `doc_guide.py check LOCK` verifies the harvest on disk against the lock and rebuilds the outputs byte for byte.

Tests: `uv run --project tooling/maps --locked python -m unittest discover -s tooling/maps -p "test_doc_guide*.py"`.

## Joining

The API's numeric `assetId` is the open data's `SortField`. Every hut and campsite with an API detail record joined to a feature in the 2026-11-03 national snapshot, so guide features carry the same `doc:<FlocID>` IDs and point geometry as the map's huts. A future unjoined asset would get `doc-asset:<assetId>` and its NZTM point reprojected.

Walks are keyed by their page GUID, `doc-walk:<guid>`; ArcGIS rows that share a page are kept once. A track's API `assetId` is a GUID that, without its dashes, is the walk's page GUID, so the join needs no name matching. A joined walk takes:

- **Geometry**: the API's `line`, reprojected from NZTM2000 to WGS84 the way unjoined huts are (6 decimals, about 0.1 m; repeated points and one-point parts dropped), as a `MultiLineString`. The detail record's line is used, else the list's. Only a walk with no API line keeps a `Point`: the ArcGIS pin, or the API's `x`/`y`.
- **Facts**: distance, walking time and its category, track category, dogs, wheelchair access, mountain biking, kayaking, place, regions and activities from the API. `difficulty` and `time` come from the API when it has them and from ArcGIS otherwise. Detail fields were seen as Python reprs while probing the API (`"['Easiest']"`, `"None"`); none were in the 2026-11-26 records, but such strings are read as the values they spell, and `"None"` or `"[]"` as no value. `wheelchairsAndBuggies` is a boolean; only `true` is kept.
- **Page details** stay whole, since clients built before the API facts read them. A newer client prefers the facts and skips a page line that says exactly what one says (the lock counts 4,674 such lines): the walking time, DOC's phrase for the track category (`Easy to intermediate walking track` for `Easy`, the mapping below; several categories print as one line, and an Easiest track open to wheelchairs prints `Wheelchair accessible short walk`), the dog line, a mountain biking time and `Grade N` lines that match the API's mountain biking category (DOC grades 1 to 6 are Easiest, Easy, Intermediate, Advanced, Expert, Extreme). A line that differs, such as `3.8 km loop` beside the API's `3.8 km`, says more and is worth showing.

API tracks with no ArcGIS row are walks too when they have a detail record and a name; their pages are harvested like the others. ArcGIS walks with no API track keep their ArcGIS point and facts.

## Text

Text is DOC's own wording, restructured but never rewritten: rich text becomes `[kind, text]` blocks (`h`, `p`, `li`; table rows join their cells with ` · `). Link-only lines such as "Open in Google Maps" and photo captions inside paragraphs are dropped. Page details that repeat API data (category, facilities, access, landscape, dogs) are dropped for huts and campsites; walks keep theirs (see Joining). Sections about fees, bookings or prices are flagged `volatile: true`; a client should send people to the page for anything it acts on.

## Photos

DOC prints a credit and licence on every hero banner (`<doc-image-caption>`) and gallery photo (`<doc-fancy-image>`, `Title Image: Credit | Licence`). DOC's copyright page says images labelled "DOC" are DOC's and CC BY 4.0, Creative Commons images follow their own licence, and © images need the owner's permission. The build republishes only:

- photos labelled **DOC** (recorded as CC BY 4.0, licensor DOC), and
- **CC BY**, **CC BY-SA**, **CC0** and **public domain mark** photos, including national ports such as CC BY 3.0 NZ (recorded as `CC-BY-3.0-NZ` with the port's URL).

Non-commercial (NC), no-derivatives (ND), © and unlabelled photos are counted in the lock and left out. Re-encoding is an adaptation, so ND is out even for non-commercial use, and NC would bind every downstream use of the dataset. DOC's small uncredited thumbnails are not used: at least one is a crop of a CC BY-NC photo, so a thumbnail's licence cannot be assumed.

Each published photo keeps its title, alt text, credit (and credit link), licence, licence URL and source page, a ready-made one-line `attribution` (below), and its variants:

| Variant | Widest edge | AVIF quality | Median | Largest | All 910 photos |
| --- | --- | --- | --- | --- | --- |
| `thumb` | 320 px | 45 | 8 KB | 18 KB | 7.5 MB |
| `full` | 1,200 px | 30 | 40 KB | 118 KB | 40.1 MB |

The 910 source JPEGs (nearly all 1,200 px) total 176 MB; both variants together are 47.6 MB, 27% of that. Encoder: Pillow 12 with libavif 1.3 and aom 3.12, speed 4, 4:2:0, full range, aom's still-image tuning (`tune=iq`). Settings were chosen by eye at 1:1 on 40 harvested photos spread across the size range. Still-image tuning at quality 30 looks like plain quality 40 on water, railings and bush at 60% of the bytes; quality 25 starts to smooth water. A first pass at plain quality 40, tuned on a single hut photo, came to 77 MB. Nothing is upsampled, EXIF orientation is applied, and EXIF and GPS metadata are dropped.

## Showing credits

The licences ask for attribution "in any reasonable manner based on the medium" (CC BY 4.0 §3(a)(2)), and a link to a page that holds the details counts. So the notices can stay out of the way:

- **On a photo:** at most one short line in small type over its corner, from `attribution`: "Jo Bloggs / DOC · CC BY 4.0". It can fade in with the photo or hide behind an ⓘ; it never needs a banner, a dialog or a caption block.
- **Behind a tap** on that line: the full credit (title, author with `creditUrl`, licence linked to `licenceUrl`, "From doc.govt.nz" linked to `source`).
- **Thumbnails** in lists and carousels need no line of their own; the credit is one tap away on the full photo.
- **Once, on a sources or about screen:** the dataset's `attribution`, which covers DOC's text and says the photos were resized and re-encoded (the change notice CC BY and BY-SA ask for), plus the snapshot date.
- **Text:** no per-paragraph credit. A hut's sheet should end with a link to its DOC page (`url`) anyway, for bookings and the latest news, and that link names the source.

This is our reading of the licences, not legal advice. It keeps every required element one tap from where the work is shown.

## Schema

Every file is a GeoJSON `FeatureCollection`, sorted by feature ID, written canonically (sorted keys, no whitespace). Empty values are omitted.

- **`huts`, `campsites`**: `kind`, `assetId`, `name`, `place`, `region`, `status`, `category`, `bookable`, `bunks` (huts), `poweredSites`/`unpoweredSites` (campsites), `roadEnd`, `facilities`, `access`, `landscape`, `activities`, `dogs`, `intro`, `url`, `details` (`[{label, lines}]`), `sections` (`[{title, blocks, volatile?}]`), `photos`, `body`.
- **`walks`**: `kind`, `assetId`, `name`, `regions`, `place`, `difficulty`, `time`, `distance`, `durationCategory`, `activities`, `dogs`, `wheelchairs`, `mtb`, `kayakingTime`, `marker`, `intro`, `url`, `details`, `sections`, `photos`, `body`. Added on 2026-11-26 (below); the 2026-11-24 file had the first and last five of these plus `difficulty` and `time`.
- **`alerts`**: one feature per hut, campsite or walk with current alerts, same ID as in its own file, `geometry: null`, `properties {kind, name, alerts: [{date, heading, blocks, links?}]}`. `links` (added 2026-11-26) are the links in DOC's alert text to `*.govt.nz` sites (DOC, NZTA, MPI, councils) or ArcGIS, as `[{text, url}]`: distribution maps, PDFs, pesticide summaries. DOC's relative and older `http` links become `https`; links within the page and to other sites are left out, and the link text always stays in `blocks`. An alert with neither heading nor text is skipped. This file is the offline baseline; the live copy (see Refresh) replaces it wholesale when it is newer.

Walk fields added on 2026-11-26 (all optional, omitted when DOC gives nothing):

| Field | Type | Example | Notes |
| --- | --- | --- | --- |
| geometry | `MultiLineString` or `Point` | | Was always a `Point`. A line whenever the tracks API has one. |
| `assetId` | string | `adf7cf3e-41c1-41ad-8508-5286db4889be` | DOC's track ID, with dashes. Absent for ArcGIS-only walks. |
| `regions` | string[] | `["West Coast"]` | Huts and campsites have a single `region` string; a track can cross regions. |
| `place` | string | `Lewis Pass Scenic Reserve` | As for huts. Several places are joined with `, `. |
| `difficulty` | string | `Easiest`, `Advanced, Expert` | Unchanged form. DOC's phrases: Easiest `Easy short walk`, Easy `Easy to intermediate walking track`, Intermediate `Intermediate tramping track`, Advanced `Advanced tramping track`, Expert `Expert route`. |
| `time` | string | `1 hr 30 min one way` | DOC's walking time. Now from the API when it has one. |
| `distance` | string | `800 m` | DOC's wording; not always a single number (`5 km \| 17 km`, `4 - 5 km`). |
| `durationCategory` | string[] | `["Over 4 hours", "Overnight"]` | DOC's walking time filter buckets. |
| `activities` | string[] | `["Mountain biking", "Walking and tramping"]` | As for huts. |
| `dogs` | string | `Dogs on a leash only.` | As for huts. |
| `wheelchairs` | string | | DOC's wheelchair and buggy access note. |
| `mtb` | object | `{"time": "1 hr", "durationCategory": ["Under 4 hours"], "difficulty": "Advanced"}` | Present only for tracks open to mountain bikes. `difficulty` words map to DOC's grades 1 to 6 as above. |
| `kayakingTime` | string | | |
| `marker` | `[lon, lat]` | `[172.40, -42.39]` | Where DOC pins the walk (the ArcGIS point, else the API's `x`/`y`), for a label or a pin at low zoom. Present on every walk. |

The descriptor's `doc-alerts` source carries `acquiredAt`, when the release's alert lists were fetched (UTC). Features carry no time of their own: a hut without alerts has nothing to carry it on.
- **`photos[]`**: `title`, `alt`, `credit`, `creditUrl`, `licensor`, `licence`, `licenceUrl`, `attribution`, `source`, `variants: [{name, w, h, bytes, url}]`, where `url` is `/v1/o/<sha256>.avif` on the tile server (see "Dataset media" in `tile-api.md`).

## Measurements

`tooling/maps/lock/doc-guide-2026-11-26.json` pins the current snapshot: the 2026-11-24 harvest (08:03Z to 11:24Z) seeded into 2026-11-26, plus 2026-11-26's tracks pass (06:14Z to 07:05Z): the track list and 1,440 track details (all 200), the three alert lists, 117 pages of tracks the ArcGIS layer has no row for, and 46 new photos (one is not an image and is skipped). In all: 2,677 API responses (14 answered 400 "invalid hut id", 18 answered 404), 2,695 pages (2 dead links), 5 ArcGIS responses and 956 photos (2 gone upstream). The tracks pass took 51 minutes. `doc_guide.py check` rebuilds the outputs byte for byte.

| File | Features | With photos | GeoJSON | Gzipped |
| --- | --- | --- | --- | --- |
| huts | 923 of 943 listed | 142 | 2.3 MB | 332 KB |
| campsites | 308 of 320 listed | 36 | 1.0 MB | 163 KB |
| walks | 1,466 | 214 | 8.6 MB | 2.6 MB |
| alerts | 584 (216 huts, 69 campsites, 299 walks) | | 519 KB | 80 KB |

Gzipped sizes are `gzip -9`, the level `assemble` uses. Walks: 1,323 ArcGIS walks joined a track, 117 tracks have no ArcGIS row and became walks, 26 ArcGIS walks have no track and keep their point. All 1,440 tracks have a line (121,217 points; 506 have more than one part), which is most of the growth from 4.9 MB. Of the joined walks' page detail lines, 4,674 say what an API fact says and 1,299 do not (mostly distances with words added, `3.8 km loop`, and seasonal restrictions); all are kept. Three walks have DOC's pin more than 2 km from their line (South Ohau Hut via Waiopehu and Dora Ridge, Te Rereatukahia Hut Track, Silverpeaks Circuit Track); the lock lists them, and they look like DOC's data. No detail record carried a Python-repr string this time; `wheelchairsAndBuggies` is `true` on 56 tracks and `null` on the rest.

Alerts: DOC listed 220 huts, 72 campsites and 306 tracks with alerts; 4 huts, 3 campsites and 7 tracks are not in the guide (no detail record or no track) and are left out. 263 of the 691 alerts carry `links` (525 in all: 413 to doc.govt.nz, 105 to ArcGIS, 7 to other government sites).

Photo labels across all pages: 2,028 photos, 968 reusable (DOC 799, CC BY 133, CC BY-SA 35, CC0 1), 408 NC or ND, 619 ©, 33 unlabelled. 965 are published. Media: 1,898 AVIF objects, 50.0 MB.

The 2026-11-24 snapshot (`doc-guide-2026-11-24.json`) had 1,349 walks as ArcGIS points (4.9 MB, 1.4 MB gzipped), 287 alert features for huts and campsites only, and 1,808 media objects.

**Proof of live alerts on a scratch store** (2026-11-26; loopback ports, the live server and store untouched). `fixture.sh` assembled `2026.11-nz16` with `doc`, `places` and the 2026-11-26 `doc-guide`, and this branch's `bushline-tiles serve` served it:

1. Before any refresh, `/v1/live/doc-alerts.json` answered `404` with `no-store`.
2. `doc-guide-refresh.sh` against DOC (3 requests, 8 s) wrote 584 features, 520 KB, mode 0644. The route answered `200` with `no-cache`, `Vary: accept-encoding` and an ETag equal to the SHA-256 of the body; `If-None-Match` gave `304`; with `Accept-Encoding: gzip` it sent 80 KB with its own ETag, which also gave `304`, and the gzip decoded to the same bytes.
3. A second run: `unchanged`. The file was replaced by rename (new inode) and differed from the first only in `checkedAt`.
4. A run against a stub DOC on loopback whose track list was `[]`: refused ("DOC's tracks alert list is empty, but 299 walks had alerts"; "285 features with alerts, down from 584"), exit 1, the file's bytes unchanged and still served.
5. A file that is not JSON, one naming another dataset and one of 4 MiB + 1 byte each answered `503`; putting the good file back answered `200`.
6. The script ran as a transient systemd user unit with the shipped sandboxing (`ProtectSystem=strict`, `ProtectHome=read-only`, `ReadWritePaths`, `NoNewPrivileges`, `UMask=0077`, the key as a `LoadCredential`): `unchanged`, exit 0, the file still 0644. `PrivateTmp` was left out of that trial only because the scratch directories were under `/tmp`.

**Proof of dataset media on a scratch store** (2026-11-24, loopback, the live server and store untouched): `fixture.sh` assembled `2026.11-guide1` with both `doc` and `doc-guide` in 15 s. Over HTTP the descriptor listed 1,808 media objects; a hut photo returned `200 image/avif` with a strong ETag and immutable caching, a range request `206`, an unknown hash `404`, and all 1,808 objects came back with matching SHA-256s.

## Refresh

DOC's alerts change most days, and a release is the wrong unit for them: each would change every tile URL and empty every client's tile cache. So releases carry alerts as of their build, and a daily job keeps a live copy outside releases, which the tile server serves at `/v1/live/doc-alerts.json` ([tile-api.md](tile-api.md#live-data)). The job never publishes a release, runs no cargo and touches no raster.

`tooling/maps/doc-guide-refresh.sh` runs `doc_guide_alerts.py refresh`, which:

1. Reads the store's current release and its `doc-guide` descriptor (checked against the pointer record). The descriptor's `snapshotDate` names the build it came from, `out/<date>/`; that build's huts, campsites and walks must be the files the release serves (content hashes), so every alert joins to an ID clients hold.
2. Fetches only DOC's three alert lists (3 API requests) into `refresh/<stamp>/raw/` and checks each is a list of `{assetId, alerts: [...]}` with the right kind of asset ID.
3. Refuses, unless given `--force`, when the joined features of any kind would fall below 60% of what clients hold for that kind (the live file, else the release's), or all kinds together below 60% of the total. A kind or total is checked only when it had at least 10, since a few alerts may all lift at once; an emptied list is the extreme case of the same rule. A transient empty or partial answer from DOC would otherwise tell people a closed track has no alerts.
4. Writes `refresh/<stamp>/lock.json`, then `<store>/live/doc-alerts.json`: `schemaVersion`, `dataset`, `checkedAt` (when this check finished), `fetchedAt` (per list, kept from the check that first saw these features), `base` (the build's date), `attribution` and the features, exactly the release `alerts` shape. It writes a temporary file, fsyncs, renames it over the old one and fsyncs the directory; the file is 0644 and `live/` 0755 whatever the umask, since the server container runs as another user. A run that finds nothing new still rewrites the file, changing only `checkedAt`.
5. Marks the replacement in `refresh/.wrote`, records `refresh/last-check.json`, and deletes run directories older than 45 days. The lock gives the outcome (`changed`, `unchanged` or `forced`), hashes, counts and any refusal reasons.

Any failure before the rename (DOC unreachable, a refused list, a build that does not match the release, `SIGTERM` from systemd) leaves the live file as it was; a failure after it says so in the log, from the marker; the script logs and exits non-zero, and the unit's `OnFailure=` starts `bushline-notify@`, which logs at error priority and shows a desktop notification when a session is there to show it. **Freshness for clients is `checkedAt`** (tile-api.md gives the 3-day and 14-day rules); a client with no live copy falls back to the release's alerts and the descriptor's `doc-alerts` `acquiredAt`.

Tests: `test_doc_guide_refresh.py` covers the refresh in Python (changed, unchanged, an emptied kind refused and forced, a small kind allowed to empty, one kind's partial outage, a total-only drop, malformed rows, links, the API origin rule) and runs the shell script against a stub DOC on loopback (an atomic replace with no temp file left, a malformed list refused, a second run while one holds the lock, a failure after the rename reported as such, `SIGTERM` mid-fetch exiting 143 with the file untouched, and a key in the unit's environment refused).

### The pinned checkout

The unit runs from a checkout used for nothing else and pinned to `main`, never the shared main checkout, which other sessions switch and stage in. It runs `uv run --offline --no-sync`, so the checkout's environment is synced once when it is created or moved:

```sh
git -C <main checkout> fetch origin
git -C <main checkout> worktree add --detach ~/.local/share/bushline/deploy/main origin/main
uv sync --locked --project ~/.local/share/bushline/deploy/main/tooling/maps
# to move it to a newer main later:
git -C ~/.local/share/bushline/deploy/main fetch origin && git -C ~/.local/share/bushline/deploy/main checkout --detach origin/main
uv sync --locked --project ~/.local/share/bushline/deploy/main/tooling/maps
```

### Install (systemd user units)

The repo copies are `tooling/maps/systemd/`: `bushline-doc-guide-refresh.service` (`@REPO@` is the pinned checkout), `.timer` (05:00 Pacific/Auckland, up to 45 min random delay, `Persistent=true`) and `bushline-notify@.service`. The service sets `BUSHLINE_UNIT=1`, takes the key only as a credential (`LoadCredential=doc-api-key:~/.config/bushline/doc-api-key`; the script refuses to run if `DOC_API_KEY` is in its environment), and runs with `NoNewPrivileges`, `UMask=0077`, `PrivateTmp`, `ProtectSystem=strict` and `ProtectHome=read-only`, able to write only `<store>/live` and the guide's `refresh/` (`ReadWritePaths`, which assume the default paths); harvests and builds stay read-only to it. Both directories must exist before the unit starts: `mkdir -p` them, and `chmod 755` the store's `live/` so the server can read it. `BUSHLINE_DOC_API_ORIGIN`, which the tests use for a stub, is accepted only as `https` or loopback `http`, so the key never goes out in clear text. It reads `~/.config/bushline/doc-guide-refresh.env`:

```sh
BUSHLINE_DOC_GUIDE_DIR=…/sources/doc-guide   # harvest, builds and refresh runs
BUSHLINE_DATA_DIR=…/tiles                   # the store whose live/ the server reads
```

### A new full build

Publish it as a release (below). The next refresh reads the new release's `snapshotDate` and joins to that build; until then the live file still names the old `base`, and IDs that are new in the build simply have no live alerts for a day. A weekly `doc` national snapshot would slot in the same way, as a release publish by hand or by its own job; the alerts refresh needs nothing from it.

## Publish recipe

For the data steward, the single writer of the live store, from a checkout of `main` that includes this work.

1. **Deploy the server first.** A server built before dataset media ignores the descriptor's `media` key and 404s every photo.
2. **Build the outputs** (steps 1 to 3 above, or copy the whole data directory, harvest and `work/` included, and run `doc_guide.py check tooling/maps/lock/doc-guide-<date>.json`). `out/<date>/dataset.json` is the assemble config.
3. **Publish** as usual, with all three datasets (one left out drops out of the release):

   ```sh
   tooling/coverage/run.sh publish <release> --retain <previous> \
     --dataset "$PWD/data/doc-national/out/2026-11-03/dataset.json" \
     --dataset "$PWD/data/gazetteer/out/2026-11-04/dataset.json" \
     --dataset "$BUSHLINE_DOC_GUIDE_DIR/out/<date>/dataset.json"
   ```

4. **Verify** over HTTP: the descriptor at `/v1/r/<release>/datasets/doc-guide.json` names `media.objects`, and a photo URL from `guide-huts.geojson` returns `200 image/avif` with the strong ETag.

Current apps fetch every dataset descriptor but install only `doc`, so publishing `doc-guide` costs them one small descriptor request until a build shows it.

## Open questions

- **DOC API terms.** The developer portal's terms of use need a login and were not read, for the huts and campsites API nor for the tracks and alerts APIs the key was subscribed to on 2026-11-26. Everything taken from the API is also on DOC's CC BY 4.0 website or open data, but the terms should be read before a public release, and before a daily job calls the API.
- **Thumbnails and © photos.** Asking DOC whether its uncredited thumbnails, or its © photos, may be reused would roughly double the photo count.
- **Status and the rest.** The daily refresh covers alerts only. Hut status, track details and pages change too; a weekly or monthly full harvest (seeded, so only changed parts cost much) is not scheduled yet.
- **Server handle cache.** Photos share the tile server's 64-entry file-handle cache (`store::FILES`) with dataset objects. If photo traffic churns it, raising the limit is safe.
- **Device cost.** Walks are 8.6 MB of GeoJSON (2.6 MB gzipped) before photos, most of it track lines at 6 decimals; 5 decimals (about 1 m) would save some if it matters. Whether clients download the guide whole, per region or per feature is a UI decision.
