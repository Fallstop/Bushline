"""Require the existing pinned maps environment; never install or download tools."""
import importlib.metadata
import platform
import subprocess
from common import ROOT, DATA, dump, sha


def main():
    assert platform.python_version() == '3.12.14'
    assert sha(ROOT/'tooling/maps/uv.lock') == '35f11c604c116fa79156e71bd23b0d276336a421715b1ba83ae935df990caac2'
    assert sha(ROOT/'tooling/maps/.tools/pmtiles') == 'a7e9ae10184d109c83f456ccdf6df4f3e2a64ba6cf69d9ed0f9f1840305055c1'
    versions = {'rasterio':'1.4.3','numpy':'2.5.4','pillow':'12.0.0','pmtiles':'3.7.0','shapely':'2.1.2'}
    for package,version in versions.items():
        assert importlib.metadata.version(package) == version
    from imagery import IMAGE
    subprocess.run(['docker','image','inspect',IMAGE],check=True,stdout=subprocess.DEVNULL)
    dump(DATA/'provenance/toolchain.json',{'python':platform.python_version(),'packages':versions,
         'gdalImage':IMAGE,'mapsUvLockSha256':sha(ROOT/'tooling/maps/uv.lock'),
         'pmtilesSha256':sha(ROOT/'tooling/maps/.tools/pmtiles'),
         'dependenciesDownloaded':False,'processingNetwork':'Docker --network=none; Python input restore cache-only unless explicit --acquire'})


if __name__ == '__main__':
    main()
