# Bushline

An offline-first hiking map, starting in Aotearoa New Zealand.

Try the temporary [imagery comparison explorer](https://bushline-imagery-lab-20261101.fallstop.workers.dev/): 94 AVIF/WebP encoding modes across three real Abel Tasman scenes, with resolution, tile-size, storage and processing comparisons. [Method and verification](docs/imagery-explorer.md).

## Status

Native implementation underway, following option 02 (Alidade). The second native pass rebuilt the app around the user's own routes, places and walks: plan routes that follow the track network, measure from the ruler, a true-north compass on the heading tape, sharing as GPX or coordinates, and your own map layers. See [docs/alidade-design.md](docs/alidade-design.md).

## Product scope

- NZ-first maps and hike data, with room for other countries.
- OSM vector maps, LINZ Topo50, imagery and terrain rendering, subject to supported sources and offline rights.
- A visual map downloader with coverage, layer/detail choices, resumable downloads and storage management.
- Known hike import, including NZ Great Walks, and rich hut/POI information.
- Quick custom route creation and elevation profiles.
- Tracking selected route sections with minimal battery use.
- Position, orientation, compass, accuracy, elevation and progress on an elevation profile.
- Advanced GNSS information, including satellites used in a fix.
- Android first; evaluate Kotlin Multiplatform for shared domain/data logic and future iOS/web clients.
- Self-hosted Docker tile server for live browsing and offline downloads.
- Nationwide NZ browsing and offline areas served from Bushline's own AVIF tiles; see [source strategy](docs/nationwide-sources.md).

## Delivery sequence

1. Three interactive design prototypes explored; option 02 selected.
2. Refine option 02 for more map space, validate map/data providers and implement a native Android vertical slice.
3. Add offline packs, hike imports, route planning and tracking in tested sections.
4. Measure and improve rendering performance, download/storage size and battery use.

All design and UI work is assigned to Opus 5.5 at High effort. Completed sections receive the sloop review loop with GPT-6.1 Sol at High effort.
