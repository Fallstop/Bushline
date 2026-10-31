# Offline fixture sloop ledger

Scope: the local, bounded Anchorage acquisition/build pipeline, its generated archive metadata, provenance and tests. Native rendering, hosted downloads and full-route completeness are explicitly outside this section.

## Round 1 — GPT-6.1 Sol High

- **P2, missing cache receipt permits unchecked reuse: fixed.** Correct and reachable after interruption between file rename and receipt write. Input integrity and reproducibility are in scope. Requiring a receipt and matching checksum is a local, low-risk change with no external contract/dependency expansion. A pinned checksum alone is insufficient because downstream consumers also need the receipt's provenance. Four regression tests cover orphan files, malformed receipts, altered contents, valid reuse and mismatched pinned hashes. No cached source data was altered or reacquired.
- Declined: none. Deferred: none.

Parent ran all ten tests successfully after the fix, including archive validation and the four acquisition regressions. `git diff --check` passed.

## Round 2 — GPT-6.1 Sol High

LGTM. The reviewer independently ran all ten tests offline and confirmed the cache-integrity fix. No new findings. Loop stopped after two rounds with one fix, no declines and no deferrals. Native rendering remains a separate acceptance gate.
