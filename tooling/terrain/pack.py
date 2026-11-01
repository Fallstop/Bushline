"""Independent versioned add-on, original evidence bundle and exact size contracts."""
import gzip
import io
import json
import tarfile
from common import ROOT, DATA, BBOX, dump, object_file, sha


def main():
    grids = json.loads((DATA/'provenance/grid-products.json').read_text())
    imagery = json.loads((DATA/'provenance/imagery-measurements.json').read_text())['products']
    inventory = json.loads((DATA/'provenance/inputs.lock.json').read_text())
    evidence = [r['name'] for r in inventory if not r['name'].startswith('ranges/')
                and not r['name'].endswith(('.zip','.gtx'))]
    buffer = io.BytesIO()
    with tarfile.open(fileobj=buffer,mode='w') as archive:
        for name in sorted(evidence):
            raw = (DATA/'raw'/name).read_bytes()
            info = tarfile.TarInfo(name)
            info.size, info.mtime, info.mode = len(raw),0,0o644
            archive.addfile(info,io.BytesIO(raw))
    path = DATA/'work/source-evidence.tar.gz'
    path.write_bytes(gzip.compress(buffer.getvalue(),compresslevel=9,mtime=0))
    evidence_product = object_file(path)
    ledger = json.loads((DATA/'provenance/transfers.json').read_text())
    defaults = ['nzvd2016-501-dm','aerial-pmtiles-z14','terrain-drape-1024']
    selected = next(p for p in grids if p['id'] == defaults[0])
    total = selected['height']['bytes']+selected['validity']['bytes']+evidence_product['bytes']
    total += sum(p['bytes'] for p in imagery if p['id'] in defaults)
    manifest = {
        'schemaVersion':1,'fixtureId':'anchorage-terrain-2026.11.01.1',
        'integrationReady':False,'requestedBounds':BBOX,'synthetic':False,
        'independentOf':'Existing six-object Anchorage fixture; no changes or dependencies',
        'defaults':defaults,'defaultTotalBytesIncludingEvidence':total,
        'heightContract':{
            'horizontalCrs':'EPSG:4167 NZGD2000 geographic, longitude/latitude degrees',
            'profileVerticalCrs':'EPSG:7839 NZVD2016, metres',
            'bounds':BBOX,'samplePositions':'posts on bounds, inclusive both ends',
            'coordinates':'lon=west+col*(east-west)/(width-1); lat=south+row*(north-south)/(heightRows-1)',
            'rowOrder':'south-to-north','columnOrder':'west-to-east','layout':'row-major',
            'heightEncoding':'gzip compressed signed little-endian integers times scaleMetres; float variants IEEE754',
            'validityEncoding':'gzip compressed packed bits, least significant bit first; row-major; zero padding',
            'nodata':'mask bit 0; numeric storage 0 is a placeholder, NEVER sea level or a valid sample',
            'sampling':'nearest native 1m source pixel at each post; no smoothing, no void filling',
            'validity':'Native nodata dilated by resolution-specific support radius, including source edges. Conservative undercoverage permits interpolation without bridging native holes.',
            'interpolation':'bilinear only when every positive-weight post is valid; outside bounds returns missing'},
        'grids':grids,'imagery':imagery,'evidence':evidence_product,
        'attribution':{
            'dem':'Tasman District Council; LiDAR produced by Aerial Surveys, hosted/processed by Toitū Te Whenua LINZ. CC BY 4.0. NZ capture 7–17 August 2023.',
            'imagery':'Aerial imagery © Tasman District Council; Aerial Surveys producer; Toitū Te Whenua LINZ host/processor. CC BY 4.0. Selected items carry UTC capture interval 2024-12-05T11:00Z to 2025-03-26T11:00Z (NZ 6 Dec 2024–27 Mar 2025); not satellite/current imagery.',
            'licenceUrl':'https://creativecommons.org/licenses/by/4.0/',
            'changes':'Bounded crops, native DEM post sampling, conservative validity erosion, quantization/gzip; imagery overview selection, reprojection, nearest resampling, PNG and terrain-support masking.',
            'geoid':'LINZ authoritative NZGeoid2016 SID, immutable GitHub revision d2819dcd09d5d556c74d098ba932fd3893372cf6, byte-checked against official LINZ SID; candidate retains NZGD2000 frame.'},
        'acquisition':{'capBytes':ledger['capBytes'], 'receivedBodyBytes':sum(e['receivedBodyBytes'] for e in ledger['entries']),
                       'chargedBytes':sum(e['chargedBytes'] for e in ledger['entries']),
                       'requests':len(ledger['entries']),'dependencyDownloadBytes':0,
                       'accounting':ledger['accounting']},
        'gates':['WGS84 realisation/epoch transformation or explicitly bounded approximation before WGS84-only renderer use; NZGD2000 candidate is NOT WGS84.',
                 'Native decoder/mask/row direction and offline PMTiles/drape rendering tests; no native integration performed.',
                 'WorldWind NoGeoid must replace EGM96; coastal mesh holes/picking and device performance remain unverified.',
                 'Not a complete route or complete rectangular elevation coverage. Profiles outside conservative mask return missing.'],
        'processingEvidence':['data/anchorage-terrain/provenance/resolution-measurements.json',
                              'data/anchorage-terrain/provenance/imagery-measurements.json',
                              'data/anchorage-terrain/provenance/geoid-verification.json']}
    dump(DATA/'manifest.json',manifest)
    print('default delivery bytes',total)


if __name__ == '__main__':
    main()
