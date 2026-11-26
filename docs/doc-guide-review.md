# DOC guide review

Section-boundary review of branch `t3/doc-guide` (the DOC guide pipeline and tile-server dataset media), 2026-11-24. Reviewer: Opus 5.5 at high effort, read-only. It found no blocking problems: path traversal, the tampered or missing media index (fails closed, `503`), bounded reads, `block` on the request path, gc under the writer lock, the licence gate and the API key's handling all checked out.

| # | Severity | Finding | Resolution |
| --- | --- | --- | --- |
| 1 | medium | A 200 response carrying an error document (ArcGIS reports overload that way) was recorded before it was checked, so every rerun stopped on it. | Fixed. `Harvest.get(check=…)` retries such a response and never records it; `json()` passes `api_error`. Tested. |
| 2 | medium | Photos are resized and re-encoded, but CC BY and BY-SA require saying a work was changed. | Fixed. The dataset attribution says so, and the credit sheet behind each photo shows it (`doc-guide.md`, Showing credits). A first fix repeated the notice on every photo; it was the same for all of them, so it moved to the dataset. |
| 3 | low | National ports (`by/3.0/nz/`) lost their jurisdiction: recorded as unported CC BY 3.0 with the wrong licence URL. 28 such labels in the harvest. | Fixed. Recorded as `CC-BY-3.0-NZ` with the port's URL; a 4.0 deed in another language is not taken for a port. Parser version 4. Tested. |
| 4 | low | A build without encoded photos went through quietly with no photos. | Fixed. `build` refuses unless `--no-photos` is given. |
| 5 | low | Dataset `x`'s media index and dataset `x.media`'s descriptor share a path. | Fixed. `assemble` refuses IDs ending in `.media`. Tested. |
| 6 | low | A kill mid-write left a parse-cache file or manifest line that broke later runs. | Fixed. Cache files are renamed into place; unparsable manifest lines are skipped (their responses fetched again) and the next write starts a fresh line. Tested. |
| 7 | low | A failure in the page pass of `all` waited for the whole API pass. | Fixed. The API thread is a daemon. |
| 8 | low | urllib carries the API key onto a redirect to another host; `assetId` went into a path unchecked. | Fixed. A redirect handler drops the key off-host; only integer asset IDs are listed. |
| 9 | low | `tile-server.md` did not mention media in the config, store layout or gc. | Fixed. |
| 10 | perf | Photos share the 64-entry handle cache. | Noted under Open questions in `doc-guide.md`. |

## Tracks, walk alerts and the alerts refresh (2026-11-26)

Section-boundary review of branch `slop/doc-guide-tracks-alerts-harvest` at `bd336cf`, 2026-11-26. Reviewer: Opus 5.5 at high effort, read-only. It confirmed the reprojection (991 sampled vertices 0 m from the national DOC tracks), the GUID join, the Python-repr fallback, that every word of the alerts survives, and the key's handling. The first design published a release for every alerts change; the user then moved alerts out of releases (`tile-api.md`, Live data), which removed most findings.

| # | Severity | Finding | Resolution |
| --- | --- | --- | --- |
| 1 | blocking | The refresh's "is live still the previous release" check ran outside the publish lock and compared release names, so it could restore or replace a manual publish. | Gone: the refresh no longer publishes or touches `current.json`. |
| 2 | high | A refresh publish rebuilt every raster layer from the coverage queue's state at that moment. | Gone: no publish, no rasters. |
| 3 | high | The unit ran code, `cargo` and `osm.json` from whatever the shared checkout held. | Fixed. `@REPO@` is a worktree pinned to `main` used for nothing else (`doc-guide.md`, The pinned checkout); `uv run --offline --no-sync`; no cargo. |
| 4 | high | An empty or partial alert list from DOC would publish "no alerts". | Fixed. Each list must be a list of `{assetId, alerts: [...]}`; a kind emptied while clients hold alerts of it, or joined features falling below 60%, is refused without `--force`, and the live file is left as it was. Tested in Python and through the script. |
| 5 | high | Daily releases would change every tile URL and empty client tile caches. | Gone: alerts are served at `/v1/live/doc-alerts.json`, outside releases. |
| 6 | blocking (for the 11-26 release) | Walk geometry changes from Point to MultiLineString, which deployed clients did not read. | Kept by decision: the clients read lines and the new properties and ship before the 2026-11-26 build is published. `marker` keeps the pin. |
| 7 | medium | Page detail lines that repeat API facts were dropped, but clients read Distance and Dogs from `details`. | Fixed. Details stay whole; the lock counts the repeating lines (`detailLines`), and clients skip them. |
| 8 | medium | A future fourth dataset would be dropped by the daily publish. | Gone: no publish. |
| 9 | medium | `--retain` replaced the retained list, retiring releases within days. | Gone: no publish. |
| 10 | low | Alert links lost their targets. | Fixed. `links: [{text, url}]` per alert for https doc.govt.nz and ArcGIS links; 256 of 691 alerts carry them. Tested. |
| 11 | medium | Per-feature `fetchedAt` gave no freshness for assets without alerts. | Fixed. Per-feature `fetchedAt` is gone; the live file's `checkedAt` is the signal, and the release's is the descriptor's `doc-alerts` `acquiredAt`. |
| 12 | medium | DOC's API terms are unread while a daily unattended client is added. | Open, for the user: read the portal terms before enabling the timer (`doc-guide.md`, Open questions). |
| 13 | low | On `SIGTERM` bash ran the EXIT trap with status 0. | Fixed. `TERM`/`INT` traps exit 143/130; nothing is restored any more, and a stop mid-run leaves the live file untouched. Tested by killing the script's process group mid-fetch. |
| 14 | medium | The shell script was untested. | Fixed. `test_doc_guide_refresh.py` runs it against a stub DOC on loopback: changed, unchanged (only `checkedAt` moves), an empty list refused, atomic replace (new inode, no temp file), `SIGTERM`, and a key in the unit's environment refused. |
| 15 | low | No unit hardening; the key could come from the environment. | Fixed. `NoNewPrivileges`, `UMask=0077`, `PrivateTmp`, `ProtectSystem=strict`, `ProtectHome=read-only`, `ReadWritePaths` for `<store>/live` and the guide directory, `LoadCredential` for the key, and the script refuses `DOC_API_KEY` under the unit. Tried as a transient unit with the same settings. |
| 16 | low | Daily release directories would pile up. | Gone: no releases. Refresh run directories older than 45 days are deleted. |
| 17 | nit | Sources cited only the v2 API. | Fixed. A `doc-tracks-api` source cites v1 `/tracks`; `doc-alerts` lists all three alert URLs. |
| 18 | nit | Three walks' pins are more than 2 km from their lines. | Recorded in the lock (`markerOver2kmFromLine`); they look like DOC's data. |

### Second round: live alerts route and refresh (2026-11-26)

Review of `32f9f34` (Opus 5.5 high, read-only). It confirmed the route's validators, 304 and HEAD handling, rename safety and the job's atomic write, permissions, lock and key handling.

| # | Severity | Finding | Resolution |
| --- | --- | --- | --- |
| 1 | high | Any read error (`EMFILE`, `EIO`) was cached against the file version, so a passing error made the route answer 503 until the next refresh. | Fixed. Only content failures (oversized, not JSON, wrong shape) are kept; an I/O error is returned uncached and the next request reads again. Unit tests in `live.rs` with an injected reader cover both. |
| 2 | medium | The 60% floor applied only to the total, so one kind's partial outage could publish; a small kind that DOC really emptied was refused daily. | Fixed. Joined features per kind must keep 60% of that kind's previous count, checked only when it had at least 10; the total rule has the same floor; an emptied list is the extreme of the same rule. Tests: one kind's partial outage, a small kind emptying, a total-only drop, an emptied kind refused then forced. |
| 3 | low | `http://` doc.govt.nz links were dropped; fragment-only links resolved to DOC's home page. | Fixed. Allowed hosts' `http` links become `https`; `#…` links are dropped. 263 alerts now carry 525 links. |
| 4 | low | Links to other agencies were lost. | Fixed. `*.govt.nz` hosts are kept (MPI, councils). |
| 5 | low | The failure log always said the live file was unchanged, even after the rename. | Fixed. The lock is written before the rename, `refresh/.wrote` right after it, and the exit trap reports which happened (only for a run that held the lock). Tested by failing the bookkeeping after the rename. |
| 6 | low | Missing tests for concurrent runs, the per-kind rule and transient read errors. | Fixed with 1, 2 and 5, plus a run while another holds the lock. |
| 7 | nit | `network-online.target` does nothing in a user unit. | Removed, with a comment: the fetch's retries cover the network after a resume. |
| 8 | nit | `ReadWritePaths` covered all of the guide directory. | Narrowed to `refresh/` (and the store's `live/`); install creates both. |
| 9 | nit | `BUSHLINE_DOC_API_ORIGIN` could send the key over plain http. | Fixed. Only `https`, or `http` on loopback for the tests. Tested. |
| 10 | nit | A symlink at the live path was followed. | Fixed. `symlink_metadata`; anything but a regular file is a 503. Tested. |
| 11 | nit | An alert with no heading or text became `{}`. | Fixed. Skipped. Tested. |
| 12 | nit | Query strings are a 404, which clients might trip with a cache-buster. | Documented in `tile-api.md`, Live data. |
| 13 | open | DOC's API terms are unread. | Still open for the user before the timer is enabled. |
