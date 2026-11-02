"""List the z13 windows with the largest lossy error and write a preview montage for manual crop choice."""
import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw

sys.path.insert(0, str(Path(__file__).resolve().parent))
from common import OUT, decode, enc_path, load_json, load_rgb, ref_path, save_json  # noqa: E402

WIN, STEP, PER_SHEET = 128, 32, 10
SHOW = ('avif-q75-420', 'avif-q75-444', 'avif-q90-444')


def window_scores(err):
    c = np.pad(err.cumsum(0).cumsum(1), ((1, 0), (1, 0)))
    out = []
    for py in range(0, err.shape[0] - WIN + 1, STEP):
        for px in range(0, err.shape[1] - WIN + 1, STEP):
            s = c[py + WIN, px + WIN] - c[py, px + WIN] - c[py + WIN, px] + c[py, px]
            out.append((s / WIN / WIN, px, py))
    return out


def decoded(mode, t):
    return decode(enc_path(mode, t['z'], t['sheet'], t['x'], t['y']).read_bytes())[0]


def main():
    tiles = [t for t in load_json(OUT / 'tiles.json')['tiles'] if t['z'] == 13]
    picks = []
    for sheet in sorted({t['sheet'] for t in tiles}):
        cands = []
        for t in (t for t in tiles if t['sheet'] == sheet):
            ref = load_rgb(ref_path(13, sheet, t['x'], t['y'])).astype(np.int16)
            err = np.abs(decoded('avif-q75-444', t).astype(np.int16) - ref).mean(axis=2)
            cands += [(s, t, px, py) for s, px, py in window_scores(err)]
        cands.sort(key=lambda c: -c[0])
        chosen = []
        for s, t, px, py in cands:
            if all(t is not u or abs(px - qx) >= WIN or abs(py - qy) >= WIN for _, u, qx, qy in chosen):
                chosen.append((s, t, px, py))
            if len(chosen) == PER_SHEET:
                break
        picks += [dict(sheet=sheet, z=13, x=t['x'], y=t['y'], px=px, py=py, maeQ75x444=round(s, 2))
                  for s, t, px, py in chosen]
    save_json(OUT / 'hotspots.json', picks)
    cell = WIN * 2
    for sheet in sorted({p['sheet'] for p in picks}):
        rows = [p for p in picks if p['sheet'] == sheet]
        img = Image.new('RGB', (cell * (1 + len(SHOW)), (cell + 16) * len(rows)), 'white')
        draw = ImageDraw.Draw(img)
        for i, p in enumerate(rows):
            t = dict(z=13, sheet=sheet, x=p['x'], y=p['y'])
            arrays = [load_rgb(ref_path(13, sheet, p['x'], p['y']))] + [decoded(m, t) for m in SHOW]
            for j, a in enumerate(arrays):
                crop = Image.fromarray(a[p['py']:p['py'] + WIN, p['px']:p['px'] + WIN])
                img.paste(crop.resize((cell, cell), Image.NEAREST), (j * cell, i * (cell + 16) + 16))
            draw.text((2, i * (cell + 16)), f"#{i} {sheet} {p['x']}/{p['y']} @{p['px']},{p['py']} "
                      f"mae {p['maeQ75x444']}  [ref | {' | '.join(SHOW)}]", fill='black')
        img.save(OUT / f'hotspots-{sheet}.png')
    print(len(picks), 'candidates in', OUT)


if __name__ == '__main__':
    main()
