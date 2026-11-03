# NZ Gazetteer place names (`places` dataset)

Offline place-name search data, published through the tile API's dataset extension ([tile-api.md](tile-api.md), "Datasets"). It is built by `tooling/maps/gazetteer.py` from a pinned snapshot of the New Zealand Gazetteer. Schema agreed with the lead on 2026-11-04 and written down before the first build.

## Source

- **Snapshot:** LINZ publishes the whole Gazetteer as one CSV at `https://gazetteer.linz.govt.nz/gaz.csv`. One request per snapshot fetches it. The bytes are pinned by SHA-256 in `tooling/maps/lock/gazetteer-<date>.json`, and the raw file is kept under `data/gazetteer/raw/<date>/` (ignored).
- **Snapshot 2026-11-04:** 54,736 name records for 51,152 features, 20,963,423 bytes, giving 45,817 published features.
- **Licence:** CC BY 4.0. LINZ publishes the same data as LDS layer 51681 "NZ Place Names (NZGB)" under Creative Commons Attribution 4.0 International. Its page "Place names of New Zealand" offers `gaz.csv` as a way to re-use the Gazetteer (both checked 2026-11-04).
- **Attribution:** LINZ gives no Gazetteer-specific sentence, so the descriptor uses LINZ's wording for adapted LINZ data from linz.govt.nz/copyright. It adds LINZ's own caveat that not all names are official, and not all Māori place names have been reviewed for correct spelling.

## What is kept

- **Territory:** coordinates in NZGD2000, north of 60°S. The 4,694 records in the Ross Sea Region datum (RSRGD2000, Antarctica) are dropped, and so is the one NZGD2000 point at 60°S (the Ross Dependency label point). The Chatham, Kermadec and subantarctic islands stay.
- **Undersea features** are dropped whole. A feature counts as undersea when any of its names is in the undersea-names register: the `gebco` column is filled (`Y`, `N` or `No`) or a `scufn` reference is set. That covers about 790 features, among them seamounts, canyons, basins and troughs. Reefs, rocks and shoals in the register are kept, because they are coastal hazards people look for from shore or kayak.
- **Discontinued names** (`Unofficial Discontinued`) are dropped.
- **One feature per gazetteer feature** (`feat_id`). The primary name is chosen in this order:
  1. an official name (status beginning "Official");
  2. a current unofficial name (Recorded, Collected, or an original Māori or Moriori name);
  3. a replaced name.

  Within a tier the newest record leads, by highest `name_id`. For example, "Whanganui" leads with "Wanganui" in `alt`. All other names of the feature become `alt` entries with their status, in the same order. 59% of features (27,145 of 45,817 in the 2026-11-04 snapshot) have no official name and lead with an unofficial one (`official: false`).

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
| `maoriName` | LINZ's `maori_name` value verbatim ("Yes", "No", "Moriori", "TBI"), or absent. |
| `alt` | Optional list of `{name, status}` for the feature's other names, for search; omitted when empty. |

- Coordinates are LINZ's `crd_longitude`/`crd_latitude` (NZGD2000, within about a metre of WGS84), rounded to 6 decimals.
- Features are ordered by feature ID, so a rebuild from the same CSV is byte-identical.
- Search should fold macrons and case, so "Taupo" finds "Taupō", and should match `alt` names too, for example a former name.
