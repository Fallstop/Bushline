"""Offline imagery experiment configuration and byte-level accounting."""
import hashlib
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DATA = ROOT / 'data/imagery-lab'
PUBLIC = DATA / 'public'
WORK = DATA / 'work'
OLD = ROOT / 'data/abel-tasman-avif'
SCENES = [
    dict(id='anchorage', label='Anchorage hut and path',
         description='Hut roof, visible sandy paths, beach and forest; open bay and non-park land are masked.',
         boundsNztm=[1604352, 5465600, 1605376, 5466624],
         hotspots=[dict(id='hut', label='Anchorage hut roof', x=.486, y=.585),
                   dict(id='path', label='Visible path and clearing', x=.600, y=.615)]),
    dict(id='forest', label='Forest and ridge',
         description='Dense canopy, shaded gullies and a sunlit ridge west of Anchorage; no track visibility claim.',
         boundsNztm=[1602304, 5465600, 1603328, 5466624],
         hotspots=[dict(id='ridge', label='Sunlit canopy ridge', x=.305, y=.455),
                   dict(id='gully', label='Shaded canopy and gully', x=.49, y=.73)]),
    dict(id='coast', label='Coastal headland',
         description='Rocky shoreline and wooded headland northeast of Anchorage; ocean outside the park is transparent.',
         boundsNztm=[1605120, 5466112, 1606144, 5467136],
         hotspots=[dict(id='rocks', label='Rocky headland tip', x=.497, y=.165),
                   dict(id='shore', label='Rock and canopy edge', x=.185, y=.355)]),
]


def modes():
    result = []
    for r in (.25, .5):
        for tile in (256, 512, 1024, 2048):
            for codec, qualities in [('avif', (25, 35, 45, 55, 65, 75)),
                                     ('webp', (40, 55, 70, 80, 90))]:
                for q in qualities:
                    result.append(mode(codec, q, r, tile))
        result.extend([mode('avif', 45, r, 1024, speed=6, group='probe'),
                       mode('avif', 45, r, 1024, subsampling='4:4:4', group='probe'),
                       mode('webp', 80, r, 1024, method=6, group='probe')])
    return result


def mode(codec, q, r, tile, speed=8, subsampling='4:2:0', method=4, group='core'):
    encoder = dict(speed=speed, subsampling=subsampling) if codec == 'avif' else dict(method=method)
    suffix = f's{speed}-{subsampling.replace(":", "")}' if codec == 'avif' else f'm{method}'
    return dict(id=f'{codec}-q{q}-r{str(r).replace(".", "")}-t{tile}-{suffix}',
                codec=codec, quality=q, resolutionM=r, tileSize=tile, extension=codec,
                encoder=encoder, group=group)


def save(path, obj):
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + '.tmp')
    tmp.write_text(json.dumps(obj, indent=2, allow_nan=False) + '\n')
    tmp.replace(path)


def sha(path):
    h = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(4*1024*1024), b''):
            h.update(chunk)
    return h.hexdigest()


def overhead(data, codec):
    """File bytes minus compressed colour/alpha payload; framing remains overhead."""
    offset, payload = (0, 0) if codec == 'avif' else (12, 0)
    if codec == 'webp':
        assert data[:4] == b'RIFF' and data[8:12] == b'WEBP'
        assert int.from_bytes(data[4:8], 'little') + 8 == len(data)
    while offset < len(data):
        if codec == 'avif':
            n = int.from_bytes(data[offset:offset+4], 'big')
            kind, header = data[offset+4:offset+8], 8
            if n == 1:
                n, header = int.from_bytes(data[offset+8:offset+16], 'big'), 16
            if n == 0:
                n = len(data)-offset
            assert n >= header and offset+n <= len(data)
            if kind == b'mdat':
                payload += n-header
            offset += n
        else:
            kind = data[offset:offset+4]
            n = int.from_bytes(data[offset+4:offset+8], 'little')
            assert offset+8+n+(n % 2) <= len(data)
            if kind in (b'VP8 ', b'VP8L', b'ALPH'):
                payload += n
            offset += 8+n+(n % 2)
    assert offset == len(data) and payload > 0
    return len(data)-payload
