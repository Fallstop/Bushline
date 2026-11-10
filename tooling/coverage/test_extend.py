"""Offline tests for adding collections beneath a pinned aerial lock (lock.py --extend, plan coverSurveys)."""
import argparse
import json
import pathlib
import tempfile
import unittest
from unittest import mock
from shapely.geometry import box as poly
import base as b
import cell
import lock
import plan

X, Y = 4016, 2559
W, S, E, N = b.tile_lonlat_bounds(12, X, Y)
EVERYWHERE = poly(W - 0.1, S - 0.1, E + 0.1, N + 0.1)


def survey(sid, priority, area):
    return {'id': sid, 'priority': priority, 'basemapsMinZoom': 13, 'resolutionMetres': 0.3, 'bbox': list(area.bounds)}


class Beneath(unittest.TestCase):
    def plan(self, surveys, areas):
        item = {'id': 'I', 'url': 'u', 'sha256': 'f' * 64, 'geometry': EVERYWHERE}
        with mock.patch.object(plan.stac, 'capture_area', side_effect=lambda sv: areas[sv['id']]), \
                mock.patch.object(plan.stac, 'items', return_value=[item]):
            return plan.plan_cell(X, Y, {'tier': 0}, surveys)

    def test_a_hidden_extra_leaves_the_build_key_unchanged(self):
        top, extra = survey('top', 5, EVERYWHERE), survey('extra', -1, EVERYWHERE)
        areas = {'top': EVERYWHERE, 'extra': EVERYWHERE}
        self.assertEqual(cell.build_key(self.plan([top], areas)), cell.build_key(self.plan([top, extra], areas)))

    def test_an_extra_draws_only_where_nothing_else_does(self):
        west = poly(W - 0.1, S - 0.1, (W + E) / 2, N + 0.1)
        top, extra = survey('top', 5, west), survey('extra', -1, EVERYWHERE)
        got = self.plan([top, extra], {'top': west, 'extra': EVERYWHERE})
        self.assertEqual([s['id'] for s in got['surveys']], ['top', 'extra'])

    def test_cover_surveys_pick_cells_by_their_capture_alone(self):
        small, big = poly(W + 0.01, S + 0.01, W + 0.02, S + 0.02), EVERYWHERE.buffer(1)
        areas = {'small': small, 'big': big}
        surveys = [survey('small', -1, small), survey('big', 5, big)]
        region = {'name': 'r', 'cover': 'capture', 'coverSurveys': ['small']}
        with mock.patch.object(plan.stac, 'capture_area', side_effect=lambda sv: areas[sv['id']]):
            self.assertEqual(set(plan.cells_for(region, cell.AERIAL, surveys)), {(X, Y)})
            self.assertGreater(len(plan.cells_for({'name': 'r', 'cover': 'capture'}, cell.AERIAL, surveys)), 100)
            with self.assertRaises(SystemExit):
                plan.cells_for({**region, 'coverSurveys': ['nope']}, cell.AERIAL, surveys)


class Extend(unittest.TestCase):
    URL = b.S3 + 'tasman/tasman_west-coast_snc50452_2004-2005_0.64m/rgb/2193/collection.json'

    def test_extra_goes_beneath_and_base_entries_are_kept_verbatim(self):
        collection = json.dumps({
            'title': 'Tasman / West Coast 0.64m SNC50452 (2004-2005)', 'license': 'CC-BY-4.0', 'gsd': 0.64,
            'linz:geospatial_category': 'scanned-aerial-photos',
            'providers': [{'name': 'LINZ', 'roles': ['host', 'licensor']}, {'name': 'MPI', 'roles': ['licensor']}],
            'extent': {'temporal': {'interval': [['2004-01-01T00:00:00Z', '2005-12-31T00:00:00Z']]},
                       'spatial': {'bbox': [[172.0, -42.0, 173.0, -41.0]]}},
            'assets': {'capture_area': {'href': './capture-area.geojson', 'file:checksum': '1220' + 'a' * 64}},
        }).encode()
        base = {'name': 'base', 'surveys': [{'id': 'top', 'priority': 7, 'collection': b.S3 + 'x/top/rgb/2193/collection.json'}],
                'unmatched': [], 'excluded': []}
        with tempfile.TemporaryDirectory() as d, mock.patch.object(b, 'LOCKS', pathlib.Path(d)), \
                mock.patch.object(b, 'get', return_value=collection):
            (pathlib.Path(d) / 'base.json').write_text(json.dumps(base))
            lock.extend(argparse.Namespace(name='new', extend='base', extra=[self.URL]))
            got = json.loads((pathlib.Path(d) / 'new.json').read_text())
            self.assertEqual(got['surveys'][0], base['surveys'][0])
            extra = got['surveys'][1]
            self.assertEqual((extra['id'], extra['priority'], extra['resolutionMetres']),
                             ('tasman-west-coast-snc50452-2004-2005-0.64m', -1, 0.64))
            self.assertEqual((extra['category'], extra['licensors']), ('Scanned Aerial Photos', ['LINZ', 'MPI']))
            self.assertEqual(got['extends']['sha256'], b.sha256_file(pathlib.Path(d) / 'base.json'))
            with self.assertRaises(SystemExit):  # the same collection twice
                lock.extend(argparse.Namespace(name='again', extend='new', extra=[self.URL]))
            with self.assertRaises(SystemExit):  # twice in one call
                lock.extend(argparse.Namespace(name='twice', extend='base', extra=[self.URL, self.URL]))
            aliased = {**base, 'surveys': [{'id': 'canterbury-waitaki-2021-0.3m', 'priority': 3,
                                             'collection': b.S3 + 'canterbury/waitaki_2021_0.3m/rgb/2193/collection.json'}]}
            (pathlib.Path(d) / 'aliased.json').write_text(json.dumps(aliased))
            with self.assertRaises(SystemExit):  # same collection under a basemaps name
                lock.extend(argparse.Namespace(name='alias', extend='aliased', extra=[aliased['surveys'][0]['collection']]))


if __name__ == '__main__':
    unittest.main()
