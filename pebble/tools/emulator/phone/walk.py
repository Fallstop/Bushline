"""The walk that Bushline records on the emulator's phone, and the route that it follows: PHONE, and ROUTE 3 and 5
(docs/formats.md, "Bushline's own app"). emu.py says what is done on the phone, and the watch what it wants."""

import json
import math
import os
import struct
import subprocess
import time
import zlib
from pathlib import Path

IDLE, RECORDS, PAUSED, STOPPED = range(4)
SAY, PAUSE, CARRY_ON, END = range(4)
BACK, PLAN = 3, 5
GONE = 5
EVERY = 12  # seconds between words of nothing but metres
ROUTE = Path(__file__).parent.parent / "route.mjs"


class Walk:
    def __init__(self):
        self.state, self.started, self.metres, self.line = IDLE, 0, 0.0, []
        self.route, self.blob = 0, b""
        self.order, self.stubborn = None, False
        self.said, self.when = None, 0

    def under_way(self):
        return self.state in (RECORDS, PAUSED)

    def word(self):
        self.when = time.time()
        self.said = struct.pack("<BBIII", self.state, bool(self.route), self.started, int(self.metres), self.route)
        return self.said

    def news(self):
        """Whether there is something to say now."""
        self.move()
        now = struct.pack("<BBII", self.state, bool(self.route), self.started, self.route)
        if self.said and now == self.said[:6] + self.said[10:]:
            return int(self.metres) != struct.unpack("<I", self.said[6:10])[0] and time.time() - self.when > EVERY
        return True

    def move(self):
        try:
            place = json.loads(Path(os.environ["EMU_POSITION"]).read_text())
            here = place["latitude"], place["longitude"]
        except (OSError, ValueError, KeyError):
            return
        if self.state != RECORDS or self.line and self.line[-1] == here:
            return
        if self.line:
            (a, b), (c, d) = self.line[-1], here
            self.metres += math.hypot((c - a) * 111000, (d - b) * 111000 * math.cos(math.radians(a)))
        self.line.append(here)

    def told(self, order):
        """What is done on the phone, by emu.py's word."""
        if not order or order["number"] == self.order:
            return
        self.order = order["number"]
        do = order["do"]
        self.stubborn = do == "refuses"
        if do in ("walks", "follows"):
            self.blob = bytes.fromhex(order["route"])
            # The same one has the same number whenever it is followed.
            self.route = zlib.crc32(self.blob)
        if do == "walks":
            self.state, self.started, self.metres, self.line = RECORDS, int(time.time()), 0.0, []
        elif self.started:
            wanted = {"pauses": PAUSE, "carries on": CARRY_ON, "ends": END}
            if do == "stops":
                self.stop()
            elif do in wanted:
                self.does(wanted[do])

    def stop(self):
        """Its process was new, and Android did not let it go on."""
        if self.under_way():
            self.state, self.route, self.blob = STOPPED, 0, b""

    def does(self, do):
        if do == PAUSE:
            self.state = PAUSED
        elif do == CARRY_ON:
            self.state = RECORDS
        elif do == END:
            self.state, self.started, self.metres, self.line = IDLE, 0, 0.0, []
            self.route, self.blob = 0, b""

    def asked(self, do, started):
        """Whether it does what the watch asks."""
        if do and self.stubborn:
            return False
        if self.under_way() and started == self.started:
            self.does(do)
        return True

    def gives(self, kind, number):
        """The route that the watch asks for, or nothing."""
        if kind == PLAN:
            return self.blob if number == self.route else b""
        if kind != BACK or number != self.started or len(self.line) < 2:
            return b""
        made = subprocess.run(["node", ROUTE, "Way back"], input=json.dumps(self.line[::-1]), capture_output=True, text=True)
        return bytes.fromhex(made.stdout)
