"""Stream native NZTM tiles, verify each AVIF, and checkpoint reusable results."""
import argparse
import hashlib
import json
import math
import os
import resource
import time
from concurrent.futures import ProcessPoolExecutor
from functools import lru_cache
from pathlib import Path
import numpy as np
from PIL import Image, features, _avif, AvifImagePlugin
import rasterio
from shapely.geometry import box
from common import DATA, save, sha
from raster import SIZE, SPAN, park, reference, tile_bounds

OPTIONS = dict(quality=35, speed=8, subsampling='4:2:0', max_threads=1,
               codec='aom', range='full', advanced={'a:lossless':'1'}, autotiling=False, tile_rows=0, tile_cols=0)
Image.MAX_IMAGE_PIXELS = None
AvifImagePlugin.DEFAULT_MAX_THREADS = 1
AvifImagePlugin.DECODE_CODEC_CHOICE = 'dav1d'


@lru_cache(maxsize=1)
def identity():
    files=[DATA/'provenance/boundary-nztm.geojson', DATA/'provenance/selection.json',
           Path(__file__), Path(__file__).with_name('raster.py'),
           Path(__file__).parents[1]/'maps/uv.lock']
    payload=dict(files={str(p.name):sha(p) for p in files}, options=OPTIONS,
                 pillow=Image.__version__, avif=_avif.libavif_version,
                 codecs=_avif.codec_versions(), rasterio=rasterio.__version__)
    return hashlib.sha256(json.dumps(payload,sort_keys=True).encode()).hexdigest()


def path_for(level,x,y):
    return DATA/'tiles'/str(level)/str(x)/f'{y}.avif'


def encode_array(a,path):
    path.parent.mkdir(parents=True,exist_ok=True)
    start=time.perf_counter()
    tmp=path.with_suffix('.tmp')
    Image.fromarray(a).save(tmp,format='AVIF',**OPTIONS)
    encoded=time.perf_counter()-start
    start=time.perf_counter()
    with Image.open(tmp) as im:
        decoded=np.asarray(im.convert('RGBA'))
    decoding=time.perf_counter()-start
    assert decoded.shape==a.shape
    assert np.array_equal(decoded[:,:,3],a[:,:,3]), 'Alpha changed'
    tmp.replace(path)
    return dict(bytes=path.stat().st_size,sha256=sha(path),encode_s=encoded,
                decode_s=decoding,valid_pixels=int(np.count_nonzero(a[:,:,3])),
                alpha_sha256=hashlib.sha256(a[:,:,3].tobytes()).hexdigest())


def work(job):
    level,x,y=job
    path=path_for(*job)
    checkpoint=DATA/'work/tiles'/str(level)/str(x)/f'{y}.json'
    if checkpoint.exists():
        old=json.loads(checkpoint.read_text())
        assert old['options']==OPTIONS and old['build_identity']==identity()
        if old['bytes']:
            assert path.exists() and path.stat().st_size==old['bytes'] and sha(path)==old['sha256']
        return old
    start=time.perf_counter()
    if level==0:
        with rasterio.Env(GDAL_CACHEMAX=64*1024*1024):
            a,mask,contributors=reference(tile_bounds(x,y))
        park_pixels=int(mask.sum())
        assert np.all((a[:,:,3]==0)|(a[:,:,3]==255)), 'Nonbinary native alpha requires separate coverage accounting'
    else:
        a=np.zeros((SIZE,SIZE,4),dtype=np.uint8)
        for dx in range(2):
            for dy in range(2):
                child=path_for(level-1,x*2+dx,y*2+dy)
                if not child.exists():
                    continue
                with Image.open(child) as im:
                    rgba=im.convert('RGBA')
                    source=np.asarray(rgba)
                    small=np.asarray(rgba.resize((SIZE//2,SIZE//2),Image.Resampling.BOX)).copy()
                # Conservative support prevents lower levels from filling narrow holes.
                small[:,:,3]=source[:,:,3].reshape(SIZE//2,2,SIZE//2,2).min(axis=(1,3))
                small[small[:,:,3]==0,:3]=0
                row=(1-dy)*SIZE//2
                a[row:row+SIZE//2,dx*SIZE//2:(dx+1)*SIZE//2]=small
        park_pixels=None
        contributors=[]
    result=dict(level=level,x=x,y=y,options=OPTIONS,build_identity=identity(),park_pixels=park_pixels,
                source_ids=contributors,bounds_nztm=list(tile_bounds(x,y,level)))
    if a[:,:,3].any():
        result.update(encode_array(a,path))
    else:
        result.update(bytes=0,valid_pixels=0)
    result.update(elapsed_s=time.perf_counter()-start,
                  worker_peak_rss_kib=resource.getrusage(resource.RUSAGE_SELF).ru_maxrss)
    save(checkpoint,result)
    return result


def main():
    p=argparse.ArgumentParser()
    p.add_argument('--workers',type=int,default=4)
    p.add_argument('--levels',type=int,default=8)
    args=p.parse_args()
    assert 1<=args.workers<=8 and 1<=args.levels<=8
    started=time.time()
    bounds=park().bounds
    jobs=[(0,x,y) for x in range(math.floor(bounds[0]/SPAN),math.ceil(bounds[2]/SPAN))
          for y in range(math.floor(bounds[1]/SPAN),math.ceil(bounds[3]/SPAN))
          if park().intersects(box(*tile_bounds(x,y)))]
    all_results=[]
    with ProcessPoolExecutor(max_workers=args.workers) as pool:
        for level in range(args.levels):
            result=[]
            for n,r in enumerate(pool.map(work,jobs,chunksize=1)):
                result.append(r)
                if n%50==0:
                    save(DATA/'work/status.json',dict(stage='encode',level=level,done=n+1,
                         total=len(jobs),elapsed_s=time.time()-started))
                    print(level,n+1,'/',len(jobs),'elapsed',round(time.time()-started),flush=True)
            all_results.extend(result)
            jobs=sorted({(level+1,r['x']//2,r['y']//2) for r in result if r['bytes']})
    save(DATA/'work/index.json',all_results)
    run_path=DATA/'work/encode-run.json'
    if run_path.exists():
        run_path=DATA/'work/encode-latest-reuse-run.json'
    save(run_path,dict(start=started,elapsed_s=time.time()-started,
         workers=args.workers,options=OPTIONS,bit_depth=8,decoder_threads=1,decoder='dav1d',python=os.sys.version,
         pillow=Image.__version__,libavif=features.version('avif'),rasterio=rasterio.__version__,
         gdal=rasterio.__gdal_version__,numpy=np.__version__,codecs=_avif.codec_versions(),
         identity=identity()))
    print('COMPLETE',time.time()-started,flush=True)

if __name__=='__main__':
    main()
