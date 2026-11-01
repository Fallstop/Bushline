# Next native section: selected imagery and elevation

The user selected AVIF Q35 at 0.25 m on 1 November 2026. Use the benchmark's AOM speed 8, 8-bit 4:2:0 and lossless alpha as the reproducible starting encoding. Tile size remains an implementation choice to validate in the native renderer. The source dates and actual source resolution stay attached to the data.

## Work in progress

1. Opus 5.5 High owns native imagery integration: prove AVIF decoding through the actual pinned renderer on the emulator, produce a bounded correctly georeferenced test pack from already-downloaded source COGs, integrate the imagery layer into compact Alidade, and test offline rendering and lifecycle/storage behavior. The minimum is Android 16 (API 36) since 2026-11-01; document any imagery-specific capability limit. Do not assume browser AVIF support proves MapLibre support or treat the experimental NZTM directory as an XYZ archive.
2. A separate core implementation prepares KMP elevation sampling and gap-aware route profiles from the reviewed NZVD2016 grid. Its coordinate contract must explicitly retain NZGD2000; no relabelling as WGS84 or substituting GNSS ellipsoidal heights. This core has no design/UI/device scope. UI integration follows its reviewed handoff.
3. Apply sloop to each completed section, then measure supported native decoding/rendering costs before increasing coverage or claiming performance gains.

## Ownership

- Imagery: `androidApp/`, necessary root Android build wiring, `spikes/imagery/`, `tooling/native-imagery/`, `data/native-imagery/`, `docs/native-imagery.md`. Do not change existing reviewed acquisition pipelines or public explorer.
- Elevation core: new `shared/src/commonMain/kotlin/nz/bushline/shared/elevation/`, corresponding common/JVM tests and small attributed test resources, `docs/elevation-core.md`. Do not modify existing tracking/route contracts or root build configuration.
- Elevation adapter: separately reserved `shared/.../elevationpolicy/`, its tests, `androidApp/src/main/kotlin/nz/bushline/app/elevation/`, matching host tests and `docs/elevation-adapter.md`. This work adds no UI, build wiring or device access; the native imagery owner leaves these paths alone. Core review is clean after two rounds and 48 passing JVM tests.
- Only the imagery owner uses `local` / `emulator-5554`, through device tools for interaction and Gradle for instrumentation. No concurrent device suites.

## Scope limits

The full Abel Tasman AVIF experiment is already available locally, but is not renderer-ready. Start with bounded source reuse rather than downloading or re-encoding a national dataset. No new Cloudflare resources, NAS changes or production deployment are part of this section. Keep previously reviewed offline pack leases, truthful coverage, recording cleanup and stale-fix handling intact. The real-data WorldWind datum gate remains open until separately resolved.
