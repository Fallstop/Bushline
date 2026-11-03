# W1 DOC national data: review ledger

Sloop review loop for branch `t3/doc-national`. Per the user's decision of 2026-11-03, reviewers are Opus 5.5 at high effort (`claudeAgent`, `claude-opus-5-5`), one fresh delegate per round. Reviewers never edit. A GPT-6.1 Sol round 1 was started before that decision and cancelled without a result.

## Round 1

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 1.1 | medium | `DatasetStore.install` wrote `installed/doc.json` before `DocRepository` built a snapshot from it. A descriptor that verifies but cannot be used (no `huts` file, or a feature `DocFeatures` cannot read) replaced the last working revision on disk. The next cold start then showed the demo, and `prune` deleted the old files. | Fixed. `install(v, accept)` commits the record only after `accept` (the snapshot build) succeeds. `DocRepositoryTest.anUnusableUpdateNeverReplacesTheStoredSnapshot` fails on the old order and passes now. |

Opus also reported checking these areas and finding no defects:

- Rust and Kotlin validation parity.
- Pre-extension compatibility.
- `gc` locking.
- Bounded reads.
- The `verified.json` round trip.
- Normaliser determinism.
- The `publish.py` passthrough.

## Round 2

Opus confirmed the 1.1 fix: a failed accept leaves only unreferenced files, which the next startup prune removes.

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 2.1 | low | `MetadataClient.refresh` fetched and parsed every dataset descriptor inside the release graph. One dataset this build cannot read (a future format or schema, or a 404 from a server built before datasets) failed the whole refresh, which froze layer updates as well. | Fixed. Each descriptor is fetched, verified and parsed on its own; a failure is logged and the dataset skipped. `DatasetStoreTest` covers a corrupt descriptor, an unknown format and a missing route. tile-api.md and doc-national.md updated. |
| 2.2 | low | doc-national.md gave the snapshot start as 06:09:20Z; the lock records 06:10:19Z. | Fixed (the earlier time was from a discarded pass). |

## Round 3

`LGTM`: no findings. The loop stopped on this clean round, after three rounds.
