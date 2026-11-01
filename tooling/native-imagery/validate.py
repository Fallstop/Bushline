"""Independent validation of the built pack: archive, every tile, pins, registration and feature overlays."""
import hashlib
import json
import random
import numpy as np
from PIL import Image, ImageDraw
from pmtiles.reader import MmapSource, Reader, all_tiles
from pmtiles.tile import Compression, TileType
import common as c
import registration as reg
import sources
from build import decode
from manifest import z18_mosaic
import render
from render import bbox_mask

HUTS = c.ROOT / 'data/anchorage/objects/727db1d7ef8c1646d40a7b6a3e19bd8a4d25e6f8091ed86890c206c52320c762.geojson'
TRACKS = c.ROOT / 'data/anchorage/objects/98eebbd7db5243e057cb0fbe91592ec5ef5f6ef9d18085f1a9d02891dec72465.geojson'


def archive(m):
    o = m['object']
    path = c.ROOT / o['localPath']
    assert path.stat().st_size == o['bytes'] and c.sha(path) == o['sha256'], 'pack bytes differ from manifest'
    inv = {(t['z'], t['x'], t['y']): t for t in json.loads((c.OUT / 'provenance/tiles.json').read_text())}
    with path.open('rb') as f:
        get = MmapSource(f)
        h = Reader(get).header()
        assert h['tile_type'] == TileType.AVIF and h['tile_compression'] == Compression.NONE
        assert (h['min_zoom'], h['max_zoom']) == (o['minZoom'], o['maxZoom'])
        tiles = {tuple(k): bytes(v) for k, v in all_tiles(get)}
    assert set(tiles) == set(inv), 'archive tiles differ from the inventory'
    for k, data in tiles.items():
        t = inv[k]
        assert hashlib.sha256(data).hexdigest() == t['sha256'] and len(data) == t['bytes']
        a = decode(data)
        assert a.shape == (c.TILE_PX, c.TILE_PX, 4), k
        assert set(np.unique(a[:, :, 3])) <= {0, 255}, f'{k}: non-binary alpha'
        assert hashlib.sha256(a[:, :, 3].tobytes()).hexdigest() == t['alpha_sha256'], f'{k}: alpha differs'
        outside = (a[:, :, 3] == 255) & ~bbox_mask(*k)
        assert not outside.any(), f'{k}: opaque pixel centre outside bbox'
    return tiles, h


def registration(tiles, ds):
    """Textured z18 tiles (sea is too flat to register) plus the hut tile, against reg.reference.

    The warp itself must sit within 0.02 px; decoding adds the codec's small apparent shift."""
    hut = json.loads(HUTS.read_text())['features'][0]['geometry']['coordinates']
    z18 = sorted(k for k in tiles if k[0] == c.MAX_ZOOM)
    full = [k for k in z18 if np.count_nonzero(decode(tiles[k])[:, :, 3]) == c.TILE_PX ** 2
            and reg.luminance(decode(tiles[k])[:, :, :3].astype(float)).std() >= 8]
    picks = [(c.MAX_ZOOM, *c.lonlat_to_tile(*hut, c.MAX_ZOOM))] + random.Random(7).sample(full, 6)
    mpp = c.ground_m_per_px(c.MAX_ZOOM, -40.9565)
    out = []
    for k in picks:
        ref = reg.reference(ds, *k)[:, :, :3]
        warp = render.render(ds, *k)[:, :, :3].astype(np.float64)
        d = decode(tiles[k])[:, :, :3].astype(np.float64)
        wx, wy = reg.shift(reg.luminance(warp), reg.luminance(ref))
        dx, dy = reg.shift(reg.luminance(d), reg.luminance(ref))
        out.append(dict(tile=list(k), warpShiftPx=[wx, wy], decodedShiftPx=[dx, dy],
                        decodedShiftMetres=round(float(np.hypot(dx, dy)) * mpp, 4),
                        rgbRmseDecodedVsReference=round(float(np.sqrt(((d - ref) ** 2).mean())), 3),
                        rgbRmseDecodedVsWarp=round(float(np.sqrt(((d - warp) ** 2).mean())), 3)))
        assert max(abs(wx), abs(wy)) <= 0.02, f'{k}: warp shift {wx},{wy} px'
        assert max(abs(dx), abs(dy)) <= 0.15, f'{k}: decoded shift {dx},{dy} px'
    return out


def overlay(tiles):
    """Review render: DOC tracks and hut drawn on the decoded z18 imagery around Anchorage Hut."""
    m, tf = z18_mosaic(tiles)
    inv = ~tf
    img = Image.fromarray(m).convert('RGB')
    d = ImageDraw.Draw(img)

    def px(lon, lat):
        return inv * c.lonlat_to_merc(lon, lat)

    for f in json.loads(TRACKS.read_text())['features']:
        g = f['geometry']
        lines = [g['coordinates']] if g['type'] == 'LineString' else g['coordinates']
        for line in lines:
            d.line([px(*p[:2]) for p in line], fill=(255, 64, 0), width=3)
    hx, hy = px(*json.loads(HUTS.read_text())['features'][0]['geometry']['coordinates'][:2])
    d.ellipse([hx - 9, hy - 9, hx + 9, hy + 9], outline=(255, 0, 255), width=3)
    c.WORK.mkdir(parents=True, exist_ok=True)
    img.crop((int(hx) - 700, int(hy) - 500, int(hx) + 700, int(hy) + 500)).save(c.WORK / 'check-anchorage-hut.png')
    img.resize((img.width // 8, img.height // 8), Image.LANCZOS).save(c.WORK / 'check-overview.png')
    return dict(hutPixel=[round(hx, 1), round(hy, 1)], hutOpaque=bool(m[int(hy), int(hx), 3] == 255))


def main():
    m = json.loads(c.MANIFEST.read_text())
    pinned = sources.verify(sources.selected())
    assert [p['sha256'] for p in pinned] == [i['sha256'] for i in m['source']['items']]
    tiles, header = archive(m)
    ds = sources.open_native(sources.mosaic_vrt(sources.selected()))
    pts = [(173.040 + i * 0.003, -40.968 + i * 0.0023) for i in range(11)]
    result = dict(
        packSha256=m['object']['sha256'], tilesChecked=len(tiles), allAlphaBinaryAndExact=True, noOpaqueOutsideBbox=True,
        sourcesVerified=[p['id'] for p in pinned],
        nzgd2000VersusWgs84NztmMetres=reg.frames_agree(pts), analyticVersusProjMercatorMetres=reg.merc_agree(pts),
        registration=registration(tiles, ds), features=overlay(tiles),
    )
    c.save(c.OUT / 'provenance/validation.json', result)
    print(json.dumps({k: v for k, v in result.items() if k != 'registration'}, indent=1))
    for r in result['registration']:
        print(r)


if __name__ == '__main__':
    main()
