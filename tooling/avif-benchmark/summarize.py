"""Update the requested engineering note from the validated measurements."""
import json
from common import DATA, ROOT, save


def main():
    r=json.loads((DATA/'report.json').read_text())
    levels=r['levels']
    base=levels[0]['bytes']
    overview=r['avif_bytes']-base
    total=r['avif_plus_index_bytes']
    text=f'''## Measured results

Completed locally on 1 November 2026. **{r['source_count']} full source COGs: {r['source_bytes']:,} bytes ({r['source_bytes']/1e9:.3f} GB / {r['source_bytes']/1024**3:.3f} GiB).** Every whole-file SHA-256 matches STAC. Received source HTTP body bytes: **{r['received_source_body_bytes']:,}**; allocated source-file disk space: **{r['source_disk_bytes']:,} bytes**. No transfer retries were needed. Retained, receipted metadata bodies total {r['retained_metadata_body_bytes']:,} bytes; that excludes initial exploratory probes, HEAD headers and transport overhead, so it is not an exact all-traffic capture.

**Native base tiles: {base:,} bytes ({base/1e6:.2f} MB). All eight AVIF levels: {r['avif_bytes']:,} bytes ({r['avif_bytes']/1e6:.2f} MB).** The tile index adds {r['index_bytes']:,} bytes, making the reusable tile directory **{total:,} bytes ({total/1e6:.2f} MB / {total/1024**2:.2f} MiB)**. There are {r['tile_count']:,} nonempty tiles across all levels. Allocated tile-directory disk space is **{r['tile_directory_disk_bytes']:,} bytes**. The separate manifest, report, licensing/provenance and audit crops are not included in that directory total.

| Level | Pixel spacing | Tiles | AVIF bytes | Container overhead, included |
| --- | ---: | ---: | ---: | ---: |
'''
    for l in levels:
        text+=f"| {l['level']} | {l['resolution_m']:g} m | {l['tile_count']:,} | {l['bytes']:,} | {l['container_overhead_bytes']:,} |\n"
    text+=f'''
Overviews alone: **{overview:,} bytes**. AVIF container overhead totals **{r['avif_container_overhead_bytes']:,} bytes**, already included above, measured as file bytes minus top-level `mdat` payloads. The remainder is compressed colour/alpha media payload. The index is separate overhead; no PMTiles container was made.

Coverage: **{r['coverage_fraction']*100:.9f}% of the native pixel-centre park mask** has valid source imagery. The vector park is {r['vector_park_area_m2']/1e6:.9f} km². Its raster mask contains {r['raster_park_pixels']:,} pixels / {r['raster_park_area_m2']/1e6:.9f} km²; source-valid imagery covers {r['source_valid_park_pixels']:,} pixels / {r['source_valid_area_m2']/1e6:.9f} km². Missing source coverage is {r['missing_park_pixels']:,} pixels / {r['missing_area_m2']:.4f} m². The vector/raster area difference is the declared pixel-centre boundary discretization, not missing imagery. All acquired imagery is native 0.25 m; no coarser fallback was required. Native source alpha was checked to be binary.

Clipped valid RGBA pixels have a **{r['clipped_valid_raw_rgba_equivalent_bytes']:,}-byte uncompressed equivalent**; this is a calculation, not an additional retained lossless whole-park raster. The base output stores {r['padded_base_pixels']:,} pixels including transparent tile padding. The original COG archive is already **lossless WebP-compressed**, includes embedded overviews and includes land outside the park. Thus source-download versus clipped-AVIF size is a workflow/storage comparison, **not an isolated matched-scope codec compression ratio**. Original COGs and lossless audit crops remain locally.

Source acquisition: **{r['download_run']['elapsed_s']:.2f} s**. Full base-plus-overview processing: **{r['encode_run']['elapsed_s']:.2f} s**, including source reads, masking, encoding, per-tile decode/alpha validation and checkpoints. The final independent validation took **{r['validation']['seconds']:.2f} s**. These are local filesystem/CPU measurements following download, not cold network, phone, map-renderer or battery timings. CPU: AMD Ryzen 9 5900X, 24 logical CPUs; four workers were used. No GPU was used.

Base-level per-tile encode median / p95: **{levels[0]['encode']['median_s']*1000:.2f} / {levels[0]['encode']['p95_s']*1000:.2f} ms**; decode-to-RGBA median / p95: **{levels[0]['decode']['median_s']*1000:.2f} / {levels[0]['decode']['p95_s']*1000:.2f} ms**. Both codec encode and dav1d decode use one thread per worker. Largest worker RSS high-water: **{r['peak_worker_rss_kib']/1024:.2f} MiB**; this is not a measured aggregate process-tree peak. Retained allocated experiment footprint at validation: **{r['disk']['current_allocated_bytes']:,} bytes**, a lower bound on transient peak. There was no bulk scratch mosaic; only bounded tile arrays and small temporary files were used, comfortably below the 150 GiB scratch limit.

Runtime: Python {r['encode_run']['python'].split()[0]}, Pillow {r['encode_run']['pillow']}, libavif {r['encode_run']['libavif']}, {r['encode_run']['codecs']}; rasterio {r['encode_run']['rasterio']}, GDAL {r['encode_run']['gdal']}, NumPy {r['encode_run']['numpy']}.

Validation independently checked every source checksum, every AVIF's dimensions/checksum/decoded alpha, exact aggregate tile inventory and byte counts, and byte-identical native rebuilds/reuse for {r['validation']['sampled_rebuilt_tiles']} interior/edge samples. The initial Anchorage PNG matches the retained full COG pixels exactly. Seven regression tests cover native seams, source and polygon holes, exact codec alpha, overview orientation/holes, resumed HTTP ranges, corrupt source/output rejection and stale checkpoint identity. `provenance/final-pairs.json` records crops extracted from the actual finished base tiles; `pairs/*-park-original.png` and `pairs/*-park-decoded.png` are aligned original/final comparisons.

'''
    doc=ROOT/'docs/abel-tasman-avif.md'
    s=doc.read_text()
    intro='The full-park download and encode are in progress. This document will be updated with measured totals after validation. Status and logs: `data/abel-tasman-avif/work/`.'
    s=s.replace(intro,'Completed: the full park was downloaded and encoded at native 0.25 m resolution. Manifest: [`data/abel-tasman-avif/manifest.json`](../data/abel-tasman-avif/manifest.json); measured report: [`report.json`](../data/abel-tasman-avif/report.json).')
    if '## Measured results' in s:
        start=s.index('## Measured results')
        end=s.index('## Output contract')
        s=s[:start]+s[end:]
    s=s.replace('## Output contract',text+'## Output contract')
    doc.write_text(s)
    save(DATA/'work/status.json',dict(stage='complete',source_bytes=r['source_bytes'],
         avif_plus_index_bytes=total,coverage_fraction=r['coverage_fraction'],tile_count=r['tile_count']))

if __name__=='__main__':
    main()
