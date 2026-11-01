# Abel Tasman AVIF experiment review

Scope: `tooling/avif-benchmark/`, `data/abel-tasman-avif/` metadata and local artifacts, and `docs/abel-tasman-avif.md`.

Author validation: seven regression tests passed, all 54 source checksums and all output dimensions/checksums/alpha masks verified, 26 sample tiles rebuilt identically, and the complete checkpoint inventory reused unchanged. Native source-valid coverage matches the park's pixel-centre mask, with no missing pixels.

Parent independently counted 5,659 AVIF files and summed their on-disk lengths: 78,420,547 native-level bytes, 35,749,541 overview bytes and 5,889,665 index bytes, totaling 120,059,753 bytes. These agree with the index and report. Original and decoded hut/path crops show visible texture loss; no visually lossless claim is made.

Parent reran all seven regression tests offline with the existing `tooling/maps` uv environment: all passed. The comparison preview rendered without console messages.

Accepted experiment limitations: custom NZTM tiles are not renderer-ready; overviews accumulate lossy generations and conservatively erode boundary alpha; source COGs cover a larger area and include their own overviews, so source-to-output size is not a matched-scope codec ratio. Phone decoding, streaming and nationwide compression have not been measured.

## Round 1 — GPT-6.1 Sol, High

**P3 — Metadata lock paths referred to receipts, while their hashes and byte lengths described response bodies. Accepted and fixed.** Parent reproduced the failure for all 662 entries. The lock now records the body path, retains a separate receipt path, and verifies each body against its receipt before writing the lock. This is an audit reproducibility defect; the imagery and reported download/output totals were unaffected.

Validation after correction: all nine offline regression tests pass, including reading the published body path to verify its hash/length and rejecting changed metadata bodies. All 662 regenerated lock entries independently verify, totaling the same 2,272,972 metadata body bytes. The tile index and its manifest hash are unchanged. No acquisition, imagery rebuild or Android changes were needed.

The first reviewer independently checked complete base-job enumeration, tile bounds and hashes, checkpoint identities, all 54 selection-to-STAC hashes, index integrity and reported output totals. No further findings; the 7 GB source audit was not repeated.

## Round 2 — GPT-6.1 Sol, High

**LGTM.** No confirmed actionable findings. The fresh reviewer ran all nine bounded offline tests and independently verified all 662 metadata bodies and receipts, totaling 2,272,972 bytes. Helper output exactly matches the regenerated lock; the manifest index hash and reported byte accounting agree. No full source audit or park rebuild was repeated.

Review complete after two rounds, with one accepted finding fixed and independently rechecked. Renderer integration and device performance remain outside this experiment's completed scope.
