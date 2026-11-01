"""Read native, aligned source pixels and apply the exact DOC park mask."""
import json
from functools import lru_cache
import numpy as np
import rasterio
from rasterio.features import rasterize
from rasterio.transform import from_origin
from rasterio.windows import from_bounds, Window
from shapely.geometry import shape, box, mapping
from shapely.ops import unary_union
from common import DATA

SIZE = 1024
RES = 0.25
SPAN = SIZE * RES


@lru_cache(maxsize=1)
def park():
    b = json.loads((DATA/'provenance/boundary-nztm.geojson').read_text())
    return unary_union([shape(f['geometry']) for f in b['features']])


@lru_cache(maxsize=1)
def sources():
    selected = json.loads((DATA/'provenance/selection.json').read_text())['sources']
    result = []
    for s in sorted(selected, key=lambda x: x['id']):
        with rasterio.open(DATA/'sources'/f"{s['id']}.tiff") as ds:
            assert ds.crs.to_epsg() == 2193 and ds.res == (RES, RES)
            assert ds.count == 4 and ds.dtypes == ('uint8',)*4
            assert ds.transform.b == ds.transform.d == 0
            assert all(abs(v/RES-round(v/RES))<1e-6 for v in (ds.bounds.left, ds.bounds.top))
            result.append((s['id'], ds.bounds))
    return result


@lru_cache(maxsize=12)
def opened(name):
    return rasterio.open(DATA/'sources'/f'{name}.tiff')


def reference(bounds, size=SIZE, clip=True):
    left,bottom,right,top = bounds
    assert abs((right-left)/size-RES)<1e-8 and abs((top-bottom)/size-RES)<1e-8
    transform = from_origin(left, top, RES, RES)
    out = np.zeros((size,size,4), dtype=np.uint8)
    contributors = []
    for name,b in sources():
        l,bt,r,t = max(left,b.left),max(bottom,b.bottom),min(right,b.right),min(top,b.top)
        if l>=r or bt>=t:
            continue
        ds=opened(name)
        win=from_bounds(l,bt,r,t,ds.transform).round_offsets().round_lengths()
        a=ds.read(window=win).transpose(1,2,0)
        x,y=round((l-left)/RES),round((top-t)/RES)
        dest=out[y:y+a.shape[0],x:x+a.shape[1]]
        valid=(a[:,:,3]>0)&(dest[:,:,3]==0)
        dest[valid]=a[valid]
        if valid.any():
            contributors.append(name)
    region=park().intersection(box(*bounds))
    mask=rasterize([(mapping(region),1)],out_shape=(size,size),transform=transform,dtype='uint8') if not region.is_empty else np.zeros((size,size),dtype='uint8')
    if clip:
        out[:,:,3]*=mask
        out[out[:,:,3]==0,:3]=0
    return out,mask,contributors


def tile_bounds(x,y,level=0):
    span=SPAN*2**level
    return (x*span,y*span,(x+1)*span,(y+1)*span)
