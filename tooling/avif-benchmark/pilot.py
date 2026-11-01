"""Compare native reference crops at identical positions and scale."""
import json
import time
import hashlib
import numpy as np
from PIL import Image
from common import DATA, save, sha
from encode import OPTIONS


def main():
    source=DATA/'pairs/anchorage-context-original.png'
    meta=json.loads((DATA/'provenance/pilot-source.json').read_text())
    if not source.exists():
        from raster import reference
        a,_,_=reference(meta['boundsNztm'],800,clip=False)
        source.parent.mkdir(parents=True,exist_ok=True)
        Image.fromarray(a).save(source)
    im=Image.open(source).convert('RGBA')
    regions={'hut':(0,300,256,556),'forest':(80,530,336,786),
             'coast':(280,30,536,286),'visible-path':(450,310,706,566)}
    records=[]
    for name,rect in regions.items():
        crop=im.crop(rect)
        original=DATA/'pairs'/f'{name}-original.png'
        crop.save(original)
        a=np.asarray(crop)
        for quality in (30,35,40):
            p=DATA/'pairs'/f'{name}-q{quality}.avif'
            t=time.perf_counter()
            crop.save(p,**(OPTIONS|dict(quality=quality)))
            elapsed=time.perf_counter()-t
            t=time.perf_counter()
            with Image.open(p) as decoded:
                b=np.asarray(decoded.convert('RGBA'))
                decoded.save(p.with_suffix('.png'))
            decode=time.perf_counter()-t
            assert np.array_equal(a[:,:,3],b[:,:,3])
            error=a[:,:,:3].astype(float)-b[:,:,:3]
            x0,_,_,y1=meta['boundsNztm']
            records.append(dict(name=name,rect=rect,quality=quality,bytes=p.stat().st_size,
                 original_png_bytes=original.stat().st_size,encode_s=elapsed,
                 decode_and_png_save_s=decode,rgb_rmse=float(np.sqrt(np.mean(error**2))),
                 rgb_mae=float(np.abs(error).mean()),alpha_exact=True,
                 bounds_nztm=[x0+rect[0]*.25,y1-rect[3]*.25,x0+rect[2]*.25,y1-rect[1]*.25]))
    save(DATA/'provenance/pilot.json',dict(options=OPTIONS,source_sha256=sha(source),
         native_m=0.25,records=records,choice='quality35: intentionally heavy compression; not a matched-quality codec comparison'))

if __name__=='__main__':
    main()
