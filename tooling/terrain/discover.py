"""Archive primary datum/licence evidence before selecting input COGs."""
from common import fetch, get_json

BASES = {
    'dem': 'https://nz-elevation.s3.ap-southeast-2.amazonaws.com/tasman/abel-tasman-and-golden-bay_2023/dem_1m/2193/',
    'imagery': 'https://nz-imagery.s3.ap-southeast-2.amazonaws.com/tasman/tasman_2024-2025_0.25m/rgb/2193/',
}
EVIDENCE = {
    'survey.pdf': 'https://object.cloud.sdsc.edu/v1/AUTH_opentopography/www/metadata/NZ23_AbelTas_GB_metadata.pdf',
    'opentopography.html': 'https://portal.opentopography.org/datasetMetadata?otCollectionID=OT.012024.2193.1',
    'geoid.html': 'https://www.linz.govt.nz/products-services/geodetic/geodetic-software-and-downloads/geoid-transformation-grids',
    'geoid-repo.json': 'https://api.github.com/repos/linz/New-Zealand-Quasigeoid-2016-various-formats/commits/HEAD',
    'cc-by.html': 'https://creativecommons.org/licenses/by/4.0/legalcode.txt',
}
if __name__ == '__main__':
    for key, url in BASES.items():
        c = get_json(url + 'collection.json', key + '-collection.json', 8*1024**2)
        print(key, c['license'], len(c['links']), str(c)[:2000])
    for name, url in EVIDENCE.items():
        fetch(url, name, 8*1024**2)
