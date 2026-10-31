"""Tile screenshots side by side for review: sheet.py out.png a.png b.png ..."""
import sys
from PIL import Image

ims = [Image.open(n).resize((430, 860)) for n in sys.argv[2:]]
out = Image.new("RGB", (sum(i.width for i in ims) + 10 * (len(ims) - 1), 860), "white")
x = 0
for i in ims:
    out.paste(i, (x, 0))
    x += i.width + 10
out.save(sys.argv[1])
