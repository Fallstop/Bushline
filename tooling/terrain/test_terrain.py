"""Offline contracts, coastal holes, source identities and reference decoder checks."""
import gzip
import json
import math
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import numpy as np
from PIL import Image
from pmtiles.reader import Reader, MmapSource, all_tiles
import common
from common import ROOT, DATA, BBOX, sha
from decoder import Grid, checked_bytes
from geoid import Geoid
from inputs import restore


class TerrainTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.manifest = json.loads((DATA/'manifest.json').read_text())
        cls.product = next(p for p in cls.manifest['grids'] if p['id']=='nzvd2016-501-dm')
        cls.grid = Grid(ROOT,cls.product,BBOX)

    def test_objects_and_contract(self):
        for product in self.manifest['grids']:
            grid = Grid(ROOT,product,BBOX)
            valid = sum(grid.post(r,c) is not None for r in range(grid.height) for c in range(grid.width))
            self.assertEqual(valid,product['validPosts'])
            self.assertGreater(valid,0)
            self.assertLess(valid,grid.width*grid.height)
            self.assertLessEqual(product['quantizationMaxAbsMetres'],.050001)
        for product in self.manifest['imagery']+[self.manifest['evidence']]:
            checked_bytes(ROOT,product)
        self.assertFalse(self.manifest['integrationReady'])
        self.assertEqual(self.manifest['heightContract']['profileVerticalCrs'],'EPSG:7839 NZVD2016, metres')

    def test_coordinates_rows_nodata_and_source_values(self):
        data = np.load(DATA/'work/default-grid.npz')
        valid, heights = data['valid'],data['heights']
        for row,col in zip(*np.where(valid)):
            self.assertAlmostEqual(self.grid.post(int(row),int(col)),round(heights[row,col]*10)/10,places=6)
        for row,col in [(0,0),(500,500),(130,110),(280,90),(420,400)]:
            lon = BBOX[0]+col/500*(BBOX[2]-BBOX[0])
            lat = BBOX[1]+row/500*(BBOX[3]-BBOX[1])
            self.assertEqual(self.grid.sample(lon,lat),self.grid.post(row,col))
        self.assertIsNone(self.grid.sample(173.11,-40.97))
        self.assertIsNone(self.grid.sample(173.05,float('nan')))
        self.assertTrue(all(self.grid.post(row,500) is None for row in range(501)))
        # Coastal boundary interpolation fails even when some positive-weight posts are valid.
        cells = valid[:-1,:-1].astype(int)+valid[1:,:-1]+valid[:-1,1:]+valid[1:,1:]
        row,col = np.argwhere((cells>0)&(cells<4))[0]
        self.assertIsNone(self.grid.sample(173+(col+.5)*.0002,-41.02+(row+.5)*.0002))

    def test_geoid_sign_controls_and_frames(self):
        controls = Geoid().controls()
        self.assertEqual(len(controls),16)
        self.assertLess(max(abs(r['residualMetres']) for r in controls),.0031)
        product = next(p for p in self.manifest['grids'] if p['id'].startswith('nzgd2000'))
        candidate = Grid(ROOT,product,BBOX)
        self.assertFalse(product['rendererReady'])
        for row,col in [(100,230),(250,100),(400,150)]:
            h,H = candidate.post(row,col),self.grid.post(row,col)
            if H is not None:
                n = float(Geoid().separation(173+col*.0002,-41.02+row*.0002))
                self.assertAlmostEqual(h-H,n,delta=.100001)
                self.assertGreater(h,H)

    def test_receipts_and_budget(self):
        restore()
        ledger = json.loads((DATA/'provenance/transfers.json').read_text())
        self.assertLessEqual(sum(e['chargedBytes'] for e in ledger['entries']),500*1024**2)
        self.assertEqual(sum(e['receivedBodyBytes'] for e in ledger['entries']),self.manifest['acquisition']['receivedBodyBytes'])
        self.assertTrue(all(e['status']=='complete' for e in ledger['entries']))
        self.assertEqual(ledger['dependencyDownloadBytes'],0)

    def test_reject_missing_malformed_and_changed_receipts(self):
        with tempfile.TemporaryDirectory(dir=DATA/'work') as temp:
            root = Path(temp)
            (root/'raw').mkdir()
            path = root/'raw/test'
            path.write_bytes(b'hello')
            receipt = root/'raw/test.receipt.json'
            with patch.object(common,'DATA',root):
                for contents in [None,'{','{}',json.dumps({'sha256':sha(path)})]:
                    if contents is not None:
                        receipt.write_text(contents)
                    with self.assertRaises(ValueError):
                        common.fetch('https://example.invalid/test','test',5)
                receipt.write_text(json.dumps({'request':{'url':'https://example.invalid/test','range':None},
                                               'bytes':5,'sha256':'0'*64,'headers':{'etag':'x'},
                                               'status':200,'acquiredAt':'2026-11-01'}))
                with self.assertRaises(ValueError):
                    common.fetch('https://example.invalid/test','test',5)

    def test_pmtiles_pngs_and_drape_alpha(self):
        import io
        for product in self.manifest['imagery']:
            path = ROOT/product['localPath']
            if 'pmtiles' in product['id']:
                with path.open('rb') as stream:
                    source = MmapSource(stream)
                    reader = Reader(source)
                    header = reader.header()
                    self.assertEqual(header['max_zoom'],int(product['id'][-2:]))
                    count,transparent,opaque = 0,0,0
                    for coord, raw in all_tiles(source):
                        image = np.asarray(Image.open(io.BytesIO(raw)).convert('RGBA'))
                        self.assertEqual(image.shape,(256,256,4))
                        transparent += np.count_nonzero(image[:,:,3]==0)
                        opaque += np.count_nonzero(image[:,:,3]==255)
                        z,x,y = coord
                        scale = 2*math.pi*6378137/(2**z*256)
                        xx = -math.pi*6378137+(x*256+np.arange(256)+.5)*scale
                        yy = math.pi*6378137-(y*256+np.arange(256)+.5)*scale
                        lon = np.degrees(xx/6378137)
                        lat = np.degrees(2*np.arctan(np.exp(yy/6378137))-math.pi/2)
                        outside = ((lon[None,:]<BBOX[0])|(lon[None,:]>BBOX[2])
                                   |(lat[:,None]<BBOX[1])|(lat[:,None]>BBOX[3]))
                        self.assertFalse(np.any(image[:,:,3][outside]))
                        count += 1
                    self.assertGreater(count,0)
                    self.assertGreater(transparent,0)
                    self.assertGreater(opaque,0)
            else:
                rgba = np.asarray(Image.open(path))
                self.assertEqual(int(np.count_nonzero(rgba[:,:,3])),product['validPixels'])
                self.assertFalse(np.any(rgba[:,-20:,3]))
                size = product['width']
                for y,x in [(0,0),(size//2,size//2),(size-1,size-1)]:
                    lon = 173+(x+.5)/size*.1
                    lat = -40.92-(y+.5)/size*.1
                    if self.grid.sample(lon,lat) is None:
                        self.assertEqual(rgba[y,x,3],0)

    def test_reject_object_corruption(self):
        record = dict(self.product['height'],sha256='0'*64)
        with self.assertRaises(ValueError):
            checked_bytes(ROOT,record)
        record = dict(record,localPath='../outside')
        with self.assertRaises(ValueError):
            checked_bytes(ROOT,record)


if __name__ == '__main__':
    unittest.main()
