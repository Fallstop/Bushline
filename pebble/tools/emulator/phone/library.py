"""The Library of the emulator's Bushline: LIST 2, ROUTE 1 and 4, SHOW, and what it takes over from the phone
script by LINE (docs/formats.md, "Bushline's own app"). library.mjs makes what the watch gets of a GPX file."""

import json
import struct
import subprocess
import time
import zlib
from pathlib import Path

LINE, LIST_YOURS, ROUTE_YOURS, ROUTE_RECORDED = 11, 16 + 2, 24 + 1, 24 + 4  # bits in what it answers
GUIDE, YOURS, RECORDED = 0, 1, 4  # whose route
KIND = {YOURS: 12, RECORDED: 13}  # of its row
HAVE, SEND, GIVEN = range(3)
MOST, FULL, PIECES = 30, 15, 4
PATIENCE = 3  # seconds without a word, before it asks again
NUMBER = 0x4C494221  # of this installation
LIBRARY = Path(__file__).parent.parent / "library.mjs"


class Library:
    def __init__(self, log):
        self.log = log
        self.file, self.has = None, []
        self.takes, self.order, self.show = False, None, None
        self.offers, self.given, self.partial, self.again, self.began = None, [], {}, 0, {}

    def told(self, now):
        """What emu.py says of it."""
        if now.get("library") != self.file:
            self.file = now["library"]
            self.has = json.loads(Path(self.file).read_text())
            self.log(f"Bushline's Library has {len(self.has)}")
        self.takes = bool(now.get("takes"))
        order = now.get("shows")
        if order and order != self.order:
            self.show = struct.pack("<BIB", order["from"], order["id"], len(order["name"].encode())) + order["name"].encode()
        self.order = order

    def answers(self):
        if not self.file:
            return 0
        return 1 << LINE | 1 << LIST_YOURS | 1 << ROUTE_YOURS | 1 << ROUTE_RECORDED

    def rows(self, room):
        out = b"\2"
        for one in self.has[:MOST]:
            row = bytes.fromhex(one["row"])
            if len(out) + len(row) > room:
                break
            out += row
        return out

    def gives(self, kind, number):
        for one in self.has:
            if one["id"] == number and one["kind"] == KIND[kind]:
                return bytes.fromhex(one["route"])
        return b""

    # --- What it takes over

    def opens(self):
        """The watch app does. It asks once what there is, and goes on with what it has the beginning of."""
        self.offers, self.given, self.again = None, [], 0

    def wants(self):
        """What it says to the script now, or nothing."""
        if not self.takes or not self.file or time.time() < self.again:
            return b""
        if self.given:
            return struct.pack("<BI", GIVEN, self.given.pop(0))
        if self.offers is None:
            self.again = time.time() + PATIENCE
            return struct.pack("<BI", HAVE, NUMBER)
        for number, kind, length, crc in self.offers:
            if self.known(number):
                continue
            if self.partial.get(number, (None,))[0] != crc:
                self.partial[number] = crc, b""
                self.began[number] = time.time()
            at = len(self.partial[number][1])
            self.wanted = min(length, at + PIECES * 200)
            self.again = time.time() + PATIENCE
            self.log(f"Bushline asks for {number} from {at} of {length}")
            return struct.pack("<BIIB", SEND, number, at, PIECES)
        if len(self.offers) == FULL:
            self.offers = None
        else:
            self.again = time.time() + 1e9
        return b""

    def known(self, number):
        return any(one["id"] == number for one in self.has)

    def hears(self, body):
        if body[0] == HAVE:
            self.offers, self.again = list(struct.iter_unpack("<IBII", body[1:])), 0
            self.given = [number for number, *_ in self.offers if self.known(number)]
            self.log(f"Bushline is offered {[(number, kind, length) for number, kind, length, _ in self.offers]}")
        elif body[0] == SEND and self.offers:
            number, at = struct.unpack("<II", body[1:9])
            crc, had = self.partial.get(number, (None, b""))
            offer = next((one for one in self.offers if one[0] == number and one[3] == crc), None)
            if not offer or at != len(had):
                return
            had += body[9:]
            self.partial[number] = crc, had
            if len(had) >= self.wanted:
                self.again = 0
            if len(had) >= offer[2]:
                self.takes_in(number, offer[1], crc, had)

    def takes_in(self, number, kind, crc, whole):
        del self.partial[number]
        self.again = time.time() + PATIENCE  # library.mjs takes a moment
        if zlib.crc32(whole) != crc:
            self.log(f"Bushline got {number} wrong")
            return
        took = time.time() - self.began.pop(number)
        made = subprocess.run(["node", LIBRARY, str(kind), str(number)], input=whole.hex(), capture_output=True, text=True)
        if made.returncode:
            self.log(made.stderr)
            return
        one = json.loads(made.stdout)
        self.has = sorted([one, *self.has], key=lambda one: -one["when"])
        self.given.append(number)
        self.again = 0
        self.log(f"Bushline took {one['name']}: {len(whole)} bytes in {took:.1f} s")
