# Full-detail imagery streaming

> Superseded serving plan: see [nationwide-sources.md](nationwide-sources.md). Bushline serves pre-built AVIF tiles from its own server rather than LINZ Basemaps or on-demand COG reads. The source inspection below still applies.

Source inspection on 2026-11-01: Anchorage sample `BP25_5000_0408.tiff` in the LINZ Tasman 2024–2025 0.25 m RGB collection is a cloud-optimised GeoTIFF (COG) with **lossless WebP** compression. GDAL reports 9,600 × 14,400 pixels, four bands, 512 × 512 blocks, and overview factors 2, 4, 8, 16 and 32. The object is 110,991,220 bytes. This describes the inspected object, not every collection in the national inventory.

Its source URL and strong ETag were taken from the existing terrain fixture pins; inspection sent If-Match. The comparison images shown in chat were PNG exports from a native-resolution 200 m crop, not the source storage format. The 2 m and 10 m versions were area-averaged from that same aerial capture, not separate satellite acquisitions.

## Proposed behavior

Keep native detail available online wherever source coverage supports it. The proposed 2 m national package is an offline/storage option, not a ceiling on visible map quality.

The simplest online path is direct [LINZ Basemaps](https://basemaps.linz.govt.nz/docs/user-guide/technical-documentation/) XYZ tiles with registered developer access. LINZ offers WebP, JPEG, PNG and AVIF output and recommends WebP. Its service terms, attribution and acceptable offline use remain provider-specific.

A self-hosted alternative uses CapRover as a demand-driven tile service:

1. The phone requests only visible tiles at the current zoom, retains the previous/coarser view during loading, and cancels obsolete requests after pan/zoom.
2. Cache hits return encoded tiles from bounded storage. Cache misses read just the required COG metadata/blocks/overviews via HTTP ranges, reproject them and encode the delivery tile.
3. An SSD hot cache reduces NAS round trips; NAS retains a bounded shared tile cache and explicitly prepared packs. Source/version/CRS/encoding form part of cache identity.
4. The phone distinguishes evictable browsing cache from explicitly retained offline areas. Users can pin full-detail hut/route areas and choose coarser imagery for large offline regions.

The public [NZ imagery archive](https://registry.opendata.aws/nz-imagery/) supports source-data access; this approach does not scrape the public Basemaps tile service. Validate each source's licence and retain offline attribution. It avoids mirroring the entire 16+ TB source stack, but it still needs upstream access for an uncached area.

## Codec and operational gates

WebP is the first delivery candidate. Lossy encoding can retain 0.25 m pixel spacing while changing colour/detail fidelity; it is independent of spatial downsampling. No national compression ratio or matched-quality benchmark has been established. AVIF remains an experiment pending renderer/device compatibility, encode/decode cost and visual tests on foliage, huts and narrow tracks. Android platform codec support alone is insufficient evidence that the pinned map renderer accepts it.

Cold tile generation and source access add latency; cache hits should avoid that work, but no end-to-end timing has been measured. Bound generation concurrency, memory, cache space, source requests and retry/backoff. Benchmark warm and cold routes and server upload capacity before promising smooth full-detail browsing. No streaming backend or full-detail offline UI is implemented by this document.

## Completed park experiment

The [Abel Tasman experiment](abel-tasman-avif.md) encoded the exact 235.6 km² park at native 0.25 m pixel spacing with AVIF quality 35: 78,420,547 bytes for the base level and 120,059,753 bytes including seven overviews and the index. Nine offline tests pass and sloop is complete. Fine foliage and roof detail visibly degrade; this is not a visually lossless result. The source download covers more than the park, so its 7.31 GB size is not a matched-scope codec baseline. The custom NZTM tiles still require renderer integration, and this forest-dominated park does not establish nationwide storage or phone decoding performance.
