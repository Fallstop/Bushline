"""Extract identical native-scale positions from the actual park-wide output."""
import json
import math
import numpy as np
from PIL import Image
from common import DATA, save
from raster import reference, tile_bounds, SPAN, RES
from encode import path_for


def decoded_crop(bounds,size):
    left,bottom,right,top=bounds
    out=np.zeros((size,size,4),dtype=np.uint8)
    for x in range(math.floor(left/SPAN),math.ceil(right/SPAN)):
        for y in range(math.floor(bottom/SPAN),math.ceil(top/SPAN)):
            p=path_for(0,x,y)
            if not p.exists():
                continue
            l,b,r,t=tile_bounds(x,y)
            ll,bb,rr,tt=max(left,l),max(bottom,b),min(right,r),min(top,t)
            if ll>=rr or bb>=tt:
                continue
            with Image.open(p) as im:
                a=np.asarray(im.convert('RGBA'))
            srcx,srcy=round((ll-l)/RES),round((t-tt)/RES)
            dstx,dsty=round((ll-left)/RES),round((top-tt)/RES)
            width,height=round((rr-ll)/RES),round((tt-bb)/RES)
            out[dsty:dsty+height,dstx:dstx+width]=a[srcy:srcy+height,srcx:srcx+width]
    return out


def main():
    pilot=json.loads((DATA/'provenance/pilot.json').read_text())
    rows=[]
    for r in pilot['records']:
        if r['quality']!=35:
            continue
        bounds=r['bounds_nztm']
        a,_,_=reference(bounds,256)
        b=decoded_crop(bounds,256)
        assert np.array_equal(a[:,:,3],b[:,:,3])
        Image.fromarray(a).save(DATA/'pairs'/f"{r['name']}-park-original.png")
        Image.fromarray(b).save(DATA/'pairs'/f"{r['name']}-park-decoded.png")
        mask=a[:,:,3]>0
        error=a[:,:,:3][mask].astype(float)-b[:,:,:3][mask]
        rows.append(dict(name=r['name'],bounds_nztm=bounds,resolution_m=RES,
             valid_pixels=int(mask.sum()),rgb_rmse=float(np.sqrt(np.mean(error**2))),
             rgb_mae=float(np.abs(error).mean()),alpha_exact=True))
    save(DATA/'provenance/final-pairs.json',rows)

if __name__=='__main__':
    main()
