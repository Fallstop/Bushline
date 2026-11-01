# Comparative imagery benchmark review

Scope: `tooling/imagery-lab/`, `data/imagery-lab/`, `docs/imagery-lab.md`, and the additive estimate fields in the explorer contract. Viewer design and interaction review are separate.

Author executed 94 modes across three scenes (282 batches), with 163.05 seconds measured processing wall time. Eight regression tests pass. Author validation checked every encoded tile, reference tile, alpha plane, hash, error metric, inventory and estimate, plus all retained source checksums. Checkpoint reuse preserves original measurements.

Parent reran all eight tests offline and independently checked the public bundle: 14,399 files, 175,716,624 bytes, 94 modes, 282 results, and a benchmark SHA-256 matching the completed validation. File count and largest asset are within the intended free static-hosting limits.

Scope limits: three non-random forest/coastal scenes, one pass on a shared desktop, base-only projections. National values are illustrative area scaling, not national measurements or confidence bounds. Processing includes validation and checkpoint work; encoding task sums are not parallel wall or CPU time. Transparent padding and limited batch concurrency are explicitly included in the measured costs. Phone performance, perceptual equivalence, overviews and production delivery remain unmeasured.

## Round 1 — GPT-6.1 Sol, High

**P2 — Orphaned checkpoints could be published with restart time as original processing time. Accepted and fixed.** If interruption occurred before `run.json` was saved, all completed batches could be reused while the runner recorded only the restart duration. The reviewer reproduced 0.548 seconds against 162.349 seconds of retained batch walls. This affects recovery, not the completed original measurements.

The runner now refuses tile/batch checkpoints without original run evidence before opening the worker pool or writing results. Completed runs also reject missing batch checkpoints instead of mixing newly timed work with prior run totals. Three regression tests cover orphaned complete/partial checkpoints, no writes on rejection, clean starts, preservation of completed-run metadata, and missing batches in a completed run. All eleven bounded tests pass.

The original evidence and public bundle are retained in ignored `data/imagery-lab/archive/round1/`; its reconstructed original runner exactly reproduces the recorded build identity. A fresh run under the corrected, checksum-pinned runner completed in 145.63 seconds (batch walls 144.99 seconds). All image hashes, byte counts, source sections and RGB errors match the original run exactly. Full independent source/reference/decode/estimate validation passed in 162.38 seconds. Checkpoint reuse preserved all 14,491 evidence files. The corrected public bundle has 14,399 files / 175,716,741 bytes; only measurement metadata and timing estimates changed. The same prepared source arrays and original references were reused; no acquisition.

Round-one independent checks: all eight original tests, all 14,397 image hashes, bundle inventory/sizes, build/provenance identity, 282 batch timing aggregates, all 94 estimate ranges, and 24 decoded tiles' alpha/error/payload accounting. No other findings.

## Round 2 — GPT-6.1 Sol, High

**LGTM.** No confirmed defects. The fresh reviewer reran all eleven bounded tests, recomputed current and archived build identities, checked all 14,205 tile checkpoint records and 282 batch timing aggregates, and verified original-versus-reuse timing separation. All 94 CSV rows, estimate ranges and 44 comparison-table rows agree. Published manifest/inventory hashes and 14,399-file / 175,716,741-byte totals also agree.

Review complete after two rounds, with one accepted recovery defect fixed and independently rechecked. No findings declined or deferred. The reviewer did not repeat the full decode/source audit or encoding.
