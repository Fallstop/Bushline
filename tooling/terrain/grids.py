"""Numeric posts sampled from native DEM, with conservative interpolation support."""
import gzip
import json
import numpy as np
import rasterio
from rasterio.merge import merge
from rasterio.warp import transform
from common import BBOX, DATA, dump, object_file
from geoid import Geoid


def load_dem():
    paths = sorted((DATA/'work').glob('dem-*.tif'))
    sources = [rasterio.open(p) for p in paths]
    try:
        data, affine = merge(sources, nodata=-9999)
    finally:
        for src in sources:
            src.close()
    data = data[0]
    invalid = (~np.isfinite(data) | (data == -9999)).astype('uint32')
    integral = np.pad(invalid, ((1,0),(1,0))).cumsum(0, dtype='uint32').cumsum(1, dtype='uint32')
    return data, affine, integral


def source_samples(lon, lat, source):
    data, affine, _ = source
    x, y = transform('EPSG:4167', 'EPSG:2193', lon.ravel(), lat.ravel())
    col = np.floor((np.asarray(x)-affine.c)/affine.a).astype(int)
    row = np.floor((np.asarray(y)-affine.f)/affine.e).astype(int)
    inside = (col >= 0) & (row >= 0) & (col < data.shape[1]) & (row < data.shape[0])
    col, row = np.clip(col,0,data.shape[1]-1), np.clip(row,0,data.shape[0]-1)
    z = data[row,col].astype('float64')
    valid = inside & np.isfinite(z) & (z != -9999)
    return z.reshape(lon.shape), valid.reshape(lon.shape), col, row


def grid(n, source):
    lon, lat = np.meshgrid(np.linspace(BBOX[0],BBOX[2],n), np.linspace(BBOX[1],BBOX[3],n))
    heights, native_valid, col, row = source_samples(lon,lat,source)
    data, _, integral = source
    # One grid diagonal radius bounds all contributing cells, preventing bridging native holes.
    radius = int(np.ceil(160000 * (BBOX[2]-BBOX[0])/(n-1))) + 2
    left, right = np.maximum(col-radius,0), np.minimum(col+radius+1,data.shape[1])
    top, bottom = np.maximum(row-radius,0), np.minimum(row+radius+1,data.shape[0])
    missing = integral[bottom,right].astype('int64') - integral[top,right] - integral[bottom,left] + integral[top,left]
    complete = (col-radius >= 0) & (row-radius >= 0) & (col+radius < data.shape[1]) & (row+radius < data.shape[0])
    safe = native_valid & ((missing == 0) & complete).reshape(lon.shape)
    return lon, lat, heights, safe, native_valid, radius


def write_grid(name, z, valid, scale, dtype):
    values = np.zeros(z.shape, dtype=dtype)
    if scale:
        quantized = np.rint(z[valid]/scale)
        assert quantized.min() >= np.iinfo(dtype).min and quantized.max() <= np.iinfo(dtype).max
        values[valid] = quantized
        error = values[valid].astype(float)*scale-z[valid]
    else:
        values[valid] = z[valid]
        error = values[valid].astype(float)-z[valid]
    path = DATA/f'work/{name}.bin.gz'
    path.write_bytes(gzip.compress(values.tobytes(order='C'), compresslevel=9, mtime=0))
    mask = DATA/f'work/{name}.valid.gz'
    mask.write_bytes(gzip.compress(np.packbits(valid.ravel(), bitorder='little').tobytes(), compresslevel=9, mtime=0))
    return {'id':name, 'height':object_file(path), 'validity':object_file(mask),
            'width':z.shape[1], 'heightRows':z.shape[0], 'encoding':dtype,
            'scaleMetres':scale or 1, 'compression':'gzip', 'byteOrder':'little',
            'decodedHeightBytes':values.nbytes, 'decodedMaskBytes':(valid.size+7)//8,
            'validPosts':int(valid.sum()), 'quantizationMaxAbsMetres':float(abs(error).max()),
            'quantizationRmseMetres':float(np.sqrt(np.mean(error**2)))}


def interpolation_error(z, valid, reference):
    lon, lat, truth, truth_valid, _, _ = reference
    n = z.shape[0]
    u = (lon-BBOX[0])/(BBOX[2]-BBOX[0])*(n-1)
    v = (lat-BBOX[1])/(BBOX[3]-BBOX[1])*(n-1)
    i, j = np.minimum(np.floor(u).astype(int),n-2), np.minimum(np.floor(v).astype(int),n-2)
    u, v = u-i, v-j
    predicted = np.zeros(lon.shape)
    safe = truth_valid.copy()
    for dy, dx, weight in [(0,0,(1-u)*(1-v)),(0,1,u*(1-v)),(1,0,(1-u)*v),(1,1,u*v)]:
        safe &= valid[j+dy,i+dx] | (weight < 1e-10)
        predicted += weight*z[j+dy,i+dx]
    error = predicted[safe]-truth[safe]
    return {'comparedPosts':int(safe.sum()), 'rmseMetres':float(np.sqrt(np.mean(error**2))),
            'p95AbsMetres':float(np.quantile(abs(error),.95)), 'maxAbsMetres':float(abs(error).max())}


def main():
    source = load_dem()
    reference = grid(1000,source)
    products, measurements = [], []
    for n in [251,501,1001]:
        lon, lat, heights, valid, native_valid, radius = grid(n,source)
        for label, scale, dtype in [('dm',.1,'<i2'), ('cm',.01,'<i4'), ('float',None,'<f4')]:
            product = write_grid(f'nzvd2016-{n}-{label}',heights,valid,scale,dtype)
            product.update(verticalCrs='EPSG:7839', horizontalCrs='EPSG:4167')
            products.append(product)
        measurements.append({'postsPerSide':n, 'nativeValidPosts':int(native_valid.sum()),
                             'conservativeValidPosts':int(valid.sum()), 'supportRadiusMetres':radius,
                             'interpolationVsNative1mSamples':interpolation_error(heights,valid,reference),
                             'postSamplingProcessingErrorMetres':0.0})
        if n == 501:
            geoid = Geoid()
            controls = geoid.controls()
            dump(DATA/'provenance/geoid-controls.json',controls)
            separation = geoid.separation(lon,lat)
            candidate = write_grid('nzgd2000-ellipsoidal-501-dm', heights+separation,valid,.1,'<i2')
            candidate.update(verticalCrs='NZGD2000 ellipsoidal (EPSG:4959 3D)', horizontalCrs='EPSG:4167',
                             rendererReady=False, operation='h_NZGD2000 = H_NZVD2016 + N_NZGeoid2016',
                             validSeparationRangeMetres=[float(separation[valid].min()),float(separation[valid].max())])
            products.append(candidate)
            np.savez(DATA/'work/default-grid.npz', heights=heights, valid=valid)
    dump(DATA/'provenance/grid-products.json',products)
    dump(DATA/'provenance/resolution-measurements.json',measurements)
    print(json.dumps(measurements,indent=2))


if __name__ == '__main__':
    main()
