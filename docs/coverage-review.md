# National coverage section review ledger

Sloop review of `main...t3/national-coverage` (national imagery pipeline, satellite layer, assemble from cells, gc). Reviewer: GPT-6.1 Sol at high effort. Reviewers did not edit. Each finding was judged against its concrete failure scenario.

## Round 1 (2026-11-01)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 1 | High | `fetch.py`: when one range fails, the descriptor is closed while sibling ranges still write. A reused descriptor could corrupt another file (reproduced by the reviewer). | **Fixed.** `gather` cancels queued ranges and waits for running ones before any descriptor closes, in both whole and sparse paths. A regression test covers it. |
| 2 | High | `worker.py`: scratch paths omit the content hash, so after a re-lock a stale copy renders under a new build key. | **Fixed.** Scratch paths include the locked SHA-256 prefix. A regression test covers it. |
| 3 | High | `fetch.py`: sparse overview copies were pinned only to a fresh ETag, not to the locked asset. | **Fixed.** HEAD now checks S3 `x-amz-meta-multihash` (LINZ stores the STAC multihash there) against the locked SHA-256. Every range reads that exact `versionId` with `If-Match`. Sparse reads without version and multihash fail closed. Whole files also check the multihash and keep the full SHA-256 check. |
| 4 | High | `cell.py`: the object directory was not fsynced before the SQLite commit, and the overview `.npz` was written in place. | **Fixed.** The `.npz` is written to a temporary file, fsynced, renamed, then the cell renamed and the directory fsynced. `save_json` and downloads fsync their directories too. On start, the worker treats a done row whose archive is missing or the wrong size as pending. |
| 5 | High | `gc.rs`: gc could interleave with a concurrent `assemble` and delete newly written objects. | **Fixed.** `assemble` and `gc` hold an exclusive `.writer.lock` on the store (`File::lock`, which raises `rust-version` to 1.89; Docker already uses 1.98). A regression test covers it. |
| 6 | Medium | `worker.py`: the scratch budget can block the current cell's own downloads. Orphans from other plans count against the budget. | **Fixed.** The current cell's sources are exempt from the budget wait; only prefetch waits. Orphaned scratch is evicted at plan start. |
| 7 | Medium | `publish.py`: provenance was rebuilt from mutable plans, and same-ID surveys from different locks overwrote each other. | **Fixed.** Each cell record stores its lock name and SHA-256 (66 existing rows backfilled from their unchanged plans). Publishing refuses a lock whose bytes changed and refuses conflicting revisions of the same survey ID. |

## Round 2 (2026-11-01)

Sol did not re-raise any round-1 item and raised three new medium findings.

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 8 | Medium | `publish.py`: rows with an empty archive were filtered out before choosing the newest record per cell, so an emptied rebuild re-published the older imagery. | **Fixed.** The newest record per cell is chosen first, and empty cells are then omitted. A regression test covers it. |
| 9 | Medium | `fetch.py`: the download chunk checkpoint was renamed without fsync, and a torn checkpoint raised on every retry. | **Fixed.** The checkpoint uses the durable writer (fsync file and directory). An unreadable checkpoint restarts that object's acquisition. |
| 10 | Medium | `overview.py`: the overview archive was not fsynced before its cache row committed, and cached paths were reused unchecked. | **Fixed.** The archive and its directory are fsynced before the commit. A cached overview is reused only if its file still has the recorded SHA-256; otherwise it is rebuilt. |

## Round 3 (2026-11-01)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 11 | Medium | `worker.py`: after a cell fails, its held-back downloads can occupy every download thread while the next cell's exempt downloads wait (reproduced with one thread and a full budget). | **Fixed**, then superseded by #22. |
| 12 | Medium | `plan.py`/`publish.py`: a cell dropped by planning, for example when a re-lock removes its only survey, kept its historical record, so obsolete imagery stayed published. | **Fixed.** Planning keeps cells with no surveys, and building them records an empty cell. Publication includes only coordinates in the queued plans, and drops those whose newest record is empty. |

## Round 4 (2026-11-01)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 13 | Medium | `publish.py`: selecting the most recently built record per coordinate ignored which build the queued plan actually wants. Restoring an earlier plan reuses its cached key, but a newer build of a different key was published (reproduced). | **Fixed.** Publication computes each queued plan cell's current build key and publishes exactly that record. Unbuilt and empty cells are omitted, and a later plan wins a shared coordinate. A regression test covers the restored-empty, older-key and unbuilt cases. |

## Round 5 (2026-11-01)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 14 | Medium | `cell.py`: a survey visible only at z12 (hidden from z13 by a later-starting urban survey) has `top` below the block zoom, giving a negative shift that failed the whole cell (reproduced through `plan_cell` and `block_job`). | **Fixed.** Such a survey is rendered at the block zoom, which is a downsample, and boxed down. It draws only at zooms up to its `top` and only claims above. For every previous plan `top` ≥ 15 and all rendered levels are ≤ `top`, so output is unchanged (the golden test passes without a `RENDER_VERSION` bump). A regression test covers it. |
| 15 | Medium | `worker.py`: eviction treated in-flight checkpoint temp files (`*.json.<pid>.<tid>.tmp`) as orphans, so the checkpoint rename failed (reproduced). | **Fixed.** Eviction never touches `*.tmp` files, which are renamed within moments. |

## Round 6 (2026-11-01)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 16 | Medium | `render.py`: GDAL's alpha-aware `average` returns alpha 255 for output pixels only partly supported (reproduced with a transparent source column). At survey edges and gaps a higher-priority survey could claim pixels it does not fully cover. | **Fixed**, with `RENDER_VERSION` bumped to `raster-2`. The alpha band is also warped with `min`, and a pixel is kept only where every contributing source pixel is valid. Pixels half outside the raster extent were also opaque, so survey VRTs gain a 2-pixel empty border. Regression tests cover an interior missing column and a property check that every opaque pixel's footprint lies inside the valid source; the edge test was confirmed to fail without the padding. The golden hash was updated. All 66 previously built cells rebuild under the new key; `2026.11-nz3` stays live until a release rebuilt with them is published. **Deferred:** the separate Anchorage fixture tool (`tooling/native-imagery/render.py`) has the same resampling behaviour; it is a bundled, device-tested fixture, so changing it needs its own rebuild and device re-test. |

Follow-up to #3 (found in operation, 2026-11-01): 2024-era uploads (for example Tasman 2023 0.075/0.1 m) have an S3 version ID but no `x-amz-meta-multihash`, so the strict rule refused every sparse read for them. A first attempt accepted versions last modified before the lock's `createdUtc`. Round 7 (#17) showed that rule unsound, and it was replaced.

## Round 7 (2026-11-01)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 17 | High | `fetch.py`: the `Last-Modified < lock createdUtc` fallback accepted an object replaced while the lock was being built (the timestamp is taken after the collections are fetched), without any checksum (reproduced with a mocked HEAD). | **Fixed.** The timestamp rule is removed. A sparse read requires `x-amz-meta-multihash` to equal the locked SHA-256 plus a version ID; otherwise `fetch.Unverifiable` makes the worker download the whole object with SHA-256 verification, and GDAL reads the overview level from it. A sample of every tier-1 sparse survey found only three 2024-era uploads without the multihash (Porirua 2024, Tararua 2024, Tasman 2023): about 356 items of 36–61 MB. |
| 18 | Medium | `plan.py`: since #14 a low-`top` survey is rendered at the block zoom, but its COG level was still chosen for `top`, for example 9.6 m pixels for z15's ~1.8 m, a 5.3× upsample (reproduced). | **Fixed.** The read level is chosen for `max(top, block zoom)`. A regression test drives `plan_cell` with a rural survey hidden from z13 by an urban one. |
| 19 | Medium | Found while writing #18's test (author): hiders were clipped to the same buffered cell as the hidden survey and then shrunk, leaving a false visible ring just outside the cell. Fully covered surveys were therefore never pruned (consistent with the 2.8 GB of Nelson 2018–19 0.3 m downloads that drew few pixels). | **Fixed.** Hiders are clipped three margins wider before shrinking. The same test fails without either fix. The ring lay outside the cell, so previously built pixels were unaffected; plans were regenerated to stop downloading pruned surveys. |

## Round 8 (2026-11-01)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 20 | Medium | `worker.py`: eviction kept only a sparse item's planned `.L<n>.tiff` path, so a #17 whole-file fallback (and its in-flight `.part`) was deleted while a later cell still needed it, and that cell then received a missing path (reproduced). | **Fixed.** Eviction keeps both the sparse and whole-file forms of every item a pending cell needs. A completed download whose file no longer exists, or that failed, is resubmitted instead of reused. A regression test covers it. |

## Round 9 (2026-11-01)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 21 | Medium | `worker.py`/`fetch.py`: futures were deduplicated by checksum and level, but different overview levels of an unverifiable item fall back to the same whole-file paths, so two acquisitions raced and one failed renaming `.part` (reproduced). | **Fixed.** `fetch.whole` takes a per-destination lock, and the existing "destination already complete" check runs inside it, so a second caller reuses the verified file. A regression test covers it. |

## Round 10 (2026-11-01)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 22 | Medium | `worker.py`: #11 was incomplete. A failed current-cell download retried behind still-wanted, budget-blocked lookahead downloads could wait forever (reproduced with one download thread). | **Fixed.** No executor thread waits on the scratch budget any more. An over-budget prefetch raises `Deferred` immediately and drops its future, and the lookahead resubmits it after eviction. Current-cell downloads are exempt. A regression test runs one download thread with an over-budget prefetch ahead of a current download. |

## Outcome

The loop stopped at the 10-round limit. Round 10's single medium finding was fixed and tested. 22 findings in total: 21 fixed and one (#11) superseded by #22's fix. The only deferral is the separate Anchorage fixture renderer's resampling behaviour (#16), which is out of this section's scope and needs its own device re-test. Rust (17 tests), Python (20), shared and Android (257 JUnit tests, plus lint and debug assemble) and the opt-in store cross-check pass.

# Topo50 section review ledger

Sloop review of `7a604cb..t3/national-coverage`: the national Topo50 layer, the forkserver block pool and watchdog, LINZ-style attribution, the stretched z17 aerial fallback in the app, and the Topo50 AVIF device tests. Reviewer: GPT-6.1 Sol at high effort. Reviewers did not edit.

## Round 1 (2026-11-03)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 23 | High | `topo50_lock.py`: a `.part` had no record of which ETag it was started with. If LINZ replaced a sheet between an interrupted download and its resumption, the new object's suffix was appended to the old prefix and the hybrid was hashed and locked (reproduced). | **Fixed.** A `.part.etag` file records the ETag; a partial whose record is missing or different is deleted and the download restarts. A regression test reproduces `OLD!new!` on the old code. **Committed lock checked:** 15 of 445 sheets were resumed downloads. 5 match their S3 multipart ETag exactly (105 MiB parts). The other 10 were downloaded again whole, and their SHA-256 matched the lock. No rebuild is needed. |

## Round 2 (2026-11-03)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 24 | Medium | `publish.py`: Topo50 publication required every cell to come from one lock. A new lock that changes some sheets rebuilds only the cells using them, and unchanged cells keep their cached records under the old lock, so publication then aborted, and re-running the worker could not fix it (reproduced). | **Fixed.** Sheet sources are resolved from the lock each record was built with, as aerial provenance already is. Publication stops only if one sheet has different SHA-256s across locks; build keys pin each sheet's hash, so that means something is inconsistent. A regression test covers a layer spanning two locks and a conflicting sheet, and fails on the old code. For the 547 live records the sources are identical to before. |

## Round 3 (2026-11-03) and outcome

Sol replied `LGTM`, so the loop stopped after three rounds. Two findings were raised, both fixed with regression tests, and neither changed published output. Python (33 tests), Android unit tests and lint, and the device-test compile pass. The section was fast-forwarded to `main` at `d85ca5c`.

# Elevation section review ledger

Sloop review of `eb801c9..t3/national-coverage`: the national elevation layer (lock, renderer, cells, overview, publish metadata, the `bushline.dem` passthrough in `assemble`). Reviewer: Opus 5.5 at high effort (user decision 2026-11-03, replacing GPT-6.1 Sol). Reviewers did not edit.

## Round 1 (2026-11-03)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 25 | Medium | `publish.py`: the per-source `modifications` text said the 8 m base was area-averaged, with bilinear "only where the base is finer than z13 pixels". z13 pixels are 6.5–7.9 m everywhere in NZ, so the base is bilinear-resampled in every cell. The text described the reverse of the code, and contradicted `encoding.resampling`. | **Fixed.** The text now says LiDAR is area-averaged, and the 8 m base is bilinear-resampled at up to 1.23× (the ladder step already accepted for 0.25 m imagery at z18). `encoding.resampling` says the same. Metadata only: tiles and build keys are unchanged, and the next release carries the corrected text. |
| 26 | Low | `publish.py`: the national layer was still named "measurement sample (development)". | **Fixed.** It is now "Elevation (DEM)". |
| 27 | Low | `test_elevation.py`: the golden test pinned only the cell archive. An overview-only change would pass, and `overview_key` (cell keys, version, encoding) would reuse the stale cached overview. | **Fixed.** The golden test pins the overview digest as well, and the `RENDER_VERSION` comment names both. Its determinism was checked with two builds. |

## Round 2 (2026-11-03)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 28 | Low | `publish.py`: the `modifications` text said coarser zooms are "means of valid z13 heights", but `box` takes an unweighted mean of the valid children one level at a time. Where children are partly no data (coasts, lake edges, survey gaps), a mean of means differs: 500.25 m against 800.1 m in the reviewer's 4×4 example. | **Fixed (wording).** The text now says each coarser zoom is the unweighted mean of its valid children, level by level, and that coastal pixels lean towards partly covered children. Weighting by pixel count was declined: profiles read z13, which is exact, and it would need `dem-2` and a national rebuild for a coastal-only, coarse-zoom difference. |

## Round 3 (2026-11-03)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 29 | Medium | `elevation_render.py` / `docs/tile-api.md`: no data is alpha 0 over the 0 m colour. Decoders that premultiply alpha zero that colour, and Mapbox Terrain-RGB reads (0,0,0) as −10,000 m. The reviewer believes MapLibre Native's raster-dem decode premultiplies (from memory of its source, not run). If so, MapLibre hillshade over `nz10` draws ~10 km cliffs at every coast, lake edge and survey gap. Simulated with Pillow's premultiplied conversion. | **Confirmed and fixed in the app (2026-11-10); data unchanged.** MapLibre Native 13.7.1's Android `decodeImage` calls `BitmapFactory.decodeByteArray` with default (premultiplied) options and `DEMData` copies those bytes, so no data reads as −10,000 m. On the `Bushline_DevServer` emulator (Android 16, `2026.11-nz14`), hillshade drew a stepped line in open water off Paraparaumu. It matches the stepped edge of the Kāpiti LiDAR in elevation tile 12/4038/2558, where valid heights are sea surface at about −0.6 m. `DemFillInterceptor` now gives MapLibre's client DEM tiles with no data as opaque 0 m (a lossless PNG; 21 ms per coastal tile on the emulator, not yet measured on a phone). Profiles keep the plain client and still report gaps, which a data-side opaque fill would have lost, so `alpha0` and the tile bytes stay. `DemFillDeviceTest` proves the −10,000 m decode and that the filled tile keeps every height. |

## Outcome so far

Three rounds, 5 findings: #25–#28 fixed. #29 was confirmed on a device on 2026-11-10 and fixed in the app without changing the data contract (see its row).

# Gazetteer `places` review ledger

Sloop review of commit `17efae7` and follow-ups: `tooling/maps/gazetteer.py`, its tests, lock and `docs/gazetteer.md`. Reviewer: Opus 5.5 at high effort. Reviewers did not edit. Round 1 found five defects; each was reproduced against the pinned CSV.

## Round 1 (2026-11-04)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 30 | High | The undersea filter ran per name record, not per feature. 73 published features had an undersea-flagged record, Brothers Seamount among them. Where only the official name was flagged, a replaced name became primary (Oturori Rock was published as "Capstan Rock"), and in one case an official name vanished. | **Fixed.** The undersea test is per feature: any name in the register drops the whole feature. Regression tests cover a flagged replaced name and a flagged official reef. |
| 31 | Medium | `gebco` is a Y/N/No register flag, not a reference. Any non-blank value counted, so 126 nearshore reef records (Ahuriri Rock and others) were dropped, against the doc's "land and the coast". | **Fixed.** The register is still identified by a filled `gebco` or `scufn` column, but reefs, rocks and shoals are kept as coastal features: 211 reef features now. The doc states the rule exactly. |
| 32 | Low–Medium | With no official name, the lowest `name_id` could pick a replaced name ("Okorewa" over the current "Ōkōrewa"). Two official names were tie-broken arbitrarily ("Wanganui" ahead of "Whanganui"). | **Fixed.** Names rank in three tiers: official, then current unofficial (recorded, collected, original Māori or Moriori), then replaced. The newest record (highest `name_id`) leads within a tier, and `alt` keeps the same order. Tests cover both cases. |
| 33 | Low | "Ross Dependency" sits at 60°S in NZGD2000, so the datum filter kept it, against the doc's exclusion of Antarctica. | **Fixed.** Points at or south of 60°S are dropped, with a test. |
| 34 | Low | The doc said "about half" of features have no official name; the real figure was 59%. | **Fixed.** The doc gives the counts: 27,145 of 45,817. |

The fixed build has 45,817 features, 18,672 of them official, and is 11,969,112 bytes. `nz11` carries the pre-fix build; the next release publishes this one.

## Round 2 (2026-11-04)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 35 | Medium | Discontinued names were dropped one record at a time, so 149 features whose current name is discontinued were published under an older replaced name: closed post offices and stations, and abolished counties such as Maniototo County. | **Fixed.** A feature left with only replaced names has no name in use and is dropped. Replaced names are never primary, only `alt`. No published feature leads with a replaced name now. Tested. |
| 36 | Low–Medium | Harbour and nearshore banks, spits and pinnacles in the undersea register (Hokianga's Middle Bank, Duder Spit, Turnagain Pinnacles) were still dropped, against the doc's stated purpose. | **Fixed.** A register feature that LINZ places in a land district counts as coastal and is kept, as are reefs, rocks and shoals. Offshore register features are still dropped. Tested. |
| 37 | Low | The doc's "about 790 features" was the size of the register, not the number dropped. | **Fixed.** The doc gives 412 dropped from NZGD2000 territory. |

Build after round 2: 45,768 features, 18,763 official.

## Round 3 (2026-11-04)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 38 | Medium | Recorded, collected and original names shared a tier, and the newest `name_id` won. Collected names were bulk-loaded later (IDs 50059–61981), so 588 features led with a collected or original Māori name instead of the recorded map name: Cannibal Cove published as "Anahau", Little Wanganui as "Whanganui". | **Fixed.** Unofficial names rank recorded, then collected, then original Māori or Moriori. The newest `name_id` only breaks ties within a status. Tested with Cannibal Cove and Anahau. Totals are unchanged at 45,768 features. |

## Round 4 (2026-11-04)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 39 | Low–Medium | #36's land-district exemption kept 103 register features that are far offshore, among them South Maria Ridge (about 73 km from land), Tokomairaro Canyon (41 km) and the Bay of Plenty knolls. The district is not a proximity signal. | **Fixed.** A register feature stays only if its reference point is within 5 km of a named land feature (any kept feature not in the register). Measured distances: harbour banks 0.5–2 km, Duder Spit 1.3 km and Acheron Basin 1.7 km are kept; Turnagain Pinnacles 5.6 km, Bligh Basin 21 km and South Maria Ridge 73 km are dropped. 183 of 672 register features are kept. A test covers a near bank kept and a distant ridge dropped despite its district. |
| 40 | Low | `docs/gazetteer.md` repeated the primary-name paragraph with a stale copy. "Within a status" also misdescribed the code, where the newest record wins across official statuses. | **Fixed.** One paragraph: "within the official names, or within one unofficial status". |

Build after round 4: 45,691 features, 18,693 official, 489 undersea features dropped.

## Round 5 (2026-11-04)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 41 | Low | The 5 km test's "land" included seafloor features that LINZ had not flagged, plus sea labels. Kaikōura Canyon was kept 3.0 km from Kahutara Spur, itself 12.6 km offshore, and Colonial Ridge 4.8 km from Thompson Fan. | **Fixed.** Land excludes seafloor types, meaning types whose features are mostly in the register, plus `Sea`, `Marine Feature` and fans. Hills, ridges, valleys and basins stay land. Kaikōura Canyon and Colonial Ridge are dropped; the harbour banks, Acheron Basin and coastal reefs stay. Bushett Rocks, whose only nearby "land" was another reef, is dropped. 179 of 672 register features are kept. Tested. |
| 42 | Low | `maoriName` holds "Yes Moriori" once, a value the doc did not list. | **Fixed (doc).** The doc lists the snapshot's values, including "Yes Moriori", and tells clients to treat any other value as unknown. |

Build after round 5: 45,687 features, 18,690 official, 493 undersea features dropped.

## Round 6 (2026-11-04)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 43 | Medium–Low | Seafloor types were used only to decide what counts as land. Unflagged seafloor-type features skipped the 5 km test, so 24 were published more than 5 km offshore, among them Marquis de Castries Seamount (867 km), Ranfurly Canyon and Kahutara Spur (the doc's own example). The new test asserted the spur was kept. | **Fixed.** The 5 km test applies to any feature that is in the register or of a seafloor type. 533 are dropped: 493 in the register and 40 unflagged. The test now asserts the offshore spur is dropped and a land feature kept. |

Build after round 6: 45,647 features, 18,672 official.

## Round 7 (2026-11-04)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 44 | Medium–Low | The #43 fix made sea labels seafloor candidates. All 13 `Sea` features were dropped, among them Tasman Sea, South Pacific Ocean (and Te Moana-nui-a-Kiwa), Te Tai Poutini and Te Tai Tokerau, along with 2 of the 18 Hauraki Gulf protection areas (`Marine Feature`). 15 of #43's 40 "unflagged seafloor" drops were these labels. | **Fixed.** Sea and marine-area labels never count as land, and are always kept. Fans stay seafloor candidates. All 13 seas and 19 marine areas are published. 518 candidates are dropped: 493 in the register and 25 unflagged. Tested with Tasman Sea. |

Build after round 7: 45,662 features, 18,674 official.

## Round 8 (2026-11-04)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 45 | Low–Medium | Unflagged undersea features of land-majority types (hills, ridges, valleys, basins) skipped the 5 km test and counted as land. Twin Hill (an undersea hill on the Challenger Plateau, at 860 m depth) anchored Megabrick Hill, a register feature about 350 km from land. Ruatōria Re-entrant, Mayor Sea Valleys, Dagg Ridge, Calypso Vents and others were published 10–46 km offshore. | **Fixed.** A feature whose LINZ name or description says it is undersea is a seafloor candidate and never land. The words are "undersea", "submarine", "continental shelf/slope", a "… shelf." or "… slope." prefix, sea valley, re-entrant, or a depth or depth range in metres. On the real CSV this matches 95 unflagged features, and the only land-type match is the undersea Twin Hill. Marine reserves join the sea labels as always-kept, never-land. Megabrick Hill and the listed features are dropped. The Fiordland sound basins (within 5 km of shore), the land Twin Hill and the land Charles Ridge are kept. Tested. |

Build after round 8: 45,646 features, 18,666 official; 534 dropped (494 in the register, 40 unflagged); 178 of 672 register features kept.

## Round 9 (2026-11-04) and outcome

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 46 | Low | Two example distances in `docs/gazetteer.md` were stale or misattributed. Kahutara Spur is 13.3 km after c274d67, not 12.6. The 0.5 km Middle Bank is the one at French Pass; Hokianga's is 1.0 km. | **Fixed (doc only).** Both outcomes were already correct. |

The reviewer checked all 534 dropped features: none is an island, rock, point or other land feature. Every doc count matches the build, the dataset contract holds, and the rebuild is byte-identical. Nine rounds, 17 findings (#30–#46), all fixed. The loop stopped because round 9's only finding was a doc correction. The build is published as `2026.11-nz12`.

# Tier 3 and `2026.11-nz14` review ledger

Sloop review of the branch after `0ed168e`: the pixel-grid tolerance, worker recycling, the tier 3 region and the progress docs. Reviewer: Opus 5.5 at high effort. Reviewers did not edit.

## Round 1 (2026-11-09)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 47 | Medium | `worker.py`: after a recycle, failed cells were retried before new work, so a run of failing cells could stop the worker advancing | Fixed: cells with a recorded failure now sort last, keeping Hilbert order. A failed cell in an earlier queued plan can still cost a later plan its few prefetched sources on restart; accepted, as those are only re-downloaded |
| 48 | Medium | `publish.py`: the aerial layer is named "partial national build (development)", and that name reaches the app's credits | Fixed in source. `nz14` keeps the old text until the next publish, because a release for a label alone is not worth it |
| 49 | Low | `coverage-progress.md`: the `nz13` layer JSON and cell list sizes were wrong | Fixed: 164,286 and 1,271,817 bytes, from `publish/2026.11-nz13` |
| 50 | Low | `coverage-progress.md`: "land" is unexplained and the measure cannot be re-derived | Fixed: defined as the elevation footprint, and the script is now `tooling/coverage/land_coverage.py`, which reproduces 270,603 of 273,927 km² |
| 51 | Low | `worker.py`, `coverage-progress.md`: restart takes up to 12 minutes, not one, and status reads `building` meanwhile | Fixed: the doc gives the measured gaps, and status reads `recycling` |
| 52 | Low | `worker.py`: `sys.exit(75)` also applied to `worker.py run`, which has no restart; `BUSHLINE_WORKER_RECYCLE_GB` was undocumented | Fixed: only `serve` recycles, and the variable is listed in `coverage-pipeline.md` |
| 53 | Low | `test_coverage.py`: the test said "snaps" but asserted only the resolution | Fixed: asserts the VRT's `DstRect` offsets and both sides of the 1 mm limit. Pixels coarser than 1 m are not tested |

The reviewer confirmed the `RENDER_VERSION` claim. At or below 1 m the new check accepts everything the old one did, and accepted items get identical offsets. Above 1 m it is stricter: at 10 m all 508 satellite COGs have offset 0. At 1.2 and 1.6 m (10 surveys) only jitter over 1 mm would be refused, which fails loudly rather than shifting pixels, and the largest on record is 0.25 mm.

## Round 2 (2026-11-09) and outcome

LGTM on `cb69da2`, with no new findings and all 24 tests passing. The reviewer ran `land_coverage.py` end to end on one elevation cell and its aerial children, but did not repeat the national total. No test exercises the failure sort or the recycle path; both were checked by reading the code and the data.

## DEM fill (#29) and aerial gap review ledger

Scope: `2b51f43..6b1cb3c`, the app-side fix for #29 (`DemFillInterceptor`), planner progress logging and the aerial gap analysis. Reviewer: Opus 5.5 High.

### Round 1 (2026-11-10)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 54 | Medium | `TileRuntime.kt` / `DemFill.kt`: MapLibre's own tile cache (`mbgl-offline.db`) sits above OkHttp, and tiles are `immutable` for a year. A DEM tile cached by a build without the fix is served from that cache and never reaches the interceptor, so its cliff stays. Clearing that cache alone would not help: a revalidation gets a 304, which the interceptor passes through. | **Fixed.** DEM source URLs now end in `#fill` (`#fill-N` with a reload generation). MapLibre keys its cache on the full URL, so old entries are never used again. `TileInterceptor` already strips fragments, so OkHttp's cache and the server see the same URL as before. `ReliefTest` checks both DEM sources and that no other source carries the fragment. |
| 55 | Low | `coverage-progress.md`: "LINZ has no modern aerial survey over any of it" contradicts the 61 km² inside locked surveys' capture areas, and that 61 km² was not placed in either bucket. | **Fixed.** The section now says no locked survey has pixels there. It gives each bucket by measurement: 2,869 km² outside the lock (2,866 km² of it film, 65 km² rural surveys outside the basemaps config) and 449 km² in no aerial capture area at all. The 1990+ and 2000+ figures are now attributed to all surveys outside the lock, not to film alone. |

### Round 2 (2026-11-10) and outcome: LGTM

The reviewer checked the `#fill` tag on every path: MapLibre's cache key, the fragment stripped before installed tiles, OkHttp and the server, both DEM sources, installed and offline 200s (filled) and 404 misses (passed through). It also checked profiles' untagged URLs on the plain client and the style's network-reference check. Nothing found. Two rounds, 2 findings, both fixed.

## Kahurangi lock extension and `2026.11-nz15` review ledger

Scope: `be05f66..cf5967f`, covering `lock.py --extend`, plan `coverSurveys`, lock `aerial-2026.11b`, region `aerial-kahurangi-2004` and the `nz15` docs. Reviewer: Opus 5.5 High.

### Round 1 (2026-11-10)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 56 | Low | `lock.py` `extend()`: duplicates were checked by slug-derived id only. A base survey keyed by a basemaps name that differs from the slug (e.g. `canterbury-waitaki-2021-0.3m`), or the same `--extra` twice in one call, would add the collection again. A hidden copy changes no pixels, but it gives every cell along its edge a new key and a pointless rebuild. Not triggered by `aerial-2026.11b`. | **Fixed.** Extras are refused when their id or collection URL is already in the lock, including earlier extras in the same call. `test_extend` covers both cases and the aliased base. |
| 57 | Low | `coverage-progress.md`: "82 got new build keys, each because the new survey draws in it". Only 57 of the 82 rebuilt records list the survey in `sourceIds`; in 25 it was planned only through the ~20 m footprint growth. | **Fixed.** The doc now gives 57 cells with pixels and 25 rebuilt with no visible change (recounted from `state.db`). |

### Round 2 (2026-11-10) and outcome: LGTM

Nothing found. Two rounds, 2 findings, both fixed.

## Storing aerial once review ledger

Scope: `6d03cf4`, covering `prune_cells.py`, `pmdir.py`, `base.cell_file`, the worker's skipping of replaced cells and `gc` removing retired releases. Reviewer: Opus 5.5 High.

### Round 1 (2026-11-10)

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 58 | High | `record_objects` resolved objects against `BUSHLINE_DATA_DIR`, which a trial publish points at a store copy, while writing the live `state.db`. A trial that changes the canonical writer would record trial-only objects; with build files pruned, `cell_file` would fail for every aerial cell and the worker would start rebuilding the whole country. | **Fixed.** Objects are recorded and resolved only against the live store (`LIVE_TILES`). A trial publish's new objects are skipped. A test covers a trial-only object and a non-aerial layer. |
| 59 | Medium | Objects were recorded for elevation, Topo50 and satellite too. If an orphaned `.npz` were pruned and its key later planned again, the worker would count the cell as done from its object, and the overview build would fail on the missing side file. | **Fixed.** Only aerial records get objects; the 1,064 non-aerial objects already recorded on live state were removed, and their build files were never pruned. |
| 60 | Low | Prune checked only the worker's status, so it could delete files a running publish was about to assemble, or a cell the worker had just finished. | **Fixed.** Prune needs the pause switch and takes `STATE/control/publish.lock` without waiting; `publish.py` holds it for its whole run. Orphans younger than an hour are kept. |

### Round 2 (2026-11-10) and outcome: LGTM

Nothing found. The reviewer confirmed against live state, read-only, that all 6,109 planned aerial records resolve to live objects and that the other layers resolve to their build files. Two rounds, 3 findings, all fixed.
