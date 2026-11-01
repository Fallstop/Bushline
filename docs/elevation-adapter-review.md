# Elevation loader and alignment adapter review

Scope: new shared `elevationpolicy/`, Android `elevation/`, matching host tests and attributed resources, and `docs/elevation-adapter.md`. The underlying elevation core is separately reviewed and clean. Native imagery, device work and UI integration are outside this review.

Parent read the loader entry point, policy/profile adapter and handoff. Existing XML confirms 59 shared JVM and 102 Android host tests, with zero failures/errors/skips. Default tests include the attributed canonical 66,094-byte gzip pair and pinned manifest; no network or ignored full-terrain inputs are needed. Tests cover strict bounded parsing/decoding, identity verification, policy decisions, retained originals and real gap semantics.

The scope deliberately excludes app installation/storage lifecycle, profile/follow chainage reconciliation, UI and device validation. The policy permits explicit Anchorage-only coarse alignment, retains NZVD2016 heights and unknown accuracy/epochs, and uses the documented 2040 horizon rather than annual renewal. It does not implement an epoch-aware transform or a GNSS height conversion. Callers remain responsible for truthful source-frame assertions and current policy context.

## Round 1 — GPT-6.1 Sol, High

**P3 — Malformed UTF-8 classified as storage IO. Accepted and fixed.** Strict decoding can throw `CharacterCodingException`, an `IOException` subclass, after successful manifest stream reading. The outer storage catch incorrectly returned `IO`. Parent added a manifest-validation-specific catch mapping it to `MANIFEST`; actual stream failures remain `IO`.

The malformed/deep/duplicate JSON tests now assert the manifest failure reason, including the reported `C3 28` bytes. The separate oversize assertion retains `ENCODED_SIZE`. All 11 affected Android elevation host tests pass, including existing IO and stream-closure checks. Android compilation and whitespace checks pass. Unaffected shared and other Android suites were not rerun; prior full evidence remains 59/102 passing. No findings declined or deferred.

## Round 2 — GPT-6.1 Sol, High

LGTM. The reviewer confirmed the validation-only catch maps character-decoding failures to `MANIFEST`, preserves actual stream/resolver failures as `IO`, and retains stream closure. Regression assertions and documentation match the correction; no new findings.

Closed after two rounds: one finding accepted and fixed, none declined or deferred. Final affected validation is 11 passing elevation host tests; preceding full-suite evidence remains 59 shared JVM and 102 Android host tests. Installation, profile/follow chainage and UI/device integration remain separate work.
