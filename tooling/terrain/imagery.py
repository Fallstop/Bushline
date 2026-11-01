"""Offline GDAL processing into PNG PMTiles and geographic RGBA drapes."""
import io
import json
import os
import subprocess
import numpy as np
import rasterio
from PIL import Image
from raster_mask import clip_tiles
from common import ROOT, DATA, BBOX, dump, object_file

IMAGE = 'ghcr.io/osgeo/gdal@sha256:dab1ba40a7e1bae196db8ce29263f53478f24068eb07e6bb8ac3b2b8000dd9d0'
PMTILES = ROOT/'tooling/maps/.tools/pmtiles'


def run(*args):
    return subprocess.run([str(a) for a in args], check=True, capture_output=True, text=True).stdout


def gdal(*args):
    return run('docker','run','--rm','--pull=never','--network=none',
               '--user',f'{os.getuid()}:{os.getgid()}','-v',f'{DATA}:/data',IMAGE,*args)


def main():
    paths = sorted((DATA/'work').glob('imagery-*.tif'))
    # Treat partial overview alpha as absent, never promote it to valid coverage.
    for path in paths:
        with rasterio.open(path) as src:
            arr, profile = src.read(), src.profile.copy()
        arr[3] = np.where(arr[3] == 255,255,0)
        arr[:3,arr[3] == 0] = 0
        out = DATA/'work'/('safe-'+path.name)
        with rasterio.open(out,'w',**profile) as dst:
            dst.write(arr)
            dst.colorinterp = (rasterio.enums.ColorInterp.red,rasterio.enums.ColorInterp.green,
                               rasterio.enums.ColorInterp.blue,rasterio.enums.ColorInterp.alpha)
    inputs = ['/data/work/safe-'+p.name for p in paths]
    gdal('gdalbuildvrt','-overwrite','/data/work/aerial.vrt',*inputs)
    products = []
    for zoom in [13,14]:
        out = DATA/f'work/aerial-z{zoom}.mbtiles'
        out.unlink(missing_ok=True)
        resolution = 156543.03392804097/2**zoom
        gdal('gdalwarp','-overwrite','-t_srs','EPSG:3857','-te_srs','EPSG:4326',
             '-te',*map(str,BBOX),'-tr',str(resolution),str(resolution),'-r','near',
             '-srcalpha','-dstalpha','-of','MBTiles','-co','TILE_FORMAT=PNG',
             '-co','ZOOM_LEVEL_STRATEGY=AUTO','/data/work/aerial.vrt','/data/work/'+out.name)
        gdal('gdaladdo','-r','nearest','/data/work/'+out.name,'2','4','8')
        clip_tiles(out)
        archive = out.with_suffix('.pmtiles')
        archive.unlink(missing_ok=True)
        run(PMTILES,'convert',out,archive)
        header = json.loads(run(PMTILES,'show',archive,'--header-json'))
        header['center'] = [173.05,-40.97,zoom]
        dump(DATA/'work/header.json',header)
        run(PMTILES,'edit',archive,'--header-json='+str(DATA/'work/header.json'))
        verification = run(PMTILES,'verify',archive)
        (DATA/f'work/verify-z{zoom}.log').write_text(verification)
        products.append({'id':f'aerial-pmtiles-z{zoom}', **object_file(archive),
                         'header':json.loads(run(PMTILES,'show',archive,'--header-json')),
                         'verification':'passed (official pmtiles verify)', 'tileSize':256,'encoding':'PNG RGBA',
                         'horizontalCrs':'EPSG:3857'})
    for size in [1024,2048]:
        tif = f'/data/work/drape-{size}.tif'
        gdal('gdalwarp','-overwrite','-t_srs','EPSG:4167','-te',*map(str,BBOX),
             '-ts',str(size),str(size),'-r','near','-srcalpha','-dstalpha',
             '/data/work/aerial.vrt',tif)
        with rasterio.open(DATA/f'work/drape-{size}.tif') as src:
            rgba = src.read().transpose(1,2,0)
        # WorldWind drape masks every texel whose four enclosing default posts are invalid.
        valid = np.load(DATA/'work/default-grid.npz')['valid']
        px = (np.arange(size)+.5)/size*500
        py = (1-(np.arange(size)+.5)/size)*500
        x, y = np.floor(px).astype(int), np.floor(py).astype(int)
        support = (valid[y[:,None],x] & valid[y[:,None]+1,x]
                   & valid[y[:,None],x+1] & valid[y[:,None]+1,x+1])
        rgba[:,:,3] = np.where(support,rgba[:,:,3],0)
        rgba[rgba[:,:,3] == 0,:3] = 0
        path = DATA/f'work/terrain-drape-{size}.png'
        Image.fromarray(rgba).save(path,compress_level=9)
        products.append({'id':f'terrain-drape-{size}', **object_file(path),
                         'width':size,'height':size,'bounds':BBOX,'horizontalCrs':'EPSG:4167',
                         'rowOrder':'north-to-south','samplePositions':'pixel centres; bbox is outer pixel edges',
                         'validPixels':int(np.count_nonzero(rgba[:,:,3])), 'encoding':'PNG RGBA',
                         'mask':'source overview alpha==255 AND all four enclosing default DEM posts valid'})
    # Numerical downsampling loss only; no survey or visual-quality claim.
    with rasterio.open(DATA/'work/drape-2048.tif') as src:
        truth = src.read().transpose(1,2,0)
    with rasterio.open(DATA/'work/drape-1024.tif') as src:
        small = src.read().transpose(1,2,0)
    expanded = np.repeat(np.repeat(small,2,axis=0),2,axis=1)
    common = (truth[:,:,3] == 255) & (expanded[:,:,3] == 255)
    error = truth[:,:,:3][common].astype(float)-expanded[:,:,:3][common]
    dump(DATA/'provenance/imagery-measurements.json',{
        'comparison':'1024 nearest drape expanded to 2048 vs 2048 source-overview warp; pre terrain mask',
        'comparedPixels':int(common.sum()),'rgbRmse8bit':float(np.sqrt(np.mean(error**2))),
        'rgbMeanAbs8bit':float(abs(error).mean()), 'products':products})
    print([(p['id'],p['bytes']) for p in products])


if __name__ == '__main__':
    main()
