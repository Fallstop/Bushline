"""Aligned 1:1 and 2x nearest crops for every mode, one HTML comparison page and per-sheet contact sheets."""
import html
import json
import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFont

sys.path.insert(0, str(Path(__file__).resolve().parent))
from common import COMPARE, MODES, OUT, decode, enc_path, load_json  # noqa: E402

CROPS = Path(__file__).resolve().parent / 'crops.json'
CAPTION = 34


def crop_all(c, rows):
    size = c.get('size', 128)
    out = {}
    for mode in MODES:
        p = enc_path(mode, c['z'], c['sheet'], c['x'], c['y'])
        tile = decode(p.read_bytes())[0]
        a = tile[c['py']:c['py'] + size, c['px']:c['px'] + size]
        assert a.shape == (size, size, 3), (c, a.shape)
        out[mode] = dict(rgb=a, bytes=p.stat().st_size, row=rows[(mode, c['sheet'], c['z'], c['x'], c['y'])])
    ref = out['png']['rgb'].astype(np.float64)
    d = Path('crops') / c['id']
    (COMPARE / d).mkdir(parents=True, exist_ok=True)
    for mode, o in out.items():
        e = o['rgb'].astype(np.float64) - ref
        o.update(rmse=float(np.sqrt((e * e).mean())), mae=float(np.abs(e).mean()),
                 one=str(d / f'{mode}-1x.png'), two=str(d / f'{mode}-2x.png'))
        im = Image.fromarray(o['rgb'])
        im.save(COMPARE / o['one'])
        im.resize((size * 2, size * 2), Image.NEAREST).save(COMPARE / o['two'])
    return out


def page(crops, results, summary):
    css = ('body{font:14px system-ui,sans-serif;margin:16px;background:#f4f4f2;color:#111}'
           'table{border-collapse:collapse}td{vertical-align:top;padding:4px 6px}'
           'img{image-rendering:pixelated;display:block}.cap{font-size:12px;line-height:1.35}'
           'h2{margin:28px 0 4px;font-size:16px}.note{color:#444;max-width:1100px}'
           'th{font-size:12px;text-align:left;padding:2px 6px}')
    parts = [f'<!doctype html><meta charset="utf-8"><title>Topo50 codec comparison</title><style>{css}</style>',
             '<h1>Topo50 codec comparison: aligned crops</h1>',
             '<p class="note">Each row shows one crop of a 512 px Web Mercator tile, identical in every mode. '
             'Images are lossless PNG copies of the decoded pixels, at 2× nearest neighbour (top) and 1:1 (below). '
             '“Tile” is the encoded size of the whole tile that contains the crop. RMSE/MAE are RGB error in 0–255 '
             'units against the lossless PNG reference, an error magnitude and not a perceptual score. '
             f'Encoded {html.escape(results["measuredAt"])}; Pillow {results["pillow"]}, libavif {results["libavif"]}, '
             f'libwebp {results["libwebp"]}. Source: LINZ Topo50, CC BY 4.0, see report.</p>']
    for c, out in crops:
        parts.append(f'<h2>{html.escape(c["id"])}: {html.escape(c["feature"])}</h2>'
                     f'<p class="note">{html.escape(c["sheet"])} z{c["z"]}/{c["x"]}/{c["y"]}, crop at '
                     f'({c["px"]}, {c["py"]}), {c.get("size", 128)} px. {html.escape(c.get("note", ""))}</p>'
                     '<table><tr>' + ''.join(f'<th>{html.escape(MODES[m]["label"])}</th>' for m in MODES) + '</tr><tr>')
        for m, o in out.items():
            parts.append(f'<td><img src="{o["two"]}" alt="{m} 2x"><div class="cap">tile {o["bytes"] / 1e3:.1f} KB · '
                         f'crop RMSE {o["rmse"]:.2f} · MAE {o["mae"]:.2f}</div><img src="{o["one"]}" alt="{m} 1x"></td>')
        parts.append('</tr></table>')
    parts.append('<h2>Totals (all sampled tiles)</h2><table><tr><th>Mode</th>' + ''.join(
        f'<th>z{z} KB/tile</th><th>z{z} RMSE</th>' for z in (13, 12)) + '</tr>')
    for m in MODES:
        cells = ''.join(f'<td>{summary["table"][f"{m}|z{z}|all"]["bytesPerTile"] / 1e3:.1f}</td>'
                        f'<td>{summary["table"][f"{m}|z{z}|all"]["rmse"]:.2f}</td>' for z in (13, 12))
        parts.append(f'<tr><td>{html.escape(MODES[m]["label"])}</td>{cells}</tr>')
    parts.append('</table>')
    (COMPARE / 'index.html').write_text('\n'.join(parts) + '\n')


def contact_sheet(sheet, crops):
    font = ImageFont.load_default(size=13)
    size = max(c.get('size', 128) for c, _ in crops) * 2
    w, h = size + 8, size + CAPTION
    img = Image.new('RGB', (w * len(MODES) + 8, 22 + h * len(crops) + 18 * len(crops)), (244, 244, 242))
    draw = ImageDraw.Draw(img)
    for j, m in enumerate(MODES):
        draw.text((8 + j * w, 4), MODES[m]['label'], fill='black', font=font)
    y = 22
    for c, out in crops:
        draw.text((8, y), f"{c['id']}: {c['feature']} (z{c['z']}/{c['x']}/{c['y']})", fill='black', font=font)
        y += 18
        for j, (m, o) in enumerate(out.items()):
            img.paste(Image.open(COMPARE / o['two']), (8 + j * w, y))
            draw.text((8 + j * w, y + size + 2), f"tile {o['bytes'] / 1e3:.1f} KB\nRMSE {o['rmse']:.2f}",
                      fill='black', font=font)
        y += h
    path = COMPARE / f'contact-{sheet}.png'
    img.save(path)
    return path


def main():
    results = load_json(OUT / 'results.json')
    summary = load_json(OUT / 'summary.json')
    rows = {(r['mode'], r['sheet'], r['z'], r['x'], r['y']): r for r in results['rows']}
    crops = [(c, crop_all(c, rows)) for c in json.loads(CROPS.read_text())]
    page(crops, results, summary)
    for sheet in dict.fromkeys(c['sheet'] for c, _ in crops):
        print(contact_sheet(sheet, [(c, o) for c, o in crops if c['sheet'] == sheet]))
    stats = {c['id']: {m: dict(bytes=o['bytes'], rmse=round(o['rmse'], 3), mae=round(o['mae'], 3))
                       for m, o in out.items()} for c, out in crops}
    (COMPARE / 'crops.json').write_text(json.dumps(stats, indent=1) + '\n')
    print(COMPARE / 'index.html')


if __name__ == '__main__':
    main()
