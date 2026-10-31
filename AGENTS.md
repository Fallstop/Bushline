# Bushline

- Read README.md for product scope and current phase.
- All design and UI implementation must use Opus 5.5 at High effort, per the user.
- The user previewed the three prototypes and selected option 02 (Alidade). Proceed with native implementation, reducing bulky chrome and panels to reveal more map. No further design-selection approval is needed.
- Keep prototype/demo data clearly distinguishable from live navigation or downloaded coverage.
- Native Android is the initial target; Kotlin Multiplatform is a candidate, not a reason to use a WebView app.
- Validate offline redistribution rights and attribution for every map/data provider before integration.
- Never bulk-download from public OSM tile servers.
- Measure performance and battery claims; do not invent benchmark results.
- Use sloop at section boundaries. Reviewers must not edit; keep a finding ledger.
- Keep files under 400 lines and comments limited to non-obvious reasons.
- Do not commit secrets, signing material, local SDK paths, build output or dependencies.
