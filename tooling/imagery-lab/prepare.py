"""Pin retained originals, construct scene arrays, and write lossless references."""
import sys
import time
import numpy as np
import rasterio
from PIL import Image
from lab import ROOT, OLD, WORK, PUBLIC, SCENES, save, sha
sys.path.insert(0, str(ROOT / 'tooling/avif-benchmark'))
from raster import reference


def half(a):
    """Premultiplied 2x2 area mean; conservative binary support, round half up."""
    h, w = a.shape[:2]
    groups = a.reshape(h//2, 2, w//2, 2, 4).astype(np.uint32)
    weights = groups[..., 3]
    sums = weights.sum(axis=(1, 3))
    rgb = (groups[..., :3]*weights[..., None]).sum(axis=(1, 3))
    out = np.zeros((h//2, w//2, 4), dtype=np.uint8)
    out[..., :3] = ((rgb+sums[..., None]//2)//np.maximum(sums[..., None], 1)).astype(np.uint8)
    out[..., 3] = weights.min(axis=(1, 3))
    out[out[..., 3] == 0, :3] = 0
    return out


def main():
    import json
    started = time.perf_counter()
    selection = json.loads((OLD/'provenance/selection.json').read_text())
    assert len(selection['sources']) == 54
    for s in selection['sources']:
        p = OLD/'sources'/f"{s['id']}.tiff"
        assert p.stat().st_size == s['bytes'] and sha(p) == s['sha256'], s['id']
    print('Verified all 54 pinned COG hashes', flush=True)
    source_check_s = time.perf_counter()-started
    manifest, refs = [], []
    with rasterio.Env(GDAL_CACHEMAX=64*1024*1024):
        for scene in SCENES:
            b = scene['boundsNztm']
            assert b[2]-b[0] == b[3]-b[1] == 1024 and all(v/.25 == round(v/.25) for v in b)
            a, mask, contributors = reference(b, 4096, clip=True)
            assert np.isin(a[..., 3], [0, 255]).all()
            valid = int(np.count_nonzero(a[..., 3]))
            assert valid == int(mask.sum()), 'Source nodata inside park'
            arrays = []
            for r, pixels in [(.25, a), (.5, half(a))]:
                path = WORK/f"{scene['id']}-{r}.npy"
                np.save(path, pixels)
                arrays.append(dict(resolutionM=r, sha256=sha(path),
                                   validPixels=int(np.count_nonzero(pixels[..., 3]))))
            for y in range(8):
                for x in range(8):
                    p = PUBLIC/f"assets/reference/{scene['id']}/{x}-{y}.png"
                    p.parent.mkdir(parents=True, exist_ok=True)
                    Image.fromarray(a[y*512:(y+1)*512, x*512:(x+1)*512]).save(p)
                    refs.append(dict(path=str(p.relative_to(PUBLIC)), bytes=p.stat().st_size, sha256=sha(p)))
            manifest.append(scene | dict(widthM=1024, heightM=1024, nativeResolutionM=.25,
                nativeWidth=4096, nativeHeight=4096, nativeValidPixels=valid,
                parkMaskPixels=int(mask.sum()), missingSourcePixels=0,
                validAreaKm2=valid*.25**2/1e6, sourceIds=contributors, arrays=arrays,
                reference=dict(tileSize=512, columns=8, rows=8,
                               urlTemplate=f"assets/reference/{scene['id']}/{{x}}-{{y}}.png")))
            print(scene['id'], valid, 'valid native pixels', flush=True)
    save(WORK/'prepared.json', dict(sections=manifest, references=refs,
         selectionSha256=sha(OLD/'provenance/selection.json'),
         boundarySha256=sha(OLD/'provenance/boundary-nztm.geojson'),
         sourceHashVerificationS=source_check_s, preparationWallS=time.perf_counter()-started))


if __name__ == '__main__':
    main()
