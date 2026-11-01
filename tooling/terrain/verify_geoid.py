"""Check SID identity against authoritative download and alternate GTX representation."""
import hashlib
import zipfile
import numpy as np
import rasterio
from common import DATA, dump
from geoid import Geoid


def main():
    model = Geoid()
    member = 'NZGeoid2016 sid/New_Zealand_Quasigeoid_2016.sid'
    with zipfile.ZipFile(DATA/'raw/geoid/official-sid.zip') as archive:
        official = archive.read(member)
        assert official == model.archive.read(member)
    with rasterio.open(DATA/'raw/geoid/NZGeoid2016.gtx') as src:
        values = src.read(1)
        assert values.shape == model.grid.shape
        assert abs((src.transform * (.5,.5))[0] - model.west) < 1e-10
        assert abs((src.transform * (.5,.5))[1] - model.north) < 1e-10
        error = float(np.max(abs(values-model.grid)))
        assert error < .00001
    controls = model.controls()
    dump(DATA/'provenance/geoid-verification.json',{
        'sidMemberSha256':hashlib.sha256(official).hexdigest(),
        'officialAndPinnedGithubSidIdentical':True,'gtxMaxAbsDifferenceMetres':error,
        'gtxUsage':'Cross-check only; unsupported alternate format. All conversions use authoritative SID.',
        'controlsCount':len(controls),'maxAbsControlResidualMetres':max(abs(p['residualMetres']) for p in controls),
        'exception':'A2LD differs by 2.986mm; other 15 controls within 0.5mm. Not silently corrected; 3.1mm test threshold records observed mismatch, not geoid accuracy.',
        'operation':'h_NZGD2000 = H_NZVD2016 + N; bilinear, 1 arcminute SID grid',
        'frameGate':'No WGS84 realisation/epoch transformation or bounded frame approximation established. Candidate remains NZGD2000 ellipsoidal; never feed to WGS84-only adapter as-is. No EGM96.'})
    dump(DATA/'provenance/geoid-controls.json',controls)


if __name__ == '__main__':
    main()
