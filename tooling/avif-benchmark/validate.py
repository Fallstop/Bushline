"""Audit retained sources and tiles; produce measured, scope-explicit accounting."""
import hashlib
import json
import statistics
import time
from pathlib import Path
import numpy as np
from PIL import Image
import rasterio
from common import DATA, RAW, save, sha
from raster import reference, tile_bounds, park
from encode import OPTIONS, work, identity


def timing(values):
    return dict(count=len(values),sum_s=sum(values),median_s=statistics.median(values),
                p95_s=float(np.percentile(values,95)),max_s=max(values))


def container_overhead(path):
    data=path.read_bytes()
    offset=0
    payload=0
    while offset<len(data):
        size=int.from_bytes(data[offset:offset+4],'big')
        kind=data[offset+4:offset+8]
        header=8
        if size==1:
            size=int.from_bytes(data[offset+8:offset+16],'big')
            header=16
        elif size==0:
            size=len(data)-offset
        assert header<=size<=len(data)-offset
        if kind==b'mdat':
            payload+=size-header
        offset+=size
    assert offset==len(data) and payload>0
    return len(data)-payload


def metadata_inventory(data, raw):
    metadata=[]
    for receipt in sorted(raw.rglob('*.receipt.json')):
        r=json.loads(receipt.read_text())
        body=receipt.with_name(receipt.name.removesuffix('.receipt.json'))
        if body.stat().st_size!=r['bytes'] or sha(body)!=r['sha256']:
            raise ValueError(f'Metadata body does not match receipt: {body}')
        metadata.append(dict(path=str(body.relative_to(data)),
             receipt_path=str(receipt.relative_to(data)),
             url=r['url'],sha256=r['sha256'],bytes=r['bytes']))
    return metadata


def main():
    started=time.time()
    records=json.loads((DATA/'work/index.json').read_text())
    selection=json.loads((DATA/'provenance/selection.json').read_text())
    sources=[]
    for s in selection['sources']:
        p=DATA/'sources'/f"{s['id']}.tiff"
        assert p.stat().st_size==s['bytes'] and sha(p)==s['sha256']
        receipt=json.loads(p.with_suffix('.receipt.json').read_text())
        assert receipt['sha256_verified'] and receipt['url']==s['url']
        with rasterio.open(p) as ds:
            sources.append(dict(id=s['id'],width=ds.width,height=ds.height,bands=ds.count,
                 dtype=ds.dtypes,compression=ds.compression.value,resolution=ds.res,
                 overviews=ds.overviews(1),image_structure=ds.tags(ns='IMAGE_STRUCTURE'),
                 bounds=list(ds.bounds),bytes=p.stat().st_size,
                 disk_bytes=p.stat().st_blocks*512,received_bytes=receipt['received_bytes']))
    assert len({(r['level'],r['x'],r['y']) for r in records})==len(records)
    expected={f"{r['level']}/{r['x']}/{r['y']}.avif" for r in records if r['bytes']}
    actual={str(p.relative_to(DATA/'tiles')) for p in (DATA/'tiles').rglob('*.avif')}
    assert expected==actual
    overheads={}
    for r in records:
        assert r['build_identity']==identity()
        if not r['bytes']:
            continue
        p=DATA/'tiles'/str(r['level'])/str(r['x'])/f"{r['y']}.avif"
        assert p.stat().st_size==r['bytes'] and sha(p)==r['sha256']
        overheads[(r['level'],r['x'],r['y'])]=container_overhead(p)
        with Image.open(p) as im:
            a=np.asarray(im.convert('RGBA'))
        assert a.shape==(1024,1024,4)
        assert hashlib.sha256(a[:,:,3].tobytes()).hexdigest()==r['alpha_sha256']
        assert np.count_nonzero(a[:,:,3])==r['valid_pixels']
    base=[r for r in records if r['level']==0]
    edges=[r for r in base if 0<r['valid_pixels']<1024**2]
    sample=(base[::max(1,len(base)//12)]+edges[::max(1,len(edges)//12)])[:28]
    for r in sample:
        a,mask,_=reference(tile_bounds(r['x'],r['y']))
        assert int(mask.sum())==r['park_pixels']
        assert np.count_nonzero(a[:,:,3])==r['valid_pixels']
        if r['bytes']:
            assert hashlib.sha256(a[:,:,3].tobytes()).hexdigest()==r['alpha_sha256']
            # Re-encode representative interiors/coasts to prove cached build identity.
            from encode import encode_array
            rebuilt=encode_array(a,DATA/'work/rebuild-check.avif')
            assert rebuilt['sha256']==r['sha256']
        assert work((0,r['x'],r['y']))==r
    pilot=json.loads((DATA/'provenance/pilot-source.json').read_text())
    a,_,_=reference(pilot['boundsNztm'],800,clip=False)
    original=np.asarray(Image.open(DATA/'pairs/anchorage-context-original.png').convert('RGBA'))
    assert np.array_equal(a,original), 'Pilot differs from retained pinned full COG'
    levels=[]
    for level in sorted({r['level'] for r in records}):
        rows=[r for r in records if r['level']==level and r['bytes']]
        levels.append(dict(level=level,resolution_m=.25*2**level,tile_count=len(rows),
                           bytes=sum(r['bytes'] for r in rows),
                           container_overhead_bytes=sum(overheads[(r['level'],r['x'],r['y'])] for r in rows),
                           valid_pixels=sum(r['valid_pixels'] for r in rows),
                           encode=timing([r['encode_s'] for r in rows]),
                           decode=timing([r['decode_s'] for r in rows])))
    park_pixels=sum(r['park_pixels'] for r in base)
    valid_pixels=sum(r['valid_pixels'] for r in base)
    index=DATA/'tiles/index.json'
    save(index,dict(crs='EPSG:2193',tile_size=1024,base_resolution_m=.25,
         x='floor(easting / (256 * 2**level))',y='floor(northing / (256 * 2**level))',
         rows='north to south within each tile',levels=levels,tiles=records,
         attribution='© Tasman District Council; Aerial Surveys; Toitū Te Whenua LINZ, CC BY 4.0. Crown Copyright: Department of Conservation Te Papa Atawhai 2026.',
         modifications='DOC park clip; lossy AVIF RGB with lossless alpha; conservatively masked BOX overviews from decoded children.'))
    metadata=metadata_inventory(DATA, RAW)
    save(DATA/'provenance/metadata-lock.json',metadata)
    collection=json.loads((RAW/'collection.json').read_text())
    doc=json.loads((RAW/'current-doc-item.json').read_text())
    save(DATA/'provenance/licenses.json',dict(imagery={k:collection[k] for k in ('id','title','license','providers')},
         boundary=dict(item=doc['id'],owner=doc['owner'],title=doc['title'],license_html=doc['licenseInfo'])))
    output_bytes=sum(l['bytes'] for l in levels)
    report=dict(scope='Entire exact DOC Abel Tasman National Park, no buffer',
        integration_ready=False,source_count=len(sources),sources=sources,
        source_bytes=sum(s['bytes'] for s in sources),
        received_source_body_bytes=sum(s['received_bytes'] for s in sources),
        source_disk_bytes=sum(s['disk_bytes'] for s in sources),
        retained_metadata_body_bytes=sum(m['bytes'] for m in metadata),
        vector_park_area_m2=park().area,raster_park_pixels=park_pixels,
        raster_park_area_m2=park_pixels*.25**2,source_valid_park_pixels=valid_pixels,
        source_valid_area_m2=valid_pixels*.25**2,missing_park_pixels=park_pixels-valid_pixels,
        missing_area_m2=(park_pixels-valid_pixels)*.25**2,
        coverage_fraction=valid_pixels/park_pixels,
        clipped_valid_raw_rgba_equivalent_bytes=valid_pixels*4,
        levels=levels,avif_bytes=output_bytes,index_bytes=index.stat().st_size,
        avif_container_overhead_bytes=sum(overheads.values()),
        avif_plus_index_bytes=output_bytes+index.stat().st_size,
        tile_directory_disk_bytes=sum(p.stat().st_blocks*512 for p in (DATA/'tiles').rglob('*') if p.is_file()),
        tile_count=sum(l['tile_count'] for l in levels),
        padded_base_pixels=levels[0]['tile_count']*1024**2,
        peak_worker_rss_kib=max(r['worker_peak_rss_kib'] for r in records),
        encode_run=json.loads((DATA/'work/encode-run.json').read_text()),
        download_run=json.loads((DATA/'work/download-run.json').read_text()),
        validation=dict(all_sources_sha256=True,all_avif_decoded=True,all_alpha_exact=True,
             sampled_rebuilt_tiles=len(sample),pilot_full_cog_match=True,seconds=time.time()-started),
        disk=dict(current_allocated_bytes=sum(p.stat().st_blocks*512 for p in DATA.rglob('*') if p.is_file()),
             note='No bulk intermediate mosaic; this retained footprint is a lower bound on peak. Worker RSS is per-process high-water, not aggregate peak.'))
    save(DATA/'report.json',report)
    save(DATA/'manifest.json',dict(format='Bushline experimental NZTM AVIF tile directory v1',
         integrationReady=False,report='report.json',index='tiles/index.json',
         index_sha256=sha(index),base_resolution_m=.25,levels=8,options=OPTIONS,
         bounds_nztm=park().bounds,source_manifest='provenance/selection.json',
         boundary='provenance/boundary-nztm.geojson',licenses='provenance/licenses.json'))
    print(json.dumps({k:v for k,v in report.items() if k not in ('sources','levels')},indent=2))

if __name__=='__main__':
    main()
