"""Regression checks for geometry, nodata, seams, codec alpha and cache integrity."""
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
import numpy as np
import rasterio
from rasterio.transform import from_origin
from shapely.geometry import Polygon
import encode
import raster
from common import DATA, save


class Pipeline(unittest.TestCase):
    def test_native_seam_and_holes(self):
        with tempfile.TemporaryDirectory(dir=DATA/'work') as folder:
            paths={}
            sources=[]
            for name,left,color in [('west',0,70),('east',2,180)]:
                path=Path(folder)/f'{name}.tiff'
                a=np.full((4,16,8),color,dtype=np.uint8)
                a[3]=255
                if name=='east':
                    a[3,1:3,1:3]=0
                with rasterio.open(path,'w',driver='GTiff',height=16,width=8,count=4,
                                   dtype='uint8',crs='EPSG:2193',transform=from_origin(left,4,.25,.25)) as ds:
                    ds.write(a)
                paths[name]=rasterio.open(path)
                sources.append((name,paths[name].bounds))
            polygon=Polygon([(0,0),(4,0),(4,4),(0,4)],holes=[[(.5,.5),(1,.5),(1,1),(.5,1)]])
            with patch.object(raster,'sources',return_value=sources),patch.object(raster,'opened',side_effect=paths.get),patch.object(raster,'park',return_value=polygon):
                a,mask,_=raster.reference((0,0,4,4),16)
            self.assertEqual(int(mask.sum()),252)
            self.assertEqual(int(np.count_nonzero(a[:,:,3])),248)
            self.assertTrue(np.all(a[:10,7,0]==70))
            self.assertTrue(np.all(a[:,8,0]==180))
            self.assertTrue(np.all(a[1:3,9:11,3]==0))
            self.assertTrue(np.all(a[12:14,2:4,3]==0))
            for ds in paths.values():
                ds.close()

    def test_lossless_alpha_and_determinism(self):
        rng=np.random.default_rng(42)
        a=rng.integers(0,256,(256,256,4),dtype=np.uint8)
        a[:,:,3]=np.where(a[:,:,3]>120,255,0)
        with tempfile.TemporaryDirectory(dir=DATA/'work') as folder:
            a1=encode.encode_array(a,Path(folder)/'one.avif')
            a2=encode.encode_array(a,Path(folder)/'two.avif')
            self.assertEqual(a1['sha256'],a2['sha256'])
            self.assertEqual(a1['alpha_sha256'],a2['alpha_sha256'])

    def test_overview_orientation_and_conservative_holes(self):
        with tempfile.TemporaryDirectory(dir=DATA/'work') as folder:
            root=Path(folder)
            with patch.object(encode,'DATA',root),patch.object(encode,'identity',return_value='expected'):
                for x,y,color in [(0,0,(180,30,30)),(0,1,(30,180,30)),
                                  (1,0,(30,30,180)),(1,1,(180,180,180))]:
                    a=np.full((1024,1024,4),255,dtype=np.uint8)
                    a[:,:,:3]=color
                    if (x,y)==(0,1):
                        a[200,200,3]=0
                    encode.encode_array(a,encode.path_for(0,x,y))
                result=encode.work((1,0,0))
                from PIL import Image
                b=np.asarray(Image.open(encode.path_for(1,0,0)).convert('RGBA'))
                self.assertEqual(b[100,100,3],0)
                self.assertEqual(b[100,101,3],255)
                self.assertGreater(int(b[50,50,1]),int(b[50,50,0])+100)
                self.assertGreater(int(b[900,50,0]),int(b[900,50,1])+100)
                self.assertGreater(int(b[900,900,2]),int(b[900,900,1])+100)
                self.assertEqual(result,encode.work((1,0,0)))

    def test_corrupt_or_stale_checkpoint_rejected(self):
        with tempfile.TemporaryDirectory(dir=DATA/'work') as folder:
            root=Path(folder)
            with patch.object(encode,'DATA',root),patch.object(encode,'identity',return_value='expected'):
                p=encode.path_for(0,1,2)
                p.parent.mkdir(parents=True)
                p.write_bytes(b'corrupt')
                state=dict(options=encode.OPTIONS,build_identity='expected',bytes=7,sha256='wrong')
                receipt=root/'work/tiles/0/1/2.json'
                save(receipt,state)
                with self.assertRaises(AssertionError):
                    encode.work((0,1,2))
                state.update(build_identity='stale',bytes=0)
                save(receipt,state)
                with self.assertRaises(AssertionError):
                    encode.work((0,1,2))


if __name__=='__main__':
    unittest.main()
