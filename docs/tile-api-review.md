# Tile API section review ledger

Sloop review of the unified tile API section (`638e75a..41dd541`): contract, Rust server and Android/KMP client. Reviewer: GPT-6.1 Sol, high effort, read-only. Seven rounds; round 7 returned LGTM.

Before review, a cross-check fed the real server's fixture metadata to the client parsers and planner. It found that the contract never stated required source fields. The contract now lists them, and `assemble` enforces them (`cc7ee11`).

| ID | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| R1-1 | High | Android failed to compile: another session's staged UI deletions were swept into a fix commit | Fixed: unpushed commits rebuilt without those paths |
| R1-2 | Medium | An older installed release answered "empty" for cells it lacked, blocking newer installs and the network | Fixed: only the requested release's index is authoritative |
| R1-3 | Medium | Tile resolution waited on the DownloadStore monitor, which installs hold for whole transfers | Fixed: reference-counted resolver snapshot; metadata and archive indexes decode once |
| R1-4 | Medium | Client rejected layers without an overview when `minzoom < cellZoom` | Fixed: overview optional, validated when present |
| R1-5 | Medium | Server allocated whatever length a tile entry declared | Fixed: 32 MiB cap before allocation |
| R2-1 | Medium | The last reader of a replaced snapshot released leases on the tile path, which takes the store monitor | Fixed: retirement on a background executor |
| R2-2 | Medium | Deleting an area left objects on disk while the snapshot held leases | Fixed: retirement collects garbage |
| R2-3 | Low | Newest-installed ordering compared padded timestamp strings | Fixed: parsed instants |
| R3-1 | Medium | A reader outliving `AreaStore.close()` hit a shut-down executor and leaked leases | Fixed: retires inline (close is test-only) |
| R4-1 | Medium | `assemble` published non-UTC timestamps every client rejects | Fixed: client's UTC `Z` rule enforced |
| R5-1 | Medium | Duplicate source IDs published metadata clients reject | Fixed and generalised: `tileserver/src/compat.rs` checks each layer against the client parser's rules |
| R6-1 | Medium | Remaining gaps: tileSize above `Int.MAX_VALUE`, JSON deeper than 64 levels, Kotlin-only blank strings | Fixed |

## Not directly tested

R2-1 and R3-1 depend on a tile read paused mid-resolution; there is no hook for that, so they are covered by reasoning and the surrounding snapshot tests, not a dedicated race test. Device proofs listed as gaps in `docs/tile-client.md` remain open.
