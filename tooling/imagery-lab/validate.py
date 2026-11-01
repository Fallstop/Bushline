"""Independent public inventory, source alignment, decoded pixels and total audit."""
import hashlib
import json
import math
import sys
import time
from pathlib import Path
import numpy as np
from PIL import Image
import rasterio
from lab import ROOT, PUBLIC, WORK, OLD, sha, save
from codec import check_file
sys.path.insert(0, str(ROOT/'tooling/avif-benchmark'))
from raster import reference


def payload_size(path, codec):
    raw = path.read_bytes()
    pos, total = (0 if codec == 'avif' else 12), 0
    while pos < len(raw):
        if codec == 'avif':
            length = int.from_bytes(raw[pos:pos+4], 'big')
            kind, header = raw[pos+4:pos+8], 8
            if length == 1:
                header, length = 16, int.from_bytes(raw[pos+8:pos+16], 'big')
            if length == 0:
                length = len(raw)-pos
            if kind == b'mdat':
                total += length-header
            pos += length
        else:
            kind = raw[pos:pos+4]
            length = int.from_bytes(raw[pos+4:pos+8], 'little')
            if kind in [b'VP8 ', b'VP8L', b'ALPH']:
                total += length
            pos += 8+length+(length & 1)
    assert pos == len(raw)
    return total


def native_check(section):
    b = section['boundsNztm']
    a, mask, _ = reference(b, 4096)
    stored = np.load(WORK/f"{section['id']}-0.25.npy", mmap_mode='r')
    np.testing.assert_array_equal(a, stored)
    assert int(mask.sum()) == section['nativeValidPixels'] == int((a[..., 3] > 0).sum())
    # Independently form four offset samples, avoiding the preparation reshape logic.
    alpha = np.minimum.reduce([a[y::2, x::2, 3] for y in range(2) for x in range(2)])
    rgb = sum(a[y::2, x::2, :3].astype(np.uint16) for y in range(2) for x in range(2))
    small = np.zeros((2048, 2048, 4), dtype=np.uint8)
    small[..., :3] = (rgb+2)//4
    small[..., 3] = alpha
    small[alpha == 0, :3] = 0
    np.testing.assert_array_equal(small, np.load(WORK/f"{section['id']}-0.5.npy"))
    # Separate windows across scene and COG seams must agree with the full mosaic.
    for x, y in [(0, 0), (1792, 1792), (3584, 3584)]:
        bounds = (b[0]+x*.25, b[3]-(y+512)*.25, b[0]+(x+512)*.25, b[3]-y*.25)
        tile, _, _ = reference(bounds, 512)
        np.testing.assert_array_equal(tile, a[y:y+512, x:x+512])
    for y in range(8):
        for x in range(8):
            p = PUBLIC/f"assets/reference/{section['id']}/{x}-{y}.png"
            np.testing.assert_array_equal(np.array(Image.open(p)), a[y*512:(y+1)*512, x*512:(x+1)*512])


def main():
    started = time.perf_counter()
    doc = json.loads((PUBLIC/'benchmark.json').read_text())
    prepared = json.loads((WORK/'prepared.json').read_text())
    assert sha(OLD/'provenance/selection.json') == prepared['selectionSha256']
    assert sha(OLD/'provenance/boundary-nztm.geojson') == prepared['boundarySha256']
    selected = json.loads((OLD/'provenance/selection.json').read_text())['sources']
    for s in selected:
        p = OLD/'sources'/f"{s['id']}.tiff"
        assert p.stat().st_size == s['bytes'] and sha(p) == s['sha256']
    inventory = json.loads((PUBLIC/'assets/inventory.json').read_text())['files']
    assert len(inventory) == len({r['path'] for r in inventory})
    for r in inventory:
        assert not Path(r['path']).is_absolute() and '..' not in Path(r['path']).parts
        check_file(PUBLIC/r['path'], r)
    actual = {str(p.relative_to(PUBLIC)) for p in PUBLIC.rglob('*') if p.is_file()}
    assert actual == {r['path'] for r in inventory} | {'benchmark.json', 'assets/inventory.json'}
    assert len(actual) < 20000
    assert max((PUBLIC/p).stat().st_size for p in actual) < 25*1024**2
    text = (PUBLIC/'benchmark.json').read_text()+(PUBLIC/'assets/inventory.json').read_text()
    assert all(v not in text for v in ('/home/', '/tmp/', 'receipt', 'file://'))
    assert len(doc['modes']) == 94 and sum(m['group'] == 'core' for m in doc['modes']) == 88
    result_map = {(r['sectionId'], r['modeId']): r for r in doc['results']}
    assert len(result_map) == len(doc['results']) == 282
    expected_assets, measured_bytes, measured_overhead = set(), 0, 0
    with rasterio.Env(GDAL_CACHEMAX=64*1024*1024):
        for section in doc['sections']:
            native_check(section)
            sid = section['id']
            expected_assets.update(f'assets/reference/{sid}/{x}-{y}.png' for y in range(8) for x in range(8))
            for mode in doc['modes']:
                m, size = mode['id'], mode['tileSize']
                a = np.load(WORK/f"{sid}-{mode['resolutionM']}.npy", mmap_mode='r')
                n = a.shape[0]//size
                count, size_bytes, overhead_bytes, valid, sse, sae = 0, 0, 0, 0, 0, 0
                for y in range(n):
                    for x in range(n):
                        rel = f"assets/encoded/{sid}/{m}/{x}-{y}.{mode['extension']}"
                        expected_assets.add(rel)
                        p = PUBLIC/rel
                        source = a[y*size:(y+1)*size, x*size:(x+1)*size]
                        with Image.open(p) as im:
                            pixels = np.array(im.convert('RGBA'))
                        assert pixels.shape == source.shape
                        np.testing.assert_array_equal(pixels[..., 3], source[..., 3])
                        good = source[..., 3] != 0
                        difference = source[..., :3][good].astype(np.int64)-pixels[..., :3][good].astype(np.int64)
                        sse += int((difference*difference).sum())
                        sae += int(np.abs(difference).sum())
                        valid += int(good.sum())
                        size_bytes += p.stat().st_size
                        overhead_bytes += p.stat().st_size-payload_size(p, mode['codec'])
                        count += 1
                r = result_map[sid, m]
                for key, value in dict(tileCount=count, bytes=size_bytes, containerOverheadBytes=overhead_bytes,
                                       validPixels=valid, rgbSquaredError=sse, rgbAbsoluteError=sae).items():
                    assert r[key] == value, (sid, m, key)
                assert math.isclose(r['rgbRmse'], math.sqrt(sse/(3*valid)), rel_tol=1e-12)
                assert math.isclose(r['validAreaKm2'], valid*mode['resolutionM']**2/1e6)
                measured_bytes += size_bytes
                measured_overhead += overhead_bytes
            print('Validated', sid, flush=True)
    assert expected_assets == {r['path'] for r in inventory}
    for e in doc['estimates']:
        rows = [r for r in doc['results'] if r['modeId'] == e['modeId']]
        mapping = dict(bytes='bytes', containerOverheadBytes='containerOverheadBytes',
                       mediaPayloadBytes='mediaPayloadBytes', processingSeconds='wallS',
                       encodeTaskSeconds='encodeSumS', decodeTaskSeconds='decodeSumS', tileCount='tileCount')
        area = sum(r['validAreaKm2'] for r in rows)
        assert math.isclose(area, e['sampledValidAreaKm2'])
        for key, field in mapping.items():
            rates = dict(central=sum(r[field] for r in rows)/area,
                         min=min(r[field]/r['validAreaKm2'] for r in rows),
                         max=max(r[field]/r['validAreaKm2'] for r in rows))
            for target, target_area in [('park', 235.615549), ('national', 268000)]:
                assert e[target]['areaKm2'] == target_area
                for statistic, value in rates.items():
                    assert math.isclose(e[target][key][statistic], value*target_area, rel_tol=1e-12)
    summary = dict(validated=True, wallS=time.perf_counter()-started,
        publicFiles=len(actual), publicBytes=sum((PUBLIC/p).stat().st_size for p in actual),
        largestFileBytes=max((PUBLIC/p).stat().st_size for p in actual),
        encodedTiles=14205, encodedBytes=measured_bytes, containerOverheadBytes=measured_overhead,
        referenceTiles=192, referenceBytes=sum(r['bytes'] for r in inventory if r['path'].endswith('.png')),
        benchmarkSha256=sha(PUBLIC/'benchmark.json'), inventorySha256=sha(PUBLIC/'assets/inventory.json'))
    save(WORK/'validation.json', summary)
    print(json.dumps(summary, indent=2))


if __name__ == '__main__':
    main()
