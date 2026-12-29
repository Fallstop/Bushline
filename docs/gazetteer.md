# NZ Gazetteer place names (`places` dataset)

The Android app and browser both search the 45,646-feature NZ dataset locally, including alternative names and queries without macrons. Android keeps the compressed release object and builds its lookup index off the UI thread. See [search and reference data](field-performance.md#search-and-reference-data).

Offline place-name search data, published through the tile API's dataset extension ([tile-api.md](tile-api.md), "Datasets"). It is built by `tooling/maps/gazetteer.py` from a pinned snapshot of the New Zealand Gazetteer. Schema agreed with the lead on 2026-11-04 and written down before the first build.

## Source

- **Snapshot:** LINZ publishes the whole Gazetteer as one CSV at `https://gazetteer.linz.govt.nz/gaz.csv`. One request per snapshot fetches it. The bytes are pinned by SHA-256 in `tooling/maps/lock/gazetteer-<date>.json`, and the raw file is kept under `data/gazetteer/raw/<date>/` (ignored).
- **Snapshot 2026-11-04:** 54,736 name records for 51,152 features, 20,963,423 bytes, giving 45,646 published features.
- **Licence:** CC BY 4.0. LINZ publishes the same data as LDS layer 51681 "NZ Place Names (NZGB)" under Creative Commons Attribution 4.0 International. Its page "Place names of New Zealand" offers `gaz.csv` as a way to re-use the Gazetteer (both checked 2026-11-04).
- **Attribution:** LINZ gives no Gazetteer-specific sentence, so the descriptor uses LINZ's wording for adapted LINZ data from linz.govt.nz/copyright. It adds LINZ's own caveat that not all names are official, and not all Māori place names have been reviewed for correct spelling.

## What is kept

- **Territory:** coordinates in NZGD2000, north of 60°S. The 4,694 records in the Ross Sea Region datum (RSRGD2000, Antarctica) are dropped, and so is the one NZGD2000 point at 60°S (the Ross Dependency label point). The Chatham, Kermadec and subantarctic islands stay.
- **Seafloor features far from land** are dropped whole. A feature is a seafloor candidate if any of its names is in the undersea-names register (a filled `gebco` column, `Y`, `N` or `No`, or a `scufn` reference), or if its type is a seafloor type. A type is seafloor when most features of that type are in the register: seamounts, canyons, knolls, banks, shoals, reefs, spurs, troughs and so on. Fans also count. So does any feature whose LINZ description or name says it is undersea, whatever its type: "undersea", "submarine", "continental slope", "Fiordland slope.", a sea valley or re-entrant, or a depth such as "depth 950m". This catches undersea hills, ridges and valleys like Twin Hill on the Challenger Plateau, Dagg Ridge and Mayor Sea Valleys. A candidate is kept only if its reference point lies within 5 km of a named land feature, meaning any kept feature that is neither in the register nor of a seafloor type, nor a sea or marine-area label. Sea and marine-area labels (`Sea`, `Marine Feature`, `Marine Reserve`: Tasman Sea, Te Tai Poutini, the Hauraki Gulf protection areas) sit offshore by nature. They are always kept, and never count as land. Hills, ridges, valleys and basins are mostly on land, so they count as land. This keeps harbour banks (Middle Bank at French Pass 0.5 km, in Hokianga Harbour 1.0 km), Duder Spit, coastal reefs and rocks, and basins inside the fiords (Acheron Basin, 1.7 km). It drops offshore features whether or not LINZ flagged them, for example Turnagain Pinnacles (5.6 km), Kahutara Spur (13.3 km), Tūmokemoke Knoll (19 km) and South Maria Ridge (73 km). In the 2026-11-04 snapshot 534 candidates are dropped: 494 in the register and 40 unflagged. 178 of the 672 register features in NZGD2000 territory are kept. Distances are equirectangular, accurate to well under 1% at these ranges.
- **Discontinued names** (`Unofficial Discontinued`) are dropped. A feature left with only replaced names has no name in current use, for example a closed post office or an abolished county, so it is dropped too.
- **One feature per gazetteer feature** (`feat_id`). The primary name is chosen in this order:
  1. an official name (status beginning "Official");
  2. a recorded name (`Unofficial Recorded`), which is the name on maps and signs;
  3. a collected name (`Unofficial Collected`);
  4. an original Māori or Moriori name.

  Replaced names are never primary; they appear only in `alt`. Within the official names, or within one unofficial status, the newest record (highest `name_id`) leads, for example "Whanganui" with "Wanganui" in `alt`. The status order comes first because collected and original names were bulk-loaded later, so their higher `name_id` does not mean they are current. All other names of the feature become `alt` entries with their status, in the same order. 59% of features (26,980 of 45,646 in the 2026-11-04 snapshot) have no official name and lead with an unofficial one (`official: false`).

## GeoJSON

One file, `places`: a FeatureCollection of WGS84 `Point` features.

```json
{ "type": "Feature", "id": "100000",
  "geometry": { "type": "Point", "coordinates": [172.514222, -40.79825] },
  "properties": { "name": "15 Mile Creek", "official": true, "status": "Official Approved",
                  "type": "Stream", "district": "Nelson", "geom": "line", "maoriName": "No",
                  "alt": [{ "name": "…", "status": "Unofficial Replaced" }] } }
```

| Property | Meaning |
| --- | --- |
| `id` (feature) | NZGB feature ID (`feat_id`), stable across snapshots. |
| `name` | The name exactly as recorded, with macrons, normalised to Unicode NFC. |
| `official` | `true` when `status` begins with "Official". |
| `status` | LINZ's status for that name, verbatim (for example "Official Approved", "Official Assigned", "Unofficial Recorded"). |
| `type` | LINZ's feature type, verbatim ("Stream", "Hill", "Locality", "Bay", …). |
| `district` | Land district, or absent when LINZ gives none. |
| `geom` | `point`, `line` or `polygon`: the shape of the real feature. For lines and polygons the coordinate is the gazetteer's reference point (a label point), not the feature's extent. |
| `maoriName` | LINZ's `maori_name` value verbatim, or absent. In the 2026-11-04 snapshot the values are "Yes", "No", "Moriori", "TBI" and once "Yes Moriori"; treat any other value as unknown. |
| `alt` | Optional list of `{name, status}` for the feature's other names, for search; omitted when empty. |

- Coordinates are LINZ's `crd_longitude`/`crd_latitude` (NZGD2000, within about a metre of WGS84), rounded to 6 decimals.
- Features are ordered by feature ID, so a rebuild from the same CSV is byte-identical.
- Search should fold macrons and case, so "Taupo" finds "Taupō", and should match `alt` names too, for example a former name.
- Shortened words count as the long ones: Mt and Mount, Mts and Mountains, St and Saint, Tk and Track, Tks and Tracks, Stm and Stream, Biv, Bivvy and Bivouac. The Topo map, the Gazetteer and DOC shorten them differently, so "Mt Tasman" has to find "Mount Tasman" and "Mount Arthur Hut" DOC's "Mt Arthur Hut". Names are shown as they are written. The rules are `searchKey` in the app and `fold` on the website, which must agree. The index that Android keeps holds the finished keys: raise its version in `PlaceRepository.kt` when the rules change, and the app renews them from the names it has.
