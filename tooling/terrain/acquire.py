"""Range-only COG gateway and bounded crops; metadata and validators are pinned."""
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import math
import re
import threading
import numpy as np
import rasterio
from rasterio.enums import Resampling
from rasterio.windows import Window, from_bounds
from rasterio.warp import transform_bounds
from common import DATA, BBOX, dump, fetch, sha


class Gateway(BaseHTTPRequestHandler):
    sources = {}
    errors = []

    def log_message(self, *_):
        pass

    def do_HEAD(self):
        item = self.sources.get(self.path)
        if item is None:
            self.send_error(404)
            return
        self.send_response(200)
        self.send_header('Content-Length', str(item['size']))
        self.send_header('Accept-Ranges', 'bytes')
        self.end_headers()

    def do_GET(self):
        try:
            item = self.sources[self.path]
            match = re.fullmatch(r'bytes=(\d+)-(\d+)', self.headers.get('Range', ''))
            assert match, 'Unbounded COG read rejected'
            a, b = map(int, match.groups())
            assert 0 <= a <= b < item['size'] and b-a < 32*1024**2
            path = fetch(item['url'], f"ranges/{item['key']}/{a}-{b}", b-a+1,
                         (a, b), item)
            self.send_response(206)
            self.send_header('Content-Length', str(b-a+1))
            self.send_header('Content-Range', f"bytes {a}-{b}/{item['size']}")
            self.end_headers()
            self.wfile.write(path.read_bytes())
        except Exception as e:
            self.errors.append(str(e))
            self.send_error(502, str(e))


def prepare_sources():
    selected = json.loads((DATA/'provenance/selection.json').read_text())
    pins_path = DATA/'provenance/cog-identities.json'
    pins = json.loads(pins_path.read_text()) if pins_path.exists() else {}
    for kind, items in selected.items():
        for item in items:
            key = kind + '-' + item['id']
            path = fetch(item['url'], f'ranges/{key}/0-16383', 16384, (0, 16383), pins.get(key))
            receipt = json.loads(path.with_name(path.name + '.receipt.json').read_text())
            headers = receipt['headers']
            pin = {'key': key, 'url': item['url'], 'etag': headers['etag'],
                   'size': int(headers['content-range'].split('/')[1])}
            assert not pin['etag'].startswith('W/'), 'Strong ETag required'
            if key in pins:
                assert pins[key] == pin
            pins[key] = pin
            dump(pins_path, pins)
            Gateway.sources['/' + key + '.tif'] = pin
    return selected


def crop(kind, item, port):
    key = kind + '-' + item['id']
    path = DATA / f'work/{key}.tif'
    with rasterio.open(f'/vsicurl/http://127.0.0.1:{port}/{key}.tif') as src:
        assert src.crs.to_epsg() == 2193
        bounds = transform_bounds('EPSG:4326', src.crs, *BBOX, densify_pts=21)
        bounds = (max(bounds[0]-32, src.bounds.left), max(bounds[1]-32, src.bounds.bottom),
                  min(bounds[2]+32, src.bounds.right), min(bounds[3]+32, src.bounds.top))
        win = from_bounds(*bounds, src.transform)
        # Align to overview cells; preserve the source transform exactly.
        factor = 1 if kind == 'dem' else 16
        x, y = math.floor(win.col_off/factor)*factor, math.floor(win.row_off/factor)*factor
        w = min(src.width-x, math.ceil((win.col_off+win.width-x)/factor)*factor)
        h = min(src.height-y, math.ceil((win.row_off+win.height-y)/factor)*factor)
        win = Window(x, y, w, h)
        out_h, out_w = h//factor, w//factor
        print(key, 'source', src.shape, 'crop', (out_h, out_w), 'overviews', src.overviews(1), flush=True)
        arr = src.read(window=win, out_shape=(src.count, out_h, out_w), resampling=Resampling.nearest)
        mask = src.dataset_mask(window=win, out_shape=(out_h, out_w), resampling=Resampling.nearest)
        transform = src.window_transform(win) * rasterio.Affine.scale(factor)
        profile = src.profile.copy()
        profile.update(driver='GTiff', width=out_w, height=out_h, transform=transform,
                       compress='deflate', tiled=True, blockxsize=256, blockysize=256)
        with rasterio.open(path, 'w', **profile) as dst:
            dst.write(arr)
            dst.write_mask(mask)
        meta = {'source': key, 'window': [x,y,w,h], 'overviewFactor': factor,
                'crs': str(src.crs), 'sourceNodata': src.nodata,
                'sourceColorInterp': [str(c) for c in src.colorinterp],
                'sourceOverviews': src.overviews(1), 'shape': list(arr.shape),
                'sha256': sha(path), 'validPixels': int(np.count_nonzero(mask))}
        dump(DATA/f'provenance/crops/{key}.json', meta)


def main():
    selected = prepare_sources()
    server = HTTPServer(('127.0.0.1', 0), Gateway)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        with rasterio.Env(GDAL_DISABLE_READDIR_ON_OPEN='EMPTY_DIR', GDAL_HTTP_MULTIRANGE='NO',
                          CPL_VSIL_CURL_ALLOWED_EXTENSIONS='.tif', GDAL_HTTP_MAX_RETRY=0,
                          GDAL_TIFF_INTERNAL_MASK=True):
            for kind, items in selected.items():
                for item in items:
                    crop(kind, item, server.server_port)
        assert not Gateway.errors, Gateway.errors
    finally:
        server.shutdown()


if __name__ == '__main__':
    main()
