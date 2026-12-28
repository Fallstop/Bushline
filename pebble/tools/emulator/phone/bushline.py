"""Bushline's own app on the emulator's phone, as far as the watch can tell: it hears every message that
the phone script does, acknowledges it, says what it answers, and answers TILES and KEEP from a grid pack
(docs/formats.md, "Messages"), of its walk what walk.py has and of its Library what library.py has. emu.py writes
in a file what is to become of it."""

import json
import os
import struct
import time
import zlib
from uuid import UUID

from library import RECORDED, YOURS, Library
from walk import BACK, GONE, PLAN, Walk

HELLO, TILES, LIST, ROUTE, KEEP, PHONE, LINE = 1, 3, 4, 6, 8, 10, 11
READY, SHOW, SORRY = 0x81, 0x8C, 0x8F
ROUTES = 24  # the bit in what it answers of the first kind of route
BY_APP = 0x40
TYPE, BODY, ROOM = 10000, 10001, 10002
NO_NETWORK, ON_PHONE = 3, 8
PAGE = 32
START = 0.3  # seconds for the phone to start it when the watch opens
QUIET = 1  # seconds without another question, for it to speak to the script


class Pack:
    """Tiles by level, column and row."""

    def __init__(self, path):
        self.file = open(path, "rb")
        assert self.read(0, 12) == b"BUSHGRID" + struct.pack("<I", 1), f"{path} is no grid pack"
        head = json.loads(self.read(20, *struct.unpack("<I", self.read(16, 4))))
        self.layers = {layer["unit"]: layer for layer in head["layers"]}

    def read(self, at, length):
        self.file.seek(at)
        return self.file.read(length)

    def block(self, unit, x, y):
        layer = self.layers[unit]
        column, row = x // PAGE - layer["x0"], y // PAGE - layer["y0"]
        if not (0 <= column < layer["cols"] and 0 <= row < layer["rows"]):
            return b""
        at, = struct.unpack("<I", self.read(layer["table"] + 4 * (row * layer["cols"] + column), 4))
        if not at:
            return b""
        lengths = struct.unpack(f"<{PAGE * PAGE}H", self.read(at, 2 * PAGE * PAGE))
        slot = y % PAGE * PAGE + x % PAGE
        return self.read(at + 2 * PAGE * PAGE + sum(lengths[:slot]), lengths[slot])

    def tile(self, level, x, y):
        block = self.block(4 << level, x // 4, y // 4)
        if not block:
            return b""
        lengths, i = struct.unpack("<16H", block[:32]), y % 4 * 4 + x % 4
        at = 32 + sum(lengths[:i])
        return block[at : at + lengths[i]]


class App:
    def __init__(self, runner):
        import gevent
        from gevent.event import Event

        self.runner, self.messages = runner, runner.appmessage
        self.told, self.state, self.pack, self.left = None, "off", None, 0
        self.said = self.open = self.greets = False
        self.answered, self.room, self.line = 0, 0, b""  # what it last said that it answers
        self.jobs, self.word, self.walk, self.wants = {}, {}, Walk(), []
        self.library, self.asked = Library(runner.log_output), 0
        self.sleep, self.wake, self.landed = gevent.sleep, Event(), Event()
        self.messages.register_handler("appmessage", self.hear)
        for word in "ack", "nack":
            self.messages.register_handler(word, lambda number, _, word=word: self.acknowledged(number, word))
        start, stop = runner.pebble.handle_start, runner.pebble.handle_stop

        def on_start(uuid):
            start(uuid)
            if self.told and uuid == UUID(self.told["uuid"]):
                self.open, self.said = True, False
                self.library.opens()
                gevent.spawn_later(START, self.greet)

        def on_stop(uuid):
            stop(uuid)
            if self.told and uuid == UUID(self.told["uuid"]):
                self.open = self.said = False
                self.jobs.clear()

        runner.pebble.handle_start, runner.pebble.handle_stop = on_start, on_stop
        gevent.spawn(self.mind)
        gevent.spawn(self.work)

    def mind(self):
        """Looks whether emu.py has something new to say of it."""
        while True:
            try:
                with open(os.environ["EMU_APP"]) as f:
                    told = json.load(f)
            except (OSError, ValueError):
                told = None
            if told and told != self.told:
                if told["pack"] != (self.told or {}).get("pack"):
                    self.pack = Pack(told["pack"])
                self.told = told
                self.walk.told(told.get("walk"))
                self.library.told(told)
                self.left = told["after"]
                self.becomes("on" if self.left else told["state"])
            if self.talks():
                self.wake.set()
            self.sleep(0.05)

    def becomes(self, state):
        if state != self.state:
            self.runner.log_output(f"Bushline's app is {state}")
        starts = state == "on" and self.state in ("off", "dead")
        self.state = state
        if state in ("off", "dead"):
            self.jobs.clear()
            self.wants.clear()
            self.walk.stop()
        if starts:
            self.said = False
            if self.open:
                self.greet()

    def greet(self):
        if self.state in ("on", "silent") and not self.said:
            self.said = self.greets = True
            self.wake.set()

    def hear(self, number, uuid, message):
        from libpebble2.protocol.appmessage import AppMessage, AppMessageACK, AppMessageNACK

        if self.state == "off" or uuid != UUID(self.told["uuid"]):
            return
        # The service acknowledges it for the script, after this.
        word = AppMessageNACK() if self.state == "dead" else AppMessageACK()
        self.runner.pebble.pebble.send_packet(AppMessage(transaction_id=number, data=word))
        if self.state == "dead":
            return
        self.open = True
        kind, body = message[TYPE], bytes(message.get(BODY, b""))
        if kind & ~BY_APP != LINE:
            self.asked = time.time()
        elif kind & BY_APP:
            self.library.hears(body)
        if kind == HELLO:
            self.said = False
        self.greet()
        if kind in (TILES | BY_APP, KEEP | BY_APP):
            names = [struct.unpack("<BHH", body[i : i + 5]) for i in range(0, len(body), 5)]
            self.jobs[kind & ~BY_APP] = {"names": names, "room": message[ROOM], "lacks": 0}
            self.wake.set()
        if kind in (PHONE | BY_APP, ROUTE | BY_APP, LIST | BY_APP):
            what, number = struct.unpack("<BI", body[:5])
            self.room = message[ROOM]
            self.runner.log_output(f"Bushline's app is asked {kind & ~BY_APP}: {what} {number}")
            self.wants.append((kind & ~BY_APP, what, number))
            self.wake.set()

    def acknowledged(self, number, word):
        self.word[number] = word
        self.landed.set()

    def send(self, kind, body):
        """Whether the watch took it. It may be busy, or not yet listen."""
        from libpebble2.services.appmessage import ByteArray, Uint8

        for _ in range(4):
            # The words on the script's messages come here too.
            self.word.clear()
            number = self.messages.send_message(UUID(self.told["uuid"]), {TYPE: Uint8(kind | BY_APP), BODY: ByteArray(body)})
            for _ in range(100):
                if number in self.word:
                    break
                self.landed.clear()
                self.landed.wait(0.1)
            if self.word.get(number) == "ack":
                return True
            self.sleep(0.4)
        return False

    def work(self):
        """One message at a time, the next when the watch has the last."""
        while True:
            self.wake.wait()
            self.wake.clear()
            while self.state == "on" and (self.greets or self.wants or self.jobs or self.talks()):
                answers = self.answers()
                if self.greets or answers != self.answered:
                    self.greets, self.answered = False, answers
                    edition = zlib.crc32(os.path.basename(self.told["pack"]).encode()) if self.pack else 0
                    self.send(READY, struct.pack("<BII", 1, edition, answers))
                    self.send(PHONE | 0x80, self.walk.word())
                elif self.wants:
                    self.walks(*self.wants.pop(0))
                elif self.walk.news():
                    self.send(PHONE | 0x80, self.walk.word())
                elif self.jobs:
                    self.answer(min(self.jobs))
                else:
                    self.speak()

    def talks(self):
        """Whether it has something to say that nobody asked for."""
        if self.state != "on" or not self.said:
            return False
        if not self.line and time.time() - self.asked > QUIET:
            self.line = self.library.wants()
        return self.walk.news() or self.library.show or self.line

    def speak(self):
        if self.library.show:
            show, self.library.show = self.library.show, None
            self.send(SHOW, show)
        elif self.line:
            line, self.line = self.line, b""
            self.send(LINE | 0x80, line)

    def answers(self):
        back = self.walk.under_way() << ROUTES + BACK
        return (1 << TILES | 1 << KEEP if self.pack else 0) | 1 << PHONE | 1 << ROUTES + PLAN | back | self.library.answers()

    def walks(self, kind, what, number):
        """What the watch wants of its walk, of its Library or of its routes."""
        if kind == LIST:
            self.send(LIST | 0x80, self.library.rows(self.room))
        elif kind == PHONE:
            if self.walk.asked(what, number):
                self.send(PHONE | 0x80, self.walk.word())
            else:
                self.send(SORRY, bytes([PHONE, ON_PHONE]))
        elif blob := self.library.gives(what, number) if what in (YOURS, RECORDED) else self.walk.gives(what, number):
            self.send(ROUTE | 0x80, struct.pack("<BI", what, number) + blob)
        else:
            self.send(SORRY, bytes([ROUTE, GONE]))

    def answer(self, kind):
        job, page, count = self.jobs[kind], b"", 0
        while job["names"] and self.state == "on":
            level, x, y = job["names"][0]
            if 4 << level in self.told["lacks"]:
                job["lacks"] += 1
            else:
                tile = self.pack.tile(level, x, y)
                if len(page) + 7 + len(tile) > job["room"]:
                    break
                page += struct.pack("<BHHH", level, x, y, len(tile)) + tile
                count += 1
                self.gave()
            del job["names"][0]
        if page:
            self.runner.log_output(f"Bushline's app gives {count} tiles for {kind}")
            self.send(kind | 0x80, page)
        elif self.state == "on":
            del self.jobs[kind]
            if job["lacks"]:
                self.runner.log_output(f"Bushline's app lacks {job['lacks']} tiles for {kind}")
                self.send(SORRY, bytes([kind, NO_NETWORK]))

    def gave(self):
        """It may be told to go in the middle of its work."""
        self.left -= 1
        if self.left == 0:
            self.becomes(self.told["state"])


def patch(module):
    init = module.Runner.__init__

    def __init__(self, *args, **kwargs):
        init(self, *args, **kwargs)
        self.bushline = App(self)

    module.Runner.__init__ = __init__
