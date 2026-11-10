# Bushline

- Read README.md for product scope and current phase.
- All design and UI implementation must use Opus 5.5 at High effort, per the user.
- The user previewed three HTML prototypes (since removed) and selected option 02 (Alidade); see docs/alidade-design.md. Proceed with native implementation, reducing bulky chrome and panels to reveal more map. No further design-selection approval is needed.
- Keep demo data clearly distinguishable from live navigation or downloaded coverage.
- Native Android 13+ (minSdk 33) is the target (older-phone support approved 2026-11-07 without reducing map quality); Kotlin Multiplatform is a candidate, not a reason to use a WebView app.
- Validate offline redistribution rights and attribution for every map/data provider before integration.
- Never bulk-download from public OSM tile servers.
- Full NZ map and imagery coverage is required, served from Bushline's own self-hosted Docker server for both live browsing and offline areas. Raster layers are AVIF derivatives; source originals are not retained on the server. Cloudflare hosting is retired. See docs/nationwide-sources.md.
- Never commit server hostnames, addresses, ports, SSH users, account IDs or credentials; keep them in ignored local configuration.
- Measure performance and battery claims; do not invent benchmark results.
- Aerial imagery AVIF quality is graded by zoom (user decision 2026-11-01): q35 at the finest level (z18, 0.25 m), q50 at z17, q65 at z16, q80 at z15 and coarser. The finest level was chosen in the comparison explorer; zoomed-out levels were raised after q35 looked poor there. Preserve true source resolution and dates; do not label upsampled/coarser source imagery as native 0.25 m. The benchmark used AOM speed 8, 8-bit 4:2:0 and lossless alpha. Native decoding, projection and tile packaging still require device validation before general rollout.
- Use sloop at section boundaries. Reviewers must not edit; keep a finding ledger.
- Keep hand-written files under 400 lines (generated lockfiles are exempt) and comments limited to non-obvious reasons.
- Do not commit secrets, signing material, local SDK paths, build output or dependencies.
