import copy
import gzip
import io
import json
import math
from pathlib import Path
import unittest
from PIL import Image
from pmtiles.reader import MemorySource, Reader, all_tiles
from shapely.geometry import box, shape
from common import BBOX, DATA, PMTILES, ROOT, run, sha
from doc import characteristics, normalize


def tile_bounds(z, x, y):
    n = 2**z
    lat = lambda t: math.degrees(math.atan(math.sinh(math.pi*(1-2*t/n))))
    return [x/n*360-180, lat(y+1), (x+1)/n*360-180, lat(y)]


def expected_tiles(z):
    n = 2**z
    def x(lon): return int((lon+180)/360*n)
    def y(lat): return int((1-math.asinh(math.tan(math.radians(lat)))/math.pi)/2*n)
    return {(z,xx,yy) for xx in range(x(BBOX[0]),x(BBOX[2])+1)
            for yy in range(y(BBOX[3]),y(BBOX[1])+1)}


def validate_component(component):
    path = ROOT/component['localPath']
    if not path.resolve().is_relative_to((DATA/'objects').resolve()):
        raise ValueError('Object escaped local object directory')
    if path.stat().st_size != component['bytes'] or sha(path) != component['sha256']:
        raise ValueError('Object integrity mismatch')


# The archives and pmtiles are made by bootstrap.py and prepare.py and are not in the repository.
needs_objects = unittest.skipUnless((DATA/'objects').is_dir() and Path(PMTILES).is_file(), 'the fixture has not been built here')


class FixtureTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.manifest = json.loads((DATA/'manifest.json').read_text())
        cls.components = {c['id']:c for c in cls.manifest['components']}

    @needs_objects
    def test_hashes_and_total(self):
        for component in self.components.values():
            validate_component(component)
            self.assertIn(component['sha256'], Path(component['localPath']).name)
        self.assertEqual(sum(c['bytes'] for c in self.components.values()), self.manifest['totalComponentBytes'])
        self.assertLess(self.manifest['totalComponentBytes'],50*1024**2)
        bad = copy.deepcopy(self.components['vector'])
        bad['sha256'] = '0'*64
        with self.assertRaises(ValueError): validate_component(bad)
        bad['localPath'] = '../outside.pmtiles'
        with self.assertRaises(ValueError): validate_component(bad)

    @needs_objects
    def test_archives_and_tiles(self):
        for kind in ('vector','topo'):
            component = self.components[kind]
            path = ROOT/component['localPath']
            self.assertIn('Completed verify', run(PMTILES,'verify',path))
            data = path.read_bytes()
            self.assertEqual(data[:8],b'PMTiles\x03')
            reader = Reader(MemorySource(data))
            header = reader.header()
            self.assertEqual(header['version'],3)
            for key in ('root','metadata','leaf_directory','tile_data'):
                self.assertLessEqual(header[key+'_offset']+header[key+'_length'],len(data))
            self.assertTrue(box(*BBOX).covers(shape({'type':'Point','coordinates':[
                header['center_lon_e7']/1e7,header['center_lat_e7']/1e7]})))
            tiles = list(all_tiles(MemorySource(data)))
            self.assertEqual(len(tiles),component['tileCount'])
            self.assertEqual(len(tiles),header['addressed_tiles_count'])
            self.assertEqual({z for (z,x,y),payload in tiles},set(range(component['minZoom'],component['maxZoom']+1)))
            for (z,x,y),payload in tiles:
                self.assertTrue(box(*BBOX).intersects(box(*tile_bounds(z,x,y))))
                if kind == 'topo':
                    with Image.open(io.BytesIO(payload)) as tile:
                        self.assertEqual(tile.size,(256,256))
                        tile.load()
                else:
                    self.assertGreater(len(gzip.decompress(payload)),0)
            self.assertIsNone(reader.get(component['maxZoom']+1,0,0))
            self.assertIsNone(reader.get(component['maxZoom'],0,0))
            if kind == 'vector':
                for z in range(15):
                    self.assertEqual({xyz for xyz,_ in tiles if xyz[0]==z},expected_tiles(z))

    @needs_objects
    def test_topo_valid_coverage_and_transparency(self):
        topo = self.components['topo']
        footprint = shape(topo['coverage']['validCoverage'])
        self.assertTrue(footprint.is_valid)
        self.assertTrue(box(*BBOX).covers(footprint))
        self.assertLessEqual(footprint.area,box(*BBOX).area)
        self.assertGreater(footprint.area,box(*BBOX).area*.999)
        self.assertFalse(footprint.covers(shape({'type':'Point','coordinates':[173.2,-40.97]})))
        transparent = 0
        for xyz,payload in all_tiles(MemorySource((ROOT/topo['localPath']).read_bytes())):
            with Image.open(io.BytesIO(payload)) as tile:
                transparent += tile.convert('RGBA').getchannel('A').getextrema()[0] == 0
        self.assertGreater(transparent,0)

    @needs_objects
    def test_doc_identity_bounds_and_raw_quality(self):
        for kind in ('tracks','huts'):
            c = self.components['doc-'+kind]
            features = json.loads((ROOT/c['localPath']).read_text())['features']
            snapshot = json.loads((DATA/f'provenance/doc-{kind}-snapshot.json').read_text())
            self.assertEqual(len(features), snapshot['count'])
            self.assertEqual(len({f['id'] for f in features}),len(features))
            self.assertEqual(len({f['properties']['globalId'] for f in features}),len(features))
            self.assertEqual(sorted(f['properties']['rawProperties']['OBJECTID'] for f in features),snapshot['objectIds'])
            for feature in features:
                p=feature['properties']; raw=p['rawProperties']
                self.assertEqual(feature['id'],'doc:'+raw['FlocID'])
                self.assertEqual(p['globalId'],raw['GlobalID'])
                self.assertEqual(p['characteristics'], characteristics(raw))
                self.assertFalse(p['routeComplete'])
                self.assertTrue(box(*BBOX).covers(shape(feature['geometry'])))
                for key,val in raw.items():
                    if any(s in key for s in ('Accuracy','GISStatus','GeometrySource')):
                        self.assertEqual(p['quality'][key],val)
            if kind=='huts':
                self.assertIn('doc:ABTASCOT-HS04-HT04',{f['id'] for f in features})
            if kind=='tracks':
                self.assertTrue(any(f['properties']['clipped'] for f in features))
                self.assertTrue(any('default geometry' in str(f['properties']['quality']) for f in features))

    def test_characteristics_names_not_number_positions(self):
        self.assertEqual(characteristics({'CharName9':'Grade','CharValue9':'Easy',
            'CharName2':'Grade','CharValue2':'Unknown'}),{'Grade':['Easy','Unknown']})
        with self.assertRaises(ValueError):
            normalize({'properties':{'OBJECTID':1},'geometry':None},'Tracks')

    def test_no_false_ready_or_route_coverage(self):
        self.assertFalse(self.manifest['routeComplete'])
        self.assertFalse(self.manifest['integrationReady'])
        self.assertEqual(self.manifest['dependencies']['status'],'missing')
        self.assertGreater(len(self.manifest['missingCoverage']),0)
        self.assertNotIn('hostedURL',json.dumps(self.manifest))
        self.assertEqual(self.components['topo']['minZoom'],11)
        self.assertFalse(self.components['doc-tracks']['coverage']['completeAreaCoverage'])
        ledger=json.loads((DATA/'provenance/transfer-budget.json').read_text())
        self.assertEqual(ledger['reservedBytes'],sum(e['reservedBytes'] for e in ledger['entries']))
        self.assertLess(ledger['reservedBytes'],500*1024**2)


if __name__=='__main__':
    unittest.main()
