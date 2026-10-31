"""Bound preparation before uv installs or OCI pulls; no global packages."""
import json
import platform
import subprocess
from common import DATA, ROOT, dump, fetch, reserve, run

IMAGE = 'ghcr.io/osgeo/gdal@sha256:dab1ba40a7e1bae196db8ce29263f53478f24068eb07e6bb8ac3b2b8000dd9d0'
NOTICES = {
    'CC-BY-4.0.txt':'https://creativecommons.org/licenses/by/4.0/legalcode.txt',
    'ODbL-1.0.txt':'https://opendatacommons.org/licenses/odbl/1.0/odbl-10.txt',
    'LINZ-BP25.html':'https://www.linz.govt.nz/products-services/maps/new-zealand-topographic-maps/topo50-map-chooser/topo50-map-bp25-motueka',
}


def main():
    if platform.system() != "Linux" or platform.machine() != "x86_64":
        raise RuntimeError("This locked fixture toolchain targets Linux x86_64")
    for folder in ('raw','work','objects','provenance'):
        (DATA/folder).mkdir(parents=True,exist_ok=True)
    if not (DATA/'work/transfer-budget.json').exists():
        reserve(8*1024**2,'Allowance: discovery, documentation, registry metadata and headers')
        reserve(65*1024**2,'Locked Linux x86_64 CPython 3.12 wheels upper bound')
    inspect = subprocess.run(['docker','image','inspect',IMAGE],capture_output=True)
    if inspect.returncode:
        manifest = json.loads(run('docker','manifest','inspect',IMAGE))
        dump(DATA/'provenance/gdal-amd64-manifest.json',manifest)
        reserve(sum(layer['size'] for layer in manifest['layers'])+1024**2,
                'Pinned GDAL image compressed layers plus metadata')
        print(run('docker','pull',IMAGE),flush=True)
    for name,url in NOTICES.items():
        fetch(url,DATA/'provenance/notices'/name,512*1024)
    source = DATA/'provenance/protomaps-builds.json'
    fetch('https://build-metadata.protomaps.dev/builds.json',source,512*1024)
    if not any(b['key']=='20261031.pmtiles' for b in json.loads(source.read_text())):
        raise ValueError('Pinned Protomaps build aged out of catalogue; retain cached ranges or explicitly repin a new fixture revision')


if __name__=='__main__':
    main()
