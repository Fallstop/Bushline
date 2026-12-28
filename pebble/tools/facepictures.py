# /// script
# dependencies = ["pillow", "websockets"]
# ///
"""Takes the pictures of the face for its settings page: uv run tools/facepictures.py [EMULATOR [PICTURE ...]]

Build the watchface first. Each picture is one layout at every width of the map, side by side.
Without PICTURE it takes them all. Several emulators can each take some at once.
"""

import json
import os
import subprocess
import sys
import tempfile
import time
from pathlib import Path

from PIL import Image
from websockets.sync.client import connect

PEBBLE = Path(__file__).resolve().parent.parent
PLACE = "-44.7308,168.1700,1290"  # Harris Saddle, on the Routeburn Track
SCREEN, LEVELS = 260, 5
LAYOUTS = ["faded", "ruled", "hands", "topo-stacked", "topo-tall", "white-stacked", "white-tall"]  # as in src/c/face.h
name = sys.argv[1] if len(sys.argv) > 1 else "faces"
# The watch starts at 10:08, when both hands are in full view.
hours, minutes = divmod(abs(ahead := time.gmtime().tm_hour * 60 + time.gmtime().tm_min - 608), 60)
os.environ["TZ"] = f"XXX{'-' if ahead < 0 else ''}{hours}:{minutes:02}"


def emulator(*steps):
    subprocess.run(["python3", PEBBLE / "tools/emulator/emu.py", name, *steps], check=True)


emulator("at", PLACE, "install", "watchface", "wait", "8")
state = Path(os.environ.get("EMU_ROOT", "/tmp/bushline-emu")) / name / "tmp/pb-emulator.json"
port = json.loads(state.read_text())["gabbro"]["4.44"]["pypkjs"]["port"]
uuid = json.loads((PEBBLE / "watchface/pebble.json").read_text())["pebble"]["uuid"]
with tempfile.TemporaryDirectory() as folder, connect(f"ws://localhost:{port}/config/{uuid}/bridge") as page:
    for title in sys.argv[2:] or LAYOUTS:
        wide = Image.new("RGB", (SCREEN * LEVELS, SCREEN))
        for level in range(LEVELS):
            settings = {"layout": LAYOUTS.index(title), "level": level, "line": 0, "often": 10}
            page.send(json.dumps({"id": 1, "method": "sendMessage", "target": "pkjs", "message": {"op": "save", "settings": settings}}))
            shot = Path(folder) / "shot.png"
            emulator("wait", "4", "shot", str(shot))
            wide.paste(Image.open(shot).convert("RGB"), (SCREEN * level, 0))
        wide.save(PEBBLE / f"watchface/config/pictures/{title}.webp", lossless=True, quality=100, method=6)
emulator("stop")
