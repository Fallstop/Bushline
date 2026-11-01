"""Standard-library reference decoder; no GDAL/NumPy required on a consumer."""
import gzip
import hashlib
import math
from pathlib import Path
import struct


def checked_bytes(root, record):
    root = Path(root).resolve()
    path = (root / record['localPath']).resolve()
    if not path.is_relative_to(root):
        raise ValueError('Path escapes fixture root')
    raw = path.read_bytes()
    if len(raw) != record['bytes'] or hashlib.sha256(raw).hexdigest() != record['sha256']:
        raise ValueError('Object size/checksum mismatch')
    return raw


class Grid:
    def __init__(self, root, product, bounds):
        self.width, self.height = product['width'], product['heightRows']
        self.bounds, self.scale = bounds, product['scaleMetres']
        raw = gzip.decompress(checked_bytes(root,product['height']))
        self.mask = gzip.decompress(checked_bytes(root,product['validity']))
        count = self.width*self.height
        fmt = {'<i2':'h','<i4':'i','<f4':'f'}[product['encoding']]
        if len(raw) != count*struct.calcsize(fmt) or len(self.mask) != (count+7)//8:
            raise ValueError('Decoded lengths mismatch')
        self.values = struct.unpack('<'+str(count)+fmt,raw)
        if count % 8 and self.mask[-1] >> (count % 8):
            raise ValueError('Nonzero mask padding')

    def post(self, row, col):
        if not (0 <= col < self.width and 0 <= row < self.height):
            return None
        index = row*self.width+col
        if not self.mask[index//8] & (1 << (index%8)):
            return None
        return self.values[index]*self.scale

    def sample(self, lon, lat):
        west,south,east,north = self.bounds
        if not (math.isfinite(lon) and math.isfinite(lat)
                and west <= lon <= east and south <= lat <= north):
            return None
        x, y = (lon-west)/(east-west)*(self.width-1), (lat-south)/(north-south)*(self.height-1)
        if abs(x-round(x)) < 1e-9:
            x = float(round(x))
        if abs(y-round(y)) < 1e-9:
            y = float(round(y))
        col, row = min(int(x),self.width-2), min(int(y),self.height-2)
        u,v = x-col,y-row
        height = 0.0
        for dy,dx,weight in [(0,0,(1-u)*(1-v)),(0,1,u*(1-v)),(1,0,(1-u)*v),(1,1,u*v)]:
            if weight == 0:
                continue
            value = self.post(row+dy,col+dx)
            if value is None:
                return None
            height += weight*value
        return height
