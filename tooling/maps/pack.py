"""Publish a local-only v1 manifest and retain acquisition/index evidence."""
import importlib.metadata
import json
import platform
from pmtiles.reader import MemorySource, Reader, all_tiles
from shapely.geometry import box, mapping
from common import BBOX, DATA, PMTILES, ROOT, dump, now, object_file, run, sha


def read(name):
    return json.loads((DATA / name).read_text())


def archive(kind):
    path = DATA / f"work/{kind}.pmtiles"
    blob = MemorySource(path.read_bytes())
    reader = Reader(blob)
    metadata = reader.metadata()
    dump(DATA / f"provenance/{kind}-metadata.json", metadata)
    header = json.loads(run(PMTILES, "show", path, "--header-json"))
    dump(DATA / f"provenance/{kind}-header.json", header)
    tiles = [list(zxy) for zxy, _ in all_tiles(blob)]
    dump(DATA / f"provenance/{kind}-tile-inventory.json", tiles)
    return {"id": kind, **object_file(path), "format": "pmtiles", "archiveVersion": 3,
            "codec": header['tile_type'], "tileCompression": header['tile_compression'],
            "minZoom": header['minzoom'], "maxZoom": header['maxzoom'],
            "tileSize": 256 if kind == 'topo' else None,
            "bbox": BBOX, "archiveBounds": header['bounds'], "tileCount": len(tiles),
            "tileInventoryPath": f"data/anchorage/provenance/{kind}-tile-inventory.json"}


def main():
    vector, topo = archive("vector"), archive("topo")
    metadata = read("provenance/vector-metadata.json")
    selected = read("provenance/protomaps-selected.json")
    processing = read("provenance/topo-processing.json")
    vector.update({"schema": "protomaps-basemap-v4", "schemaVersion": metadata['version'],
                   "sourceLayers": [v['id'] for v in metadata['vector_layers']],
                   "sourceIds": ["protomaps", "osm", "natural-earth"],
                   "coverage": {"validCoverage": mapping(box(*BBOX)),
                                "type": "tile-index", "completeRoute": False,
                                "note": "Whole intersecting tiles, not feature clipping. Low zoom tiles extend outside bbox; only bbox is promised. Index coverage is not surveyed feature completeness."}})
    topo.update({"schema": "raster-rgba", "sourceIds": ["linz-bp25"], "coverage": processing['coverage']})
    components = [vector, topo]
    sources = [
        {"id":"protomaps", "url":selected['url'], "buildDate":"2026-10-31", "version":selected['version'],
         "acquiredAt": min(read_receipt(p)['acquiredAt'] for p in (DATA/'raw/ranges').glob('*.receipt.json')),
         "licence":"ODbL-1.0 Produced Work", "licenceUrl":"https://opendatacommons.org/licenses/odbl/1-0/",
         "attribution":"Protomaps basemap; © OpenStreetMap contributors", "changes":"Bounded z0–14 tile extraction",
         "catalogueRecordPath":"data/anchorage/provenance/protomaps-selected.json"},
        {"id":"osm", "url":"https://www.openstreetmap.org/copyright", "licence":"ODbL-1.0",
         "licenceUrl":"https://opendatacommons.org/licenses/odbl/1-0/", "attribution":"© OpenStreetMap contributors",
         "sourceDate":metadata['planetiler:osm:osmosisreplicationtime'], "sourceDateMeaning":"OSM replication timestamp"},
        {"id":"natural-earth", "url":"https://www.naturalearthdata.com/about/terms-of-use/",
         "licence":"Public domain", "attribution":"Natural Earth", "sourceDate":None,
         "sourceDateMeaning":"Version not identified by upstream archive metadata"},
        {"id":"linz-bp25", "url":processing['sourceUrl'], "licence":"CC-BY-4.0",
         "licenceUrl":"https://creativecommons.org/licenses/by/4.0/", "sourceEdition":processing['sourceEdition'],
         "sourceDate":processing['sourceDate'], "sourceDateMeaning":processing['sourceDateMeaning'],
         "acquiredAt":processing['acquiredAt'], "sourceSha256":processing['sourceSha256'],
         "attribution":"Sourced from the LINZ Data Service; licensed by Toitū Te Whenua Land Information New Zealand for reuse under CC BY 4.0",
         "changes":processing['changes'], "sourceLegend":"https://www.linz.govt.nz/products-services/maps/new-zealand-topographic-maps/topo50-map-chooser/topo50-map-bp25-motueka"}]
    for kind in ('tracks', 'huts'):
        snapshot = read(f'provenance/doc-{kind}-snapshot.json')
        components.append({"id":f'doc-{kind}', **object_file(DATA/f'work/doc-{kind}.geojson'),
            "format":"geojson", "schema":"bushline-doc-asset-v1", "bbox":BBOX,
            "sourceIds":[f'doc-{kind}'], "featureCount":snapshot['count'],
            "coverage":{"type":"individual-feature-geometries", "spatialFilterBbox":BBOX,
                        "completeRoute":False, "completeAreaCoverage":False,
                        "note":"Only returned source assets, individually clipped; no interpolated connections or inferred area coverage."}})
        sources.append({"id":f'doc-{kind}', "url":snapshot['sourceUrl'],
            "itemUrl":f"https://www.arcgis.com/sharing/rest/content/items/{snapshot['itemId']}?f=pjson",
            "sourceDateEpochMs":snapshot['sourceLastEditEpochMs'], "sourceDateMeaning":"Service data edit time, not inspection date",
            "acquiredAt":snapshot['acquiredAt'], "licence":"CC-BY-4.0",
            "licenceUrl":"https://creativecommons.org/licenses/by/4.0/",
            "attribution":"© Crown copyright, Department of Conservation (NZ), CC BY 4.0",
            "licenceCaveat":"Explicit 4.0 text/link retained alongside legacy 3.0 badge in original metadata; reconcile with DOC before public release.",
            "changes":snapshot['modification']})
    source_metadata = DATA/'work/source-provenance.json'
    dump(source_metadata, {
        "vectorMetadata":metadata, "selectedBuild":selected, "topoProcessing":processing,
        "doc":{kind:{"item":read(f'provenance/doc-{kind}-item.json'),
                     "snapshot":read(f'provenance/doc-{kind}-snapshot.json')}
               for kind in ('tracks','huts')}})
    components.append({"id":"source-provenance", **object_file(source_metadata),
                       "format":"json", "sourceIds":[s['id'] for s in sources]})
    notices = DATA / 'work/ATTRIBUTION.txt'
    notices.write_text("Anchorage partial integration coverage — not a complete Abel Tasman Coast Track.\n\n" +
        '\n\n'.join(f"{s['attribution']}\n{s['licence']}\n{s['url']}\n{s.get('changes','')}" for s in sources) +
        '\n\nOriginal archive metadata and DOC licence records are retained in provenance/.\n' +
        '\n\n'.join(p.read_text() for p in sorted((DATA/'provenance/notices').glob('*.txt'))))
    components.append({"id":"attribution", **object_file(notices), "format":"text", "sourceIds":[s['id'] for s in sources]})
    manifest = {"manifestVersion":1, "packId":"nz-abel-anchorage-v1", "revision":"2026-11-01-fixture-1",
        "coverageLabel":"Partial integration coverage around Anchorage; NOT the complete Abel Tasman Coast Track",
        "bbox":BBOX, "routeComplete":False, "integrationReady":False,
        "readiness":"Data artifacts verified; native offline rendering and style dependencies pending",
        "components":components, "totalComponentBytes":sum(c['bytes'] for c in components), "sources":sources,
        "dependencies":{"status":"missing", "required":["Matching Protomaps v4 style JSON", "Locally licensed glyph ranges including Māori macrons", "Local sprite JSON/PNG used by style"],
                        "components":[], "owner":"native implementation; no style/glyph/sprite design in this fixture"},
        "compatibility":{"format":"PMTiles v3", "nativeAndroidPmtilesSince":"11.7.0", "exactRendererTested":None},
        "missingCoverage":["Full Abel Tasman Coast Track", "Routing graph and validated itinerary", "Imagery", "DEM/elevation", "Live alerts or booking status", "Photos"],
        "delivery":{"mode":"local-files", "pathBase":"repository-root", "hosted":False}}
    assert manifest['totalComponentBytes'] < 50*1024**2
    dump(DATA/'manifest.json', manifest)
    dump(DATA / "provenance/transfer-budget.json", read("work/transfer-budget.json"))
    dump(DATA/'provenance/python-tools.json', {"python":platform.python_version(),
         "dependencies":{d.metadata['Name']:d.version for d in importlib.metadata.distributions()},
         "lockSha256":sha(ROOT/'tooling/maps/uv.lock')})
    inventory = []
    for folder in ('raw','provenance'):
        for path in sorted((DATA/folder).rglob('*')):
            if path.is_file() and path.name != 'inventory.json':
                inventory.append({"path":str(path.relative_to(ROOT)), "bytes":path.stat().st_size, "sha256":sha(path)})
    dump(DATA/'provenance/inventory.json', inventory)
    print(json.dumps({c['id']:c['bytes'] for c in components}, indent=2))


def read_receipt(path):
    return json.loads(path.read_text())


if __name__ == '__main__':
    main()
