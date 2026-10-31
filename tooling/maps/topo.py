"""Local crop/warp/PNG MBTiles conversion using a digest-pinned official GDAL image."""
import json
import os
from shapely.geometry import box, mapping, shape
from shapely.ops import unary_union
import rasterio
from rasterio.features import shapes
from rasterio.warp import transform_geom
from common import BBOX, DATA, PMTILES, dump, fetch, run, sha

IMAGE = "ghcr.io/osgeo/gdal@sha256:dab1ba40a7e1bae196db8ce29263f53478f24068eb07e6bb8ac3b2b8000dd9d0"
URL = "https://static.topo.linz.govt.nz/maps/topo50/geotiff/BP25_GeoTifv1-05.tif"


def gdal(*args):
    return run("docker", "run", "--rm", "--pull=never", "--network=none",
               "--user", f"{os.getuid()}:{os.getgid()}", "-v", f"{DATA}:/data", IMAGE, *args)


def main():
    source = fetch(URL, DATA / "raw/BP25_GeoTifv1-05.tif", 144699048,
                   expected_sha="e913e4275071e7e7a79ff10ddf6c3922391cfb1d458dfb68abe10b09ec4db7bb")
    info = json.loads(gdal("gdalinfo", "-json", "/data/raw/" + source.name))
    dump(DATA / "provenance/topo-source-gdalinfo.json", info)
    dump(DATA / "work/cutline.geojson", {"type":"FeatureCollection", "features":[{
        "type":"Feature", "properties":{}, "geometry":mapping(box(*BBOX))}]})
    output = DATA / "work/topo.pmtiles"
    if not output.exists():
        # EPSG:2193 is explicit: old GeoTIFF WKT labels its NZGD2000 datum as 'unnamed'.
        print(gdal("gdalwarp", "-overwrite", "-s_srs", "EPSG:2193", "-t_srs", "EPSG:3857",
              "-te_srs", "EPSG:4326", "-te", *map(str, BBOX),
              "-tr", "4.777314267823516", "4.777314267823516", "-r", "bilinear",
              "-cutline", "/data/work/cutline.geojson", "-dstalpha",
              "-of", "MBTiles", "-co", "TILE_FORMAT=PNG", "-co", "ZOOM_LEVEL_STRATEGY=AUTO",
              "/data/raw/" + source.name, "/data/work/topo.mbtiles"), flush=True)
        print(gdal("gdaladdo", "-r", "average", "/data/work/topo.mbtiles", "2", "4", "8", "16", "32"), flush=True)
        print(run(PMTILES, "convert", DATA / "work/topo.mbtiles", output), flush=True)
    header = json.loads(run(PMTILES, "show", output, "--header-json"))
    header["center"] = [173.05, -40.97, 13]
    dump(DATA / "work/topo-header.json", header)
    run(PMTILES, "edit", output, "--header-json=" + str(DATA / "work/topo-header.json"))
    # Alpha is the valid-data mask, not the requested rectangle or white-pixel heuristics.
    with rasterio.open(DATA / "work/topo.mbtiles") as raster:
        mask = raster.read(4)
        valid = mask > 0
        polygons = [shape(transform_geom(raster.crs, "EPSG:4326", geom))
                    for geom, val in shapes(valid.astype("uint8"), mask=valid, transform=raster.transform) if val]
        footprint = unary_union(polygons).intersection(box(*BBOX))
        coverage = {"validCoverage": mapping(footprint), "validPixelCount": int(valid.sum()),
                    "totalPixelCount": int(valid.size), "mask": "PNG alpha > 0; per-zoom alpha authoritative",
                    "edgeToleranceMetresAtMaxZoom": 4.78, "edgePolicy": "At lower zooms alpha resampling can extend at most one pixel; use manifest coverage as the supported area", "crs": "EPSG:3857", "sourceCrs": "EPSG:2193"}
    receipt = json.loads(source.with_suffix('.tif.receipt.json').read_text())
    dump(DATA / "provenance/topo-processing.json", {
        "image": IMAGE, "gdalVersion": gdal("gdalinfo", "--version").strip(),
        "sourceSha256": sha(source), "sourceBytes": source.stat().st_size,
        "sourceEdition": "BP25 GeoTif v1-05", "sourceDate": receipt['headers'].get('Last-Modified'),
        "sourceDateMeaning": "HTTP last modified, not survey date", "acquiredAt": receipt['acquiredAt'],
        "sourceUrl": URL, "coverage": coverage,
        "changes": "Crop, NZTM to Web Mercator, bilinear resampling, PNG RGBA, average overviews z11-15 (GDAL omitted factor 32)"})
    (DATA / "provenance/topo-verify.txt").write_text(run(PMTILES, "verify", output))


if __name__ == "__main__":
    main()
