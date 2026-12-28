#!/usr/bin/env python3
"""Drives a watch emulator. Each has a name, and any number can run at once.

    emu.py NAME STEP [STEP ...]

Steps, done in order:
    install PROJECT      install and open a built project (app or watchface)
    at LAT,LON[,M]       put the phone there, M metres up
    lost MESSAGE         the phone has no position, and says so: "Location permission not granted"
    walk FILE,KMH,S      move the phone along a line of [[lat, lon], ...] for S seconds
    app WHAT             Bushline's own app on the phone, beside the phone script:
        from FILE            it is there, and answers from this pack of the map
        lacks 4,8,16         it has no tiles of so many metres a pixel. 0: it has them all
        silent[,N]           it hears all and answers nothing, once it has given N more tiles
        dead[,N]             the phone refuses messages for it, from then on
        off                  it is not on the phone
        on                   it is there again, newly started
        walks ROUTE          it begins to record a walk, of what the phone's position does from then on, and
                             follows a route: a line as for walk, whose name is the file's, one as docs/formats.md
                             has it, or - for none
        follows ROUTE        it follows this one, whether it records or not
        pauses, "carries on", ends
                             what is done with that walk on the phone
        stops                it can no longer record, as when Android has ended it. So it is after dead or off
        refuses              it does nothing with its walk that the watch asks for, until the next of these
        library DIR          its Library has the GPX files that are there. One with times is a recorded walk
        "takes walks"        it takes over what the phone script has and that lacks
        shows NAME           a route or walk of its Library, or of the guide, is shown on the watch from the phone
    press BUTTON         up, down, select or back
    hold BUTTON          the same for 0.8 s
    tap X,Y              touch the screen
    drag X,Y,X,Y[,MS]
    wait S
    shot FILE            a screenshot
    keep KEY=JSON        set one of the phone script's stored documents (PROJECT:KEY=JSON). Stops the emulator
    logs                 print what the app logged since the last time
    follow S             print it as it comes, for S seconds
    pebble ARGS          any other pebble command, e.g. "pebble emu-battery --percent 15"
    stop

EMU_ROOT says where the emulators keep their state. With EMU_ICOUNT=2 an emulator that starts
counts four nanoseconds for each instruction, so that times measured on it repeat.
"""

import dbm.dumb
import json
import math
import os
import re
import shlex
import shutil
import signal
import socket
import subprocess
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
PEBBLE = HERE.parent.parent
ROOT = Path(os.environ.get("EMU_ROOT", "/tmp/bushline-emu"))
SDK = Path.home() / ".local/share/pebble-sdk"
SCREEN = 260


class Emulator:
    def __init__(self, name):
        self.home = ROOT / name
        self.tmp = self.home / "tmp"
        self.data = self.home / "data"
        self.position = self.home / "position.json"
        self.app_file = self.home / "app.json"
        self.log = self.home / "log.txt"
        self.tmp.mkdir(parents=True, exist_ok=True)
        sdk = self.data / "pebble-sdk"
        if not sdk.exists():
            sdk.mkdir(parents=True)
            (sdk / "SDKs").symlink_to(SDK / "SDKs")
            shutil.copy(SDK / "settings.json", sdk)
        self.env = {
            **os.environ,
            "TMPDIR": str(self.tmp),
            "XDG_DATA_HOME": str(self.data),
            "PEBBLE_QEMU_PATH": str(HERE / "qemu"),
            "PYTHONPATH": str(HERE / "phone"),
            "EMU_POSITION": str(self.position),
            "EMU_APP": str(self.app_file),
        }

    def pebble(self, *args, cwd=PEBBLE, quiet=True):
        where = [] if args[0] in ("kill", "wipe") else ["--emulator", "gabbro"]
        done = subprocess.run(["pebble", args[0], *where, *args[1:]], cwd=cwd, env=self.env, capture_output=True, text=True, timeout=100)
        if done.returncode or not quiet:
            print((done.stdout + done.stderr).strip()[-1500:])
        return done.returncode

    def running(self, what):
        try:
            pid = int((self.home / what).read_text())
            os.kill(pid, 0)
            return pid
        except (OSError, ValueError):
            return None

    def install(self, project):
        if not self.running("logger.pid"):
            state = self.tmp / "pb-emulator.json"
            state.unlink(missing_ok=True)
            out = open(self.log, "a")
            started = subprocess.Popen(["pebble", "logs", "--emulator", "gabbro"], env=self.env, stdout=out, stderr=out, start_new_session=True, cwd=PEBBLE)
            (self.home / "logger.pid").write_text(str(started.pid))
            # The log starts the emulator. A second command before it is up would start another.
            while not state.exists() and started.poll() is None:
                time.sleep(0.1)
            time.sleep(1.5)
        self.pebble("install", cwd=PEBBLE / project)

    def at(self, lat, lon, height=None, course=None, speed=None):
        self.phone_says({"latitude": lat, "longitude": lon, "accuracy": 8, "altitude": height, "heading": course, "speed": speed})

    def phone_says(self, what):
        put(self.position, what)

    def app(self, what, value):
        """What phone/bushline.py is to do."""
        uuid = json.loads((PEBBLE / "app/pebble.json").read_text())["pebble"]["uuid"]
        now = json.loads(self.app_file.read_text()) if self.app_file.exists() else {"pack": None, "lacks": [], "state": "on"}
        now |= {"uuid": uuid, "after": 0}
        what, _, after = what.partition(",")
        match what:
            case "from":
                now |= {"pack": str(Path(value).resolve()), "state": "on"}
            case "lacks":
                now["lacks"] = [int(unit) for unit in value.split(",")]
            case "silent" | "dead":
                now |= {"state": what, "after": int(after or 0)}
            case "on" | "off":
                now["state"] = what
            case "library":
                file = self.home / f"library-{time.time_ns()}.json"
                file.write_text(node("library.mjs", value))
                now["library"] = str(file)
            case "takes walks":
                now["takes"] = True
            case "shows":
                now["shows"] = {"number": time.time_ns(), **shown(value, now.get("library"))}
            case "walks" | "follows" | "pauses" | "carries on" | "ends" | "stops" | "refuses":
                now["walk"] = {"number": time.time_ns() // 1000000 % 2**32, "do": what, "route": route(value)}
            case _:
                raise SystemExit(f"The app cannot be {what!r}")
        put(self.app_file, now)

    def walk(self, file, kmh, seconds):
        line = json.loads(Path(file).read_text())
        speed, end, start = kmh / 3.6, time.time() + seconds, time.time()
        lengths = [math.hypot((b[0] - a[0]) * 111000, (b[1] - a[1]) * 111000 * math.cos(math.radians(a[0]))) for a, b in zip(line, line[1:])]
        while time.time() < end:
            left = (time.time() - start) * speed
            for (a, b), length in zip(zip(line, line[1:]), lengths):
                if left <= length:
                    break
                left -= length
            else:
                left = length
            t = left / length if length else 0
            course = math.degrees(math.atan2((b[1] - a[1]) * math.cos(math.radians(a[0])), b[0] - a[0])) % 360
            self.at(a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, None, course, speed)
            time.sleep(0.5)

    def touch(self, points, ms):
        with socket.create_connection(("127.0.0.1", int((self.tmp / "qmp.port").read_text()))) as s, s.makefile("rw") as f:

            def send(command, **arguments):
                f.write(json.dumps({"execute": command, "arguments": arguments}) + "\n")
                f.flush()
                while not {"return", "error"} & json.loads(f.readline()).keys():
                    pass

            def move(x, y):
                scale = 32767 / SCREEN
                return [{"type": "abs", "data": {"axis": a, "value": int((v + 0.5) * scale)}} for a, v in (("x", x), ("y", y))]

            def button(down):
                return [{"type": "btn", "data": {"button": "left", "down": down}}]

            f.readline()
            send("qmp_capabilities")
            (x0, y0), (x1, y1) = points[0], points[-1]
            send("input-send-event", events=move(x0, y0) + button(True))
            steps = max(2, ms // 15)
            for i in range(1, steps + 1):
                time.sleep(ms / steps / 1000)
                if len(points) > 1:
                    send("input-send-event", events=move(x0 + (x1 - x0) * i / steps, y0 + (y1 - y0) * i / steps))
            send("input-send-event", events=button(False))

    def keep(self, text):
        project, key, value = re.match(r"(\w+):([^=]+)=(.*)$", text, re.S).groups()
        uuid = json.loads((PEBBLE / project / "pebble.json").read_text())["pebble"]["uuid"]
        self.stop()
        folder = self.data / "pebble-sdk/4.44/gabbro/localstorage"
        folder.mkdir(parents=True, exist_ok=True)
        with dbm.dumb.open(str(folder / uuid), "c") as store:
            if value:
                store["doc/" + key] = value
            elif ("doc/" + key).encode() in store:
                del store["doc/" + key]

    def logs(self):
        seen = self.home / "log.seen"
        start = int(seen.read_text()) if seen.exists() else 0
        data = self.log.read_bytes() if self.log.exists() else b""
        seen.write_text(str(len(data)))
        for line in data[start:].decode(errors="replace").splitlines():
            if "QemuInboundPacket" not in line and line.strip():
                print(line, flush=True)

    def stop(self):
        logger = self.running("logger.pid")
        if logger:
            os.kill(logger, signal.SIGTERM)
        self.pebble("kill")


def route(file):
    """What the watch gets of it, in hex."""
    if not file or file == "-":
        return ""
    if not file.endswith(".json"):
        return Path(file).read_bytes().hex()
    return node("route.mjs", Path(file).stem, input=Path(file).read_text())


def shown(name, library):
    """The names of its Library are looked through first."""
    for one in json.loads(Path(library).read_text()) if library else []:
        if one["name"] == name:
            return {"from": 4 if one["kind"] == 13 else 1, "id": one["id"], "name": name}
    for number, _, _, walk, *_ in json.loads((PEBBLE / "app/phone/places.json").read_text())["walks"]:
        if walk == name:
            return {"from": 0, "id": number, "name": name}
    raise SystemExit(f"Neither the Library nor the guide has {name!r}")


def node(script, *args, input=None):
    made = subprocess.run(["node", HERE / script, *args], input=input, capture_output=True, text=True)
    if made.returncode:
        raise SystemExit(made.stderr)
    return made.stdout


def put(file, what):
    """All of it at once, for the phone may be reading."""
    new = file.with_suffix(".new")
    new.write_text(json.dumps(what))
    new.replace(file)


def main():
    if len(sys.argv) < 3:
        raise SystemExit(__doc__)
    emulator, steps = Emulator(sys.argv[1]), sys.argv[2:]
    numbers = lambda text: [float(v) for v in text.split(",")]
    while steps:
        step = steps.pop(0)
        value = steps.pop(0) if step not in ("logs", "stop") else ""
        match step:
            case "install": emulator.install(value)
            case "at": emulator.at(*numbers(value))
            case "lost": emulator.phone_says({"message": value})
            case "app": emulator.app(value, steps.pop(0) if value in ("from", "lacks", "walks", "follows", "library", "shows") else None)
            case "walk":
                file, kmh, seconds = value.split(",")
                emulator.walk(file, float(kmh), float(seconds))
            case "press": emulator.pebble("emu-button", "click", value)
            case "hold": emulator.pebble("emu-button", "click", value, "--duration", "800")
            case "tap":
                x, y = numbers(value)
                emulator.touch([(x, y)], 60)
            case "drag":
                x0, y0, x1, y1, *ms = numbers(value)
                emulator.touch([(x0, y0), (x1, y1)], int(ms[0]) if ms else 300)
            case "wait": time.sleep(float(value))
            case "shot": emulator.pebble("screenshot", "--no-open", str(Path(value).resolve()))
            case "keep": emulator.keep(value)
            case "logs": emulator.logs()
            case "follow":
                end = time.time() + float(value)
                while time.time() < end:
                    emulator.logs()
                    time.sleep(0.2)
            case "pebble": emulator.pebble(*shlex.split(value), quiet=False)
            case "stop": emulator.stop()
            case _: raise SystemExit(f"No step {step!r}\n{__doc__}")


main()
