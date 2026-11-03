"""Recomputes a saved straight-leg route's terrain profile from the dev server's elevation tiles,
independently of the app (PIL's WebP decoder), to cross-check ProfileService's numbers.

usage: python3 -I profile_check.py <library.json pulled from the device> <route length label, e.g. 20.6>
Only for routes whose legs are straight between waypoints. Needs Pillow and the local dev server.
"""
import io, json, math, sys, urllib.request
from PIL import Image
lib = json.load(open(sys.argv[1]))
R = 6371008.8
def dist(a, b):
    p1, p2 = math.radians(a[0]), math.radians(b[0]); dl = p2 - p1; dn = math.radians(b[1] - a[1])
    h = math.sin(dl/2)**2 + math.cos(p1)*math.cos(p2)*math.sin(dn/2)**2
    return 2*R*math.asin(math.sqrt(min(1, max(0, h))))
def route_length(r):
    w = [(p['lat'], p['lon']) for p in r['waypoints']]
    return sum(dist(w[i-1], w[i]) for i in range(1, len(w))) / 1000
r = [r for r in lib['routes'] if f"{route_length(r):.1f}" == sys.argv[2]][0]
pts = [(w['lat'], w['lon']) for w in r['waypoints']]
RELEASE = json.load(urllib.request.urlopen('http://127.0.0.1:8088/v1/release'))['release']
tiles = {}
def tile(z, x, y):
    k = (z, x, y)
    if k not in tiles:
        req = urllib.request.urlopen(f"http://127.0.0.1:8088/v1/r/{RELEASE}/t/elevation/{z}/{x}/{y}")
        data = req.read()
        tiles[k] = Image.open(io.BytesIO(data)).convert('RGBA').load() if req.status == 200 and data else None
    return tiles[k]
def height(lat, lon, z=13):
    n = 512 * 2**z
    u = (lon + 180) / 360 * n - 0.5
    v = (1 - math.log(math.tan(math.pi/4 + math.radians(lat)/2)) / math.pi) / 2 * n - 0.5
    c0, r0 = math.floor(u), math.floor(v); fx, fy = u - c0, v - r0; s = 0
    for dr in (0, 1):
        for dc in (0, 1):
            w = (fx if dc else 1-fx) * (fy if dr else 1-fy)
            if w <= 0: continue
            c, rr = c0 + dc, r0 + dr
            t = tile(z, c // 512, rr // 512)
            if t is None: return None
            p = t[c % 512, rr % 512]
            if p[3] != 255: return None
            s += w * (-10000 + (p[0]*65536 + p[1]*256 + p[2]) * 0.1)
    return s
total = sum(dist(pts[i-1], pts[i]) for i in range(1, len(pts)))
# As the app: the pixel at the highest latitude on the line, where it is smallest.
pixel = 2*math.pi*6378137*math.cos(math.radians(max(abs(p[0]) for p in pts))) / (512 * 2**13)
n = math.ceil(total / pixel)
cum = [0]
for i in range(1, len(pts)): cum.append(cum[-1] + dist(pts[i-1], pts[i]))
def at(d):
    for i in range(1, len(pts)):
        if d <= cum[i] or i == len(pts)-1:
            seg = cum[i]-cum[i-1]; f = (d-cum[i-1])/seg if seg else 1
            a, b = pts[i-1], pts[i]; return (a[0]+(b[0]-a[0])*f, a[1]+(b[1]-a[1])*f)
hs = [height(*at(total*j/n)) for j in range(n+1)]
up = down = 0; ref = None
for h in hs:
    if h is None: ref = None; continue
    if ref is None: ref = h; continue
    if abs(h-ref) > 4: up += max(0, h-ref); down += max(0, ref-h); ref = h
valid = [h for h in hs if h is not None]
print(f"length {total/1000:.2f} km, samples {n+1}, min {min(valid):.1f}, max {max(valid):.1f}, climb {up:.0f}, descent {down:.0f}, missing {len(hs)-len(valid)}")
