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
