# DOC guide dataset

What DOC says about each hut, campsite and walk, joined to Bushline's DOC snapshot (`doc-national.md`): DOC's descriptions, key details, current alerts and the gallery photos whose licence allows reuse, re-encoded as small AVIF files served by the tile server. It ships as a separate dataset, `doc-guide`, so the national tracks and huts stay small and unchanged. Its alerts are a file of their own that a daily job refreshes (see Refresh).

## Sources

| Source | What it gives | Licence |
| --- | --- | --- |
| DOC API (`api.doc.govt.nz/v2`): `/huts`, `/campsites`, their `/{id}/detail` and `/alerts` | Category, bunks, facilities, access, landscape, activities, dogs, bookability, road-end distance, DOC's introduction, current alerts | The same facts DOC publishes under CC BY 4.0 on its website and open data. The API's own terms sit behind the developer portal login and were not read (see Open questions). |
| DOC API, tracks (`api.doc.govt.nz/v1`, since `/v2/tracks` is a 404): `/tracks`, `/tracks/{assetId}/detail`, `/tracks/alerts` | Each track's line (NZTM2000), distance, walking time and its category, track category, dogs, wheelchair and buggy access, mountain biking and kayaking times, place, regions, permitted activities, introduction, page link; current alerts | As above. |
| DOC website pages, via the permanent links (`/link/<guid>.aspx`) the API and ArcGIS layer give | Introduction, key details, accordion sections (getting there, what to expect, fees and bookings), gallery photos with DOC's printed credit and licence | Text: CC BY 4.0 (DOC copyright page). Photos: per-photo label, below. |
| ArcGIS `DOC_Walking_Experiences` (item `e3f63067394a46238c92f9aed63ff78b`) | Walk points (DOC's pins), name, difficulty, completion time and page link | CC BY 4.0. The layer is marked deprecated; it is still the only open source that links walks to their pages. |

DOC's alerts API (`/v2/alerts`, 349 alerts on 2026-11-26) gives each alert's summary, HTML description, dates and regions but names no hut, campsite or track, so it cannot be attached to a feature and is not harvested. The per-kind `/alerts` lists above carry the same notices keyed by asset.

The API key is read from `DOC_API_KEY` or a file named by `DOC_API_KEY_FILE` and is never written to the harvest or the lock.

## Pipeline

All three steps run from the repository root with `uv run --project tooling/maps --locked python …`. Data lives under `BUSHLINE_DOC_GUIDE_DIR` (default `data/doc-guide/`); the national snapshot under `BUSHLINE_DOC_NATIONAL_DIR` (default `data/doc-national/`).

1. **Harvest**, `tooling/maps/doc_guide_fetch.py all --date D`. One paced pass: 1 s between API requests, 2 s between website requests, a plain `Bushline-DOC-guide/1.0` user agent. Every response goes gzipped into `raw/D/` and onto `manifest.jsonl` (URL, status, bytes, SHA-256, time), so a rerun resumes where it stopped. Dead links (400, 404, 410) are recorded, not retried. A 200 that carries an error document (ArcGIS reports overload that way) is retried and never recorded. A full pass is about 5,500 requests and three to four hours (the API answers in about 0.75 s, so a paced API request takes 1.75 s).
   - The steps run alone too: `api` (huts, campsites and tracks), `tracks`, `alerts` (the three alert lists), `walks` (ArcGIS), `pages`.
   - `seed --date D --from D0` starts `D` from an earlier harvest: hard links to its responses and its manifest records with their original times, except the alert lists, which `D` then fetches fresh. The 2026-11-26 snapshot is the 2026-11-24 harvest seeded this way plus the tracks API, the alert lists and the pages of tracks the earlier pass had no link to; its lock's `fetchStarted` says so.
2. **Photos**, `tooling/maps/doc_guide_photos.py --date D`. Fetches every reusable gallery photo (same pacing and manifest) and writes two AVIF variants of each to `work/avif/<sha256>.avif`, listed in `work/D/photos.json` with the encoder versions. A photo whose source bytes another date's `photos.json` already encoded with the identical encoder is reused, not encoded again.
3. **Build**, `tooling/maps/doc_guide.py build --date D --doc-lock tooling/maps/lock/doc-<date>.json`. Parses the pages (cached by page hash and parser version), joins them to the national snapshot, writes `out/D/guide-{huts,campsites,walks,alerts}.geojson`, copies exactly the linked AVIF objects to `out/D/media/`, writes `out/D/dataset.json` for `assemble --dataset`, and pins it all in `tooling/maps/lock/doc-guide-D.json`. Walks are joined in `doc_guide_tracks.py` and alerts built in `doc_guide_alerts.py`, which also runs the daily refresh. It refuses to run without encoded photos unless given `--no-photos`. `doc_guide.py check LOCK` verifies the harvest on disk against the lock and rebuilds the outputs byte for byte.

Tests: `uv run --project tooling/maps --locked python -m unittest discover -s tooling/maps -p "test_doc_guide.py"`.

## Joining

The API's numeric `assetId` is the open data's `SortField`. Every hut and campsite with an API detail record joined to a feature in the 2026-11-03 national snapshot, so guide features carry the same `doc:<FlocID>` IDs and point geometry as the map's huts. A future unjoined asset would get `doc-asset:<assetId>` and its NZTM point reprojected.

Walks are keyed by their page GUID, `doc-walk:<guid>`; ArcGIS rows that share a page are kept once. A track's API `assetId` is a GUID that, without its dashes, is the walk's page GUID, so the join needs no name matching. A joined walk takes:

- **Geometry**: the API's `line`, reprojected from NZTM2000 to WGS84 the way unjoined huts are (6 decimals, about 0.1 m; repeated points and one-point parts dropped), as a `MultiLineString`. The detail record's line is used, else the list's. Only a walk with no API line keeps a `Point`: the ArcGIS pin, or the API's `x`/`y`.
- **Facts**: distance, walking time and its category, track category, dogs, wheelchair access, mountain biking, kayaking, place, regions and activities from the API. `difficulty` and `time` come from the API when it has them and from ArcGIS otherwise. Detail fields were seen as Python reprs while probing the API (`"['Easiest']"`, `"None"`); none were in the 2026-11-26 records, but such strings are read as the values they spell, and `"None"` or `"[]"` as no value. `wheelchairsAndBuggies` is a boolean; only `true` is kept.
- **Page details**: a page line that says exactly what an API fact says is dropped: the walking time, DOC's phrase for the track category (`Easy to intermediate walking track` for `Easy`, the mapping below; several categories print as one line, and an Easiest track open to wheelchairs prints `Wheelchair accessible short walk`), the dog line, a mountain biking time and `Grade N` lines that match the API's mountain biking category (DOC grades 1 to 6 are Easiest, Easy, Intermediate, Advanced, Expert, Extreme). Lines that differ stay, such as `3.8 km loop` beside the API's `3.8 km`.

API tracks with no ArcGIS row are walks too when they have a detail record and a name; their pages are harvested like the others. ArcGIS walks with no API track keep their ArcGIS point and facts.

## Text

Text is DOC's own wording, restructured but never rewritten: rich text becomes `[kind, text]` blocks (`h`, `p`, `li`; table rows join their cells with ` · `). Link-only lines such as "Open in Google Maps" and photo captions inside paragraphs are dropped. Page details that repeat API data (category, facilities, access, landscape, dogs) are dropped for huts and campsites, and for walks the lines that repeat an API fact word for word (see Joining). Sections about fees, bookings or prices are flagged `volatile: true`; a client should send people to the page for anything it acts on.

## Photos

DOC prints a credit and licence on every gallery photo (`Title Image: Credit | Licence`). DOC's copyright page says images labelled "DOC" are DOC's and CC BY 4.0, Creative Commons images follow their own licence, and © images need the owner's permission. The build republishes only:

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
- **`alerts`**: one feature per hut, campsite or walk with current alerts, same ID as in its own file, `geometry: null`, `properties {kind, name, fetchedAt, alerts: [{date, heading, blocks}]}`. Alerts change daily, so they are a separate file a client can refresh without the rest, and the daily refresh changes only this file's hash.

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

`fetchedAt` on an alert feature is when DOC's alert list for that kind was fetched (UTC, `YYYY-MM-DDTHH:MM:SSZ`). The descriptor's `doc-alerts` source carries the newest of them as `acquiredAt`. How a client should read it is under Refresh.
- **`photos[]`**: `title`, `alt`, `credit`, `creditUrl`, `licensor`, `licence`, `licenceUrl`, `attribution`, `source`, `variants: [{name, w, h, bytes, url}]`, where `url` is `/v1/o/<sha256>.avif` on the tile server (see "Dataset media" in `tile-api.md`).

## Measurements

`tooling/maps/lock/doc-guide-2026-11-26.json` pins the current snapshot: the 2026-11-24 harvest (08:03Z to 11:24Z) seeded into 2026-11-26, plus 2026-11-26's tracks pass (06:14Z to 07:05Z): the track list and 1,440 track details (all 200), the three alert lists, 117 pages of tracks the ArcGIS layer has no row for, and 46 new photos (one is not an image and is skipped). In all: 2,677 API responses (14 answered 400 "invalid hut id", 18 answered 404), 2,695 pages (2 dead links), 5 ArcGIS responses and 956 photos (2 gone upstream). The tracks pass took 51 minutes. `doc_guide.py check` rebuilds the outputs byte for byte.

| File | Features | With photos | GeoJSON | Gzipped |
| --- | --- | --- | --- | --- |
| huts | 923 of 943 listed | 142 | 2.3 MB | 332 KB |
| campsites | 308 of 320 listed | 36 | 1.0 MB | 163 KB |
| walks | 1,466 | 214 | 8.4 MB | 2.6 MB |
| alerts | 584 (216 huts, 69 campsites, 299 walks) | | 466 KB | 74 KB |

Gzipped sizes are `gzip -9`, the level `assemble` uses. Walks: 1,323 ArcGIS walks joined a track, 117 tracks have no ArcGIS row and became walks, 26 ArcGIS walks have no track and keep their point. All 1,440 tracks have a line (121,217 points; 506 have more than one part), which is most of the growth from 4.9 MB. 4,674 page detail lines repeated an API fact and were dropped; 927 that differ were kept, mostly distances with words added (`3.8 km loop`). No detail record carried a Python-repr string this time; `wheelchairsAndBuggies` is `true` on 56 tracks and `null` on the rest.

Alerts: DOC listed 220 huts, 72 campsites and 306 tracks with alerts; 4 huts, 3 campsites and 7 tracks are not in the guide (no detail record or no track) and are left out.

Photo labels across all pages: 2,028 photos, 968 reusable (DOC 799, CC BY 133, CC BY-SA 35, CC0 1), 408 NC or ND, 619 ©, 33 unlabelled. 965 are published. Media: 1,898 AVIF objects, 50.0 MB.

The 2026-11-24 snapshot (`doc-guide-2026-11-24.json`) had 1,349 walks as ArcGIS points (4.9 MB, 1.4 MB gzipped), 287 alert features for huts and campsites only, and 1,808 media objects.

**Proof of the refresh on a scratch store** (2026-11-26, loopback port, the live server and store untouched; `fixture.sh` standing in for `run.sh publish` through `BUSHLINE_PUBLISH_CMD`): `fixture.sh` assembled `2026.11-nz16` with `doc`, `places` and the 2026-11-26 `doc-guide`, and a `bushline-tiles serve` on loopback served it. Then `doc-guide-refresh.sh`:

1. Plain run: `unchanged`, exit 0, nothing published (the build's alerts were 10 minutes old).
2. `--force` with a check origin that refuses connections: assembled `2026.11-nz17`, the HTTP check failed, `nz16` was put back as current, exit 1.
3. `--force` with the right origin: published `2026.11-nz18` retaining `nz16`, the check passed and `published` moved. Over HTTP the `doc` and `places` descriptors were byte-identical to `nz16`'s; in `doc-guide` only the alerts object changed (huts, campsites and walks kept their hashes), the `doc-alerts` source carried the new `acquiredAt`, and a walk photo returned `200 image/avif`.
4. Plain run against `nz18`: `unchanged`, exit 0.

Each refresh run took about 8 seconds before the publish.

**Proof of dataset media on a scratch store** (2026-11-24, loopback, the live server and store untouched): `fixture.sh` assembled `2026.11-guide1` with both `doc` and `doc-guide` in 15 s. Over HTTP the descriptor listed 1,808 media objects; a hut photo returned `200 image/avif` with a strong ETag and immutable caching, a range request `206`, an unknown hash `404`, and all 1,808 objects came back with matching SHA-256s.

## Refresh

`tooling/maps/doc-guide-refresh.sh`, run daily by a systemd user timer, keeps alerts current without a new harvest:

1. `doc_guide_alerts.py refresh` reads the live release from the store (`current.json`, the `doc-guide` descriptor and its alerts object, each checked against its hash). The descriptor's `snapshotDate` names the full build it was made from, `out/<date>/`. It refuses to go on if that build's huts, campsites or walks, or the `doc` and `places` dataset configs the publish will pass, differ from what the live release serves, so a refresh never republishes older data than is live.
2. It fetches only the three alert lists (3 API requests, no pages, no photos) into `refresh/<stamp>/raw/`, joins them to the build's features, and compares the result with the live alerts with every `fetchedAt` left out.
3. **Unchanged**: it writes `refresh/<stamp>/lock.json` (outcome `unchanged`) and `refresh/last-check.json`, prints `unchanged <release>`, and the script exits 0 without publishing.
4. **Changed**: it writes `refresh/<stamp>/guide-alerts.geojson`, a `dataset.json` that is the build's with only the alerts file and the `doc-alerts` source replaced, and the lock. The script then publishes `<YYYY.MM>-nz<N+1>` (the month is the current NZ month) with `tooling/coverage/run.sh publish … --retain <live> --dataset doc --dataset places --dataset doc-guide`, checks over HTTP that the new release is current, that its `doc-guide` descriptor matches its pointer record and names exactly this refresh's files, and that the served alerts object's gzip and content hashes are right. Then it points `published` at the refresh directory.
5. **Failure**: anything that fails before the publish leaves the store untouched. If the publish or the HTTP check fails after `current.json` changed, the saved previous pointer is put back (under the store's writer lock, and only while the new release is still current). The script logs to the journal and exits non-zero; the unit's `OnFailure=` starts `bushline-notify@`, which logs at error priority and shows a desktop notification when `notify-send` exists.

**Telling age without a daily publish.** `fetchedAt` is the time of the fetch that produced the published alerts. On a day with nothing new nothing is published, so the served `fetchedAt` stays at the last change and understates freshness rather than overstating it. To keep that bounded, an unchanged refresh republishes anyway (outcome `stale`) when the live `doc-alerts` `acquiredAt` is older than 7 days (`--max-age-days`). The contract for clients is therefore: while the pipeline runs, published alerts are at most a day behind DOC and `fetchedAt` is at most about 8 days old; an older `fetchedAt` means the refresh has stopped, and a client should say the alerts may be out of date and link to DOC. The last check itself (`refresh/last-check.json`, `lock.json` per run) stays on the server's disk for operators; the store has no mutable file to put it in, and adding one would be server work.

`--force` (via `BUSHLINE_REFRESH_ARGS=--force`) publishes even when nothing changed. Each run's directory is a few hundred KB; old ones can be deleted by hand, except the target of `published`.

### Install (systemd user units)

The repo copies are `tooling/maps/systemd/`: `bushline-doc-guide-refresh.service` (`@REPO@` is the checkout to run from), `.timer` (05:00 Pacific/Auckland, up to 45 min random delay, `Persistent=true`) and `bushline-notify@.service`. The service reads `~/.config/bushline/doc-guide-refresh.env`:

```sh
BUSHLINE_DOC_GUIDE_DIR=…/sources/doc-guide       # harvest, builds and refresh runs
BUSHLINE_DATA_DIR=…/tiles                       # the live store
BUSHLINE_VERIFY_ORIGIN=http://127.0.0.1:8088    # the server that serves that store
BUSHLINE_DOC_DATASET=…/data/doc-national/out/<date>/dataset.json
BUSHLINE_PLACES_DATASET=…/data/gazetteer/out/<date>/dataset.json
DOC_API_KEY_FILE=…                              # a file holding only the key, mode 600
```

Every publish passes all three datasets or one drops out of the release, so a manual publish should also take doc-guide from `$BUSHLINE_DOC_GUIDE_DIR/published/dataset.json`, which is always what was last published.

### Weekly national snapshot (not built)

A weekly `doc` refresh would run `doc_national.py` into a new dated directory, rebuild, and change `BUSHLINE_DOC_DATASET` only once the build passes its checks. It can reuse this script's publish, check and restore steps unchanged: a `doc` refresh is a run where the `doc` config differs from live on purpose, so it would pass the new config to the publish and skip the `--expect` comparison for `doc` only. A new full doc-guide build slots in the same way: publish it once by hand (below) and the daily refresh follows it, since it reads the base build from the live descriptor.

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
   ln -sfn "$BUSHLINE_DOC_GUIDE_DIR/out/<date>" "$BUSHLINE_DOC_GUIDE_DIR/published"
   ```

   After a new full build, point `published` at it as shown; afterwards the daily refresh moves it, and later manual publishes pass `$BUSHLINE_DOC_GUIDE_DIR/published/dataset.json` instead.

4. **Verify** over HTTP: the descriptor at `/v1/r/<release>/datasets/doc-guide.json` names `media.objects`, and a photo URL from `guide-huts.geojson` returns `200 image/avif` with the strong ETag.

Current apps fetch every dataset descriptor but install only `doc`, so publishing `doc-guide` costs them one small descriptor request until a build shows it.

## Open questions

- **DOC API terms.** The developer portal's terms of use need a login and were not read, for the huts and campsites API nor for the tracks and alerts APIs the key was subscribed to on 2026-11-26. Everything taken from the API is also on DOC's CC BY 4.0 website or open data, but the terms should be read before a public release, and before a daily job calls the API.
- **Thumbnails and © photos.** Asking DOC whether its uncredited thumbnails, or its © photos, may be reused would roughly double the photo count.
- **Status and the rest.** The daily refresh covers alerts only. Hut status, track details and pages change too; a weekly or monthly full harvest (seeded, so only changed parts cost much) is not scheduled yet.
- **Whole-release publishes.** An alerts change re-assembles every raster layer, because a release is the unit of publishing. That is about 15 minutes of disk work per changed day.
- **Server handle cache.** Photos share the tile server's 64-entry file-handle cache (`store::FILES`) with dataset objects. If photo traffic churns it, raising the limit is safe.
- **Device cost.** Walks are 8.4 MB of GeoJSON (2.6 MB gzipped) before photos, most of it track lines at 6 decimals; 5 decimals (about 1 m) would save some if it matters. Whether clients download the guide whole, per region or per feature is a UI decision.
