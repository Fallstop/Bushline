# Imagery explorer review

Scope: the temporary static imagery comparison explorer in `experiments/imagery-explorer/`, its publication configuration, and `docs/imagery-explorer.md`. The underlying benchmark has already passed its separate two-round review in `imagery-lab-review.md`.

The parent rebuilt against the frozen benchmark (`649b5006674a3a95629e86390a0be2c34bd04ba105fad671f8de0d32f3a0d62d`), verified all 14,397 image checksums during the build, and reran all 32 browser tests successfully. The built directory contains 14,411 files / 175,933,129 bytes; the largest file is 2,731,560 bytes. The desktop hut and 360 px phone screenshots were inspected. `git diff --check` passes.

Publication is authorized to a temporary assets-only Cloudflare Worker in the selected Jasper M-W account. No DNS, R2 or other backend changes are part of this section. The author completed a dry run; public deployment and verification remain pending.

Known limits: Chromium headless validation only; no Safari, Firefox, real-phone or slow-network validation yet. The chart's dense points have a keyboard-accessible table alternative. Browser decode timings describe the current device, and national estimates are illustrative scaling of three park scenes.

## Round 1 — GPT-6.1 Sol, High

Two P2 findings accepted. Both reproduce in supported flows, violate the explorer's existing behavior, and admit local fixes without changing design, data contracts or deployment:

- **Image decode failures counted as ready.** A 200 response containing only the first 32 bytes of a real image passes format sniffing but cannot be decoded. Parent added image error handling that marks the shared tile entry failed, releases its blob and object URL, and schedules a render. Both sides show the existing error hatch and failed count. Cache identity and connected-image checks reject late events from replaced entries or detached images.
- **Arrow navigation changes the ledger tab without moving focus.** The microtask ran before the render and focused the previous selection. Parent now moves focus to the intended existing tab before changing selection, so the existing render restoration preserves it afterward. Repeated arrows and wraparound retain matching focus, selection and panel semantics.

All four new browser regressions failed against the previous build: truncated AVIF, WebP and PNG shared by both sides, plus repeated left/right tab navigation. The corrected build and all 36 browser tests pass. Every image checksum still matches; dist is now 14,411 files / 175,933,496 bytes. Changed source files remain under 400 lines and `git diff --check` passes. No findings declined or deferred.

## Round 2 — GPT-6.1 Sol, High

LGTM. Independent offline Chromium verification passed for truncated AVIF/WebP/PNG failures on both sides, blob cleanup and cache accounting, stale/duplicate error guards, repeated tab wraparound, and seven arrow presses within one frame. No new confirmed findings; no files changed or builds rerun.

Closed after two rounds: both findings accepted and fixed, none declined or deferred. The final build and all 36 browser tests pass. Public deployment verification is recorded separately in the explorer handoff.
