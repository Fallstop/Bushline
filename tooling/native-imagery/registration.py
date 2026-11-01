"""Independent georeferencing checks: per-pixel PROJ inverse mapping and phase correlation."""
import numpy as np
from rasterio.warp import transform
from rasterio.windows import Window
import common as c
from render import pixel_centres


def reference(ds, z, x, y):
    """Bilinear sample of native pixels at each output pixel centre, mapped point by point through PROJ."""
    lon, lat = pixel_centres(z, x, y)
    lons, lats = np.meshgrid(lon, lat)
    e, n = transform('EPSG:4326', 'EPSG:2193', lons.ravel().tolist(), lats.ravel().tolist())
    e, n = np.asarray(e).reshape(lons.shape), np.asarray(n).reshape(lons.shape)
    col = (e - ds.transform.c) / ds.transform.a - 0.5
    row = (n - ds.transform.f) / ds.transform.e - 0.5
    c0, r0 = int(np.floor(col.min())) - 1, int(np.floor(row.min())) - 1
    win = ds.read(window=Window(c0, r0, int(np.ceil(col.max())) - c0 + 3, int(np.ceil(row.max())) - r0 + 3)).astype(np.float64)
    fc, fr = col - c0, row - r0
    ic, ir = np.floor(fc).astype(int), np.floor(fr).astype(int)
    wc, wr = fc - ic, fr - ir
    out = sum(win[:, ir + dr, ic + dc] * ((wr if dr else 1 - wr) * (wc if dc else 1 - wc))
              for dr in (0, 1) for dc in (0, 1))
    return np.moveaxis(out, 0, -1)


def luminance(a):
    return a[..., 0] * 0.299 + a[..., 1] * 0.587 + a[..., 2] * 0.114


def fourier_shift(b, dx, dy):
    """b resampled so that out[y, x] = b[y - dy, x - dx] (circular, exact for band-limited content)."""
    u = np.fft.fftfreq(b.shape[1])[None, :]
    v = np.fft.fftfreq(b.shape[0])[:, None]
    return np.real(np.fft.ifft2(np.fft.fft2(b) * np.exp(-2j * np.pi * (u * dx + v * dy))))


def shift(a, b, margin=32):
    """Least-squares (dx, dy) moving b onto a: coarse 0.1 px then 0.01 px grid search of Fourier shifts.

    Registration noise from lossy coding averages out in the squared error; phase correlation whitens
    the spectrum and was measured to under-read a known 0.25 px shift as 0.085 px."""
    a, b = a - a.mean(), b - b.mean()
    B = np.fft.fft2(b)
    u = np.fft.fftfreq(b.shape[1])[None, :]
    v = np.fft.fftfreq(b.shape[0])[:, None]
    crop = (slice(margin, -margin), slice(margin, -margin))

    def err(dx, dy):
        s = np.real(np.fft.ifft2(B * np.exp(-2j * np.pi * (u * dx + v * dy))))
        return float(((a - s)[crop] ** 2).mean())

    best = (0.0, 0.0)
    for step, span in ((0.1, 0.6), (0.01, 0.1)):
        grid = np.arange(-span, span + step / 2, step)
        cx, cy = best
        best = min(((cx + dx, cy + dy) for dx in grid for dy in grid), key=lambda p: err(*p))
        if step == 0.1 and max(abs(best[0]), abs(best[1])) >= span - 1e-9:
            raise ValueError(f'shift {best} reaches the search bound')
    return round(best[0], 3), round(best[1], 3)


def frames_agree(points):
    """NZGD2000 and WGS84 lon/lat give identical NZTM here: GDAL/PROJ uses the null EPSG:1565 step."""
    lons, lats = [p[0] for p in points], [p[1] for p in points]
    a = transform('EPSG:4167', 'EPSG:2193', lons, lats)
    b = transform('EPSG:4326', 'EPSG:2193', lons, lats)
    return max(max(abs(i - j) for i, j in zip(a[k], b[k])) for k in (0, 1))


def merc_agree(points):
    """Analytic spherical Mercator used for tiles versus PROJ EPSG:3857, in metres."""
    lons, lats = [p[0] for p in points], [p[1] for p in points]
    px, py = transform('EPSG:4326', 'EPSG:3857', lons, lats)
    return max(max(abs(c.lonlat_to_merc(lo, la)[0] - x), abs(c.lonlat_to_merc(lo, la)[1] - y))
               for lo, la, x, y in zip(lons, lats, px, py))
