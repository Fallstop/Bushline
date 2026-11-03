# Library and navigation (W7): review ledger

Reviews by Claude Opus 5.5 at high effort, read-only. Each round is a fresh reviewer.

## Round 1 (reviewed `3f77a25`, with GPX import merged during the review at `bab38b9`)

| # | Severity | Finding | Verdict | Resolution |
| --- | --- | --- | --- | --- |
| 1 | Medium | List rows had no key, so an open "⋯" menu or a rename could move to another item when the order changed (Nearby with a moving map, a walk finishing, an import) | Valid | Rows are wrapped in `key(id)` in the Library lists and Your layers |
| 2 | Medium | The undo bar sat in the page header and could be scrolled out of sight while the 6 s ran | Valid, fixed differently | The deleted row turns into its own "Deleted … Undo" row in place. Every deletion is deferred until the undo passes, so nothing is removed meanwhile |
| 3 | Medium | The fixed 6 s undo ignored Android's accessibility timeout ("Time to take action", TalkBack) | Valid | `calculateRecommendedTimeoutMillis` stretches it |
| 4 | Low | A configuration change finishes a pending delete at once | Valid, accepted | Rotation, dark mode and density are handled in place (`configChanges`). Locale and font-scale changes are rare mid-delete; recorded in `library-ia.md` |
| 5 | Low | Sample walks wrote fixes as `isMock = false` from `"gps"`, so a renamed one looked like a real recording | Valid | Written as `isMock = true` from `"sample"` |
| 6 | Low | Lists rebuilt every item, flattening every walk's fixes, on each keystroke or detent change | Valid | Items are remembered per library, walks, centre and kind (Library lists and Home) |
| 7 | Low | No tests for walk deletion, layer deletion, walk rename or the undo holder | Valid | `UndoStateTest`, `RenameWalkTest`, and a device test that a deleted walk keeps its journal until the undo passes. The place test now checks deferral and commit |
