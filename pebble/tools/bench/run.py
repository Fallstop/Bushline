#!/usr/bin/env python3
"""Measures the watchface: python3 tools/bench/run.py [--watch] [--save FILE] [--against FILE] [--project FOLDER]

Draws every layout on a fixed piece of the map and prints how long that takes and what memory is left.
In the emulator a millisecond is 250,000 instructions, so the figures repeat, and tell one version of
the code from another. They leave out waiting for flash and memory. With --watch it runs on the watch
of the phone that is plugged in, whose adb name is PEBBLE_ADB if there are several.

Build the watchface first: it makes the fonts. --project takes the watchface of another checkout.
"""

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
PEBBLE = HERE.parent.parent
UUID = "0d2f0f0e-5d6b-4f5e-9a63-7f5a6c2b8ebe"
PATIENCE = 50  # seconds


def project(face, to):
    """The watchface with bench.c for its main, and neither phone script nor settings page."""
    shutil.copytree(face, to, ignore=shutil.ignore_patterns("build", "config", "phone", "pkjs", "package.json", ".lock*"))
    code = to / "src/c"
    main = (code / "main.c").read_text()
    limits = [re.search(rf"^#define {name} .*$", main, re.M).group() for name in ("SLOTS", "MEMORY")]
    (code / "limits.h").write_text("\n".join(limits) + "\n")
    shutil.copy(HERE / "bench.c", code / "main.c")
    shutil.copy(HERE / "bench.h", code)
    for name in ("relief", "block"):
        shutil.copy(PEBBLE / f"test/golden/{name}.bin", to / "resources")
    package = json.loads((face / "pebble.json").read_text())
    about = package["pebble"]
    about |= {"displayName": "Face bench", "uuid": UUID, "watchapp": {"watchface": False}, "capabilities": ["health"]}
    about["resources"]["media"] += [{"type": "raw", "name": name.upper(), "file": f"{name}.bin"} for name in ("relief", "block")]
    for no in ("configPage", "usesPermissions"):
        del about[no]
    (to / "package.json").write_text(json.dumps(package))
    script = (to / "wscript").read_text()
    build = "ctx.pbl_build("
    (to / "wscript").write_text(script.replace(build, f"ctx.env.append_value('CFLAGS', ['-include', ctx.path.find_node('src/c/bench.h').abspath()])\n        {build}"))
    done = subprocess.run(["pebble", "build"], cwd=to, capture_output=True, text=True)
    if done.returncode:
        raise SystemExit((done.stdout + done.stderr)[-3000:])
    return re.search(r"footprint in RAM:\s+(\d+)", done.stdout + done.stderr).group(1)


def lines(command, env):
    """What it logs, until the bench is done."""
    end, said = time.time() + PATIENCE, []
    with subprocess.Popen(command, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True) as run:
        try:
            for line in run.stdout:
                if "bench done" in line:
                    return
                said.append(line)
                yield line
                if "App fault" in line or time.time() > end:
                    break
        finally:
            run.terminate()
    raise SystemExit("It did not finish. The last it said:\n" + "".join(said[-15:]))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--watch", action="store_true")
    parser.add_argument("--save", type=Path)
    parser.add_argument("--against", type=Path)
    parser.add_argument("--project", type=Path, default=PEBBLE / "watchface")
    args = parser.parse_args()

    found = {}
    with tempfile.TemporaryDirectory() as folder:
        to = Path(folder) / "bench"
        found["code all"] = int(project(args.project.resolve(), to))
        built = str(to / "build/bench.pbw")
        if args.watch:
            command, env = ["pebble", "install", "--adb", "--logs", built], os.environ
        else:
            name = f"bench-{os.getpid()}"
            env = {**os.environ, "EMU_ICOUNT": "2", "EMU_ROOT": folder}
            emulator = [sys.executable, str(PEBBLE / "tools/emulator/emu.py"), name]
            command = [*emulator, "install", str(to), "follow", str(PATIENCE)]
        try:
            for line in lines(command, env):
                if words := re.search(r"bench (\S+) (\S+) (-?\d+)", line):
                    found[f"{words[1]} {words[2]}"] = int(words[3])
        finally:
            if not args.watch:
                subprocess.run([*emulator, "stop"], env=env, capture_output=True)
    before = json.loads(args.against.read_text()) if args.against else {}
    show(found, before)
    if args.save:
        args.save.write_text(json.dumps(found, indent=1) + "\n")


def show(found, before):
    whats = list(dict.fromkeys(key.split()[0] for key in found))
    for what in whats:
        slow = what in ("first", "all", "minute", "open")
        print(f"\n{what}, {'ms' if slow else 'bytes'}")
        for key, value in found.items():
            if key.split()[0] != what:
                continue
            text = f"{value / 1000:8.1f}" if slow else f"{value:8d}"
            if key in before:
                was = before[key]
                text += f"   was {was / 1000:8.1f}" if slow else f"   was {was:8d}"
            print(f"  {key.split()[1]:14}{text}")


main()
