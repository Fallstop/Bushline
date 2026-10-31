# Native implementation

## Accepted direction

2026-11-01: user previewed all concepts and selected 02 (Alidade). Their correction: expose more map; controls and panels are too bulky. Preserve the selected design's identity. Opus 5.5 High owns all design and UI implementation. User has authorized implementation, testing and performance iteration.

## Sections

1. Native foundation: buildable Kotlin Android app with Compose UI, shared KMP domain module and a real native map renderer. Refine map-space usage in option 02 and carry that into the native screen. Compile, test and review before broadening.
2. Offline maps: validate providers and attribution; persist resumable pack jobs, coverage metadata, byte accounting, deletion and storage limits. Verify cold-start airplane-mode rendering and cancellation/restart behavior.
3. Hikes and planning: validated NZ route/POI import, durable custom trails, elevation profiles, section selection and GPX interoperability. Mark missing data honestly.
4. Field use: Android location foreground service, recorded progress and recovery, compass and accuracy, GNSS diagnostics, position on elevation profile. Explicitly test permissions, loss of fix and process restart.
5. Terrain and operations: verify real terrain renderer support, choose the backend based on data processing/serving needs, and benchmark frame time, memory, APK/pack size, tracking power and network usage.

Run sloop with GPT-6.1 Sol High at completed section boundaries; judge findings before fixing. Use Opus for UI fixes. Keep honest measured results and deferred work in this document or linked evidence. No fake claims of live maps, successful downloads, satellite fixes or battery savings.

## Current environment

- Repository: https://github.com/Fallstop/Bushline (private).
- Local root: /home/fallstop/Documents/projects/Bushline.
- Android SDK: /home/fallstop/Android/Sdk.
- JDK candidate: /home/fallstop/.local/share/JetBrains/Toolbox/apps/android-studio/jbr.
- Device discovery initially reported no emulator and `avdmanager list avd` failed; JDK was not on PATH. Resolve toolchain and repeat device discovery before native UI testing.

## Engineering guidance

Use separate Android application and shared KMP library modules. Keep platform location, sensor and renderer lifecycles outside shared pure geometry and download planning logic. Verify compatible dependency versions from official repositories and documentation rather than assuming latest versions interoperate.

Provider investigation must distinguish data licensing from hosted API download limits. Do not scrape/bulk-download public OSM tile servers or copy third-party API keys. Use official reusable datasets or explicitly allowed provider APIs; preserve required attribution. Missing credentials are a configuration need, not permission to substitute invented real-world data.

## Prototype review status

Fieldbook (03) passed its smoke run; sloop identified four edge cases, recorded in prototype-review.md. Further work on unselected concepts was stopped when the user chose 02. Re-check actual files before reporting those fixes as complete.

## Terrain feasibility

The verified MapLibre Android 13.7.1 release does not implement DEM-displaced terrain. Keep the 2D implementation on MapLibre. Evaluate WorldWind Kotlin 2.0.6 in an isolated, standalone native spike before adding any production renderer dependency; Filament is the fallback if compatibility/data adaptation fails. See terrain-options.md for release evidence and acceptance gates.

The first spike must distinguish deterministic synthetic geometry tests from real NZ elevation verification. The latter requires verified vertical datum metadata; EPSG:2193 alone does not identify the height datum. No screen-off battery or physical-device performance claim can come from emulator tests. A spike that only compiles is not evidence that 3D terrain is product-ready.
