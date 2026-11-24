# DOC guide dataset

What DOC says about each hut, campsite and walk, joined to Bushline's DOC snapshot (`doc-national.md`): DOC's descriptions, key details, current alerts and the gallery photos whose licence allows reuse, re-encoded as small AVIF files served by the tile server. It ships as a separate dataset, `doc-guide`, so the national tracks and huts stay small and unchanged. The app and website do not show it yet; that is UI work for a later branch.

## Sources

| Source | What it gives | Licence |
| --- | --- | --- |
| DOC API (`api.doc.govt.nz/v2`): `/huts`, `/campsites`, their `/{id}/detail` and `/alerts` | Category, bunks, facilities, access, landscape, activities, dogs, bookability, road-end distance, DOC's introduction, current alerts | The same facts DOC publishes under CC BY 4.0 on its website and open data. The API's own terms sit behind the developer portal login and were not read (see Open questions). |
| DOC website pages, via the permanent links (`/link/<guid>.aspx`) the API and ArcGIS layer give | Introduction, key details, accordion sections (getting there, what to expect, fees and bookings), gallery photos with DOC's printed credit and licence | Text: CC BY 4.0 (DOC copyright page). Photos: per-photo label, below. |
| ArcGIS `DOC_Walking_Experiences` (item `e3f63067394a46238c92f9aed63ff78b`) | Walk lines, name, difficulty, completion time and page link | CC BY 4.0. The layer is marked deprecated; it is still the only open source that links walks to their pages. |

The tracks API (`/tracks`) answered 403 for the key used, so walks come from ArcGIS and their pages.

The API key is read from `DOC_API_KEY` or a file named by `DOC_API_KEY_FILE` and is never written to the harvest or the lock.

## Pipeline

All three steps run from the repository root with `uv run --project tooling/maps --locked python …`. Data lives under `BUSHLINE_DOC_GUIDE_DIR` (default `data/doc-guide/`); the national snapshot under `BUSHLINE_DOC_NATIONAL_DIR` (default `data/doc-national/`).

1. **Harvest**, `tooling/maps/doc_guide_fetch.py all --date D`. One paced pass: 1 s between API requests, 2 s between website requests, a plain `Bushline-DOC-guide/1.0` user agent. Every response goes gzipped into `raw/D/` and onto `manifest.jsonl` (URL, status, bytes, SHA-256, time), so a rerun resumes where it stopped. Dead links (400, 404, 410) are recorded, not retried. A 200 that carries an error document (ArcGIS reports overload that way) is retried and never recorded. A full pass is about 3,900 requests and two to three hours.
2. **Photos**, `tooling/maps/doc_guide_photos.py --date D`. Fetches every reusable gallery photo (same pacing and manifest) and writes two AVIF variants of each to `work/avif/<sha256>.avif`, listed in `work/D/photos.json` with the encoder versions.
3. **Build**, `tooling/maps/doc_guide.py build --date D --doc-lock tooling/maps/lock/doc-<date>.json`. Parses the pages (cached by page hash and parser version), joins them to the national snapshot, writes `out/D/guide-{huts,campsites,walks,alerts}.geojson`, copies exactly the linked AVIF objects to `out/D/media/`, writes `out/D/dataset.json` for `assemble --dataset`, and pins it all in `tooling/maps/lock/doc-guide-D.json`. It refuses to run without encoded photos unless given `--no-photos`. `doc_guide.py check LOCK` verifies the harvest on disk against the lock and rebuilds the outputs byte for byte.

Tests: `uv run --project tooling/maps --locked python -m unittest discover -s tooling/maps -p "test_doc_guide.py"`.

## Joining

The API's numeric `assetId` is the open data's `SortField`. Every hut and campsite with an API detail record joined to a feature in the 2026-11-03 national snapshot, so guide features carry the same `doc:<FlocID>` IDs and point geometry as the map's huts. A future unjoined asset would get `doc-asset:<assetId>` and its NZTM point reprojected. Walks are keyed by their page GUID, `doc-walk:<guid>`; ArcGIS rows that share a page are kept once.

## Text

Text is DOC's own wording, restructured but never rewritten: rich text becomes `[kind, text]` blocks (`h`, `p`, `li`; table rows join their cells with ` · `). Link-only lines such as "Open in Google Maps" and photo captions inside paragraphs are dropped. Page details that repeat API data (category, facilities, access, landscape, dogs) are dropped for huts and campsites. Sections about fees, bookings or prices are flagged `volatile: true`; a client should send people to the page for anything it acts on.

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
- **`walks`**: `kind`, `name`, `difficulty`, `time`, `intro`, `url`, `details`, `sections`, `photos`, `body`. Geometry is the ArcGIS walk line.
- **`alerts`**: one feature per hut or campsite with current alerts, same ID, `geometry: null`, `properties {kind, name, alerts: [{date, heading, blocks}]}`. Alerts change daily, so they are a separate file a client can refresh without the rest.
- **`photos[]`**: `title`, `alt`, `credit`, `creditUrl`, `licensor`, `licence`, `licenceUrl`, `attribution`, `source`, `variants: [{name, w, h, bytes, url}]`, where `url` is `/v1/o/<sha256>.avif` on the tile server (see "Dataset media" in `tile-api.md`).

## Measurements

`tooling/maps/lock/doc-guide-2026-11-24.json` pins the harvest of 2026-11-24 (08:03Z to 11:24Z): 1,235 API detail records (14 answered 400 "invalid hut id", 18 answered 404), 2,578 pages (2 dead links), 5 ArcGIS responses and 910 photos (2 gone upstream). `doc_guide.py check` rebuilds the outputs byte for byte.

| File | Features | With photos | GeoJSON | Gzipped (as served) |
| --- | --- | --- | --- | --- |
| huts | 923 of 943 listed | 142 | 2.3 MB | 332 KB |
| campsites | 308 of 320 listed | 36 | 1.0 MB | 163 KB |
| walks | 1,349 | 192 | 4.9 MB | 1.4 MB |
| alerts | 287 | | 209 KB | 28 KB |

Every hut and campsite with an API record joined to the national snapshot and has its page. Media: 1,808 AVIF objects, 47.1 MB (identical photos on two pages are stored once).

Photo labels across all pages: 1,912 photos, 920 reusable (DOC 768, CC BY 122, CC BY-SA 29, CC0 1), 381 NC or ND, 580 ©, 32 unlabelled. 918 are published (two reusable photos had gone upstream).

**Proof on a scratch store** (loopback, the live server and store untouched): `fixture.sh` assembled `2026.11-guide1` with both `doc` and `doc-guide` in 15 s. Over HTTP the descriptor listed 1,808 media objects; a hut photo returned `200 image/avif` with a strong ETag and immutable caching, a range request `206`, an unknown hash `404`, and all 1,808 objects came back with matching SHA-256s.

## Publish recipe

For the data steward, the single writer of the live store, from a checkout of `main` that includes this work.

1. **Deploy the server first.** A server built before dataset media ignores the descriptor's `media` key and 404s every photo.
2. **Build the outputs** (steps 1 to 3 above, or copy the whole data directory, harvest and `work/` included, and run `doc_guide.py check tooling/maps/lock/doc-guide-<date>.json`). `out/<date>/dataset.json` is the assemble config.
3. **Publish** as usual, adding the dataset alongside `doc`:

   ```sh
   tooling/coverage/run.sh publish <release> --retain <previous> \
     --dataset "$PWD/data/doc-national/out/2026-11-03/dataset.json" \
     --dataset "$BUSHLINE_DOC_GUIDE_DIR/out/<date>/dataset.json"
   ```

4. **Verify** over HTTP: the descriptor at `/v1/r/<release>/datasets/doc-guide.json` names `media.objects`, and a photo URL from `guide-huts.geojson` returns `200 image/avif` with the strong ETag.

Current apps fetch every dataset descriptor but install only `doc`, so publishing `doc-guide` costs them one small descriptor request until a build shows it.

## Open questions

- **DOC API terms.** The developer portal's terms of use need a login and were not read. Everything taken from the API is also on DOC's CC BY 4.0 website or open data, but the terms should be read before a public release.
- **Tracks API.** Subscribing the key to DOC's tracks API would give walks structured detail like huts have.
- **Thumbnails and © photos.** Asking DOC whether its uncredited thumbnails, or its © photos, may be reused would roughly double the photo count.
- **Refresh cadence.** Alerts go stale within days. Nothing schedules a re-harvest; the API steps alone (about 1,300 requests, 25 minutes) would refresh alerts and status.
- **Server handle cache.** Photos share the tile server's 64-entry file-handle cache (`store::FILES`) with dataset objects. If photo traffic churns it, raising the limit is safe.
- **Device cost.** Walks are 4.9 MB of GeoJSON (1.4 MB gzipped) before photos. Whether clients download the guide whole, per region or per feature is a UI decision.
