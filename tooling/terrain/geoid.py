"""Authoritative SID parser; bilinear separation, h_NZGD2000 = H_NZVD2016 + N."""
import io
import xml.etree.ElementTree as ET
import zipfile
import numpy as np
from common import DATA, dump


class Geoid:
    def __init__(self):
        self.archive = zipfile.ZipFile(DATA/'raw/geoid/nzgeoid2016_sid.zip')
        raw = self.archive.read('NZGeoid2016 sid/New_Zealand_Quasigeoid_2016.sid').decode()
        header, values = raw.split('\n', 1)
        rows, cols, self.north, self.west, dy, dx = map(float, header.split())
        self.dy, self.dx = dy/60, dx/60
        self.grid = np.fromstring(values, sep=' ').reshape(int(rows), int(cols))

    def separation(self, lon, lat):
        x, y = (np.asarray(lon)-self.west)/self.dx, (self.north-np.asarray(lat))/self.dy
        assert np.all((x >= 0) & (x <= self.grid.shape[1]-1))
        assert np.all((y >= 0) & (y <= self.grid.shape[0]-1))
        i = np.minimum(np.floor(x).astype(int), self.grid.shape[1]-2)
        j = np.minimum(np.floor(y).astype(int), self.grid.shape[0]-2)
        u, v = x-i, y-j
        return ((1-v)*((1-u)*self.grid[j,i]+u*self.grid[j,i+1])
                + v*((1-u)*self.grid[j+1,i]+u*self.grid[j+1,i+1]))

    def controls(self):
        xlsx = zipfile.ZipFile(io.BytesIO(self.archive.read('NZGeoid2016 sid/Test points.xlsx')))
        ns = {'s':'http://schemas.openxmlformats.org/spreadsheetml/2006/main'}
        strings = [''.join(e.itertext()) for e in ET.fromstring(xlsx.read('xl/sharedStrings.xml'))]
        results = []
        for row in ET.fromstring(xlsx.read('xl/worksheets/sheet1.xml')).findall('.//s:row', ns):
            values = {}
            for cell in row:
                val = cell.find('s:v', ns)
                if val is not None:
                    values[''.join(c for c in cell.attrib['r'] if c.isalpha())] = (
                        strings[int(val.text)] if cell.attrib.get('t') == 's' else float(val.text))
            if values.get('A') != 'NZGD2000 – NZVD2016':
                continue
            n = float(self.separation(values['D'], values['C']))
            residual = values['E'] - n - values['F']
            results.append({'id': values['B'], 'lat': values['C'], 'lon': values['D'],
                            'h': values['E'], 'H': values['F'], 'N': n, 'residualMetres': residual})
        assert len(results) == 16
        assert max(abs(r['residualMetres']) for r in results) < 0.0031
        return results


if __name__ == '__main__':
    controls = Geoid().controls()
    dump(DATA/'provenance/geoid-controls.json', controls)
    print('controls', len(controls), 'max residual', max(abs(r['residualMetres']) for r in controls))
