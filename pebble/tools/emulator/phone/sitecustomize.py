"""Loaded into the emulator's phone by emu.py. There, watchPosition answers once
and never again. This makes it answer as often as it is asked to, from the file
emu.py writes, with the height, speed and course a real phone gives. A file with
a message in it is a phone that will not say, and ends the watch as Android does.
bushline.py adds Bushline's own app to the phone."""

import importlib.abc
import importlib.util
import json
import os
import sys

import bushline


def patch(module):
    import gevent

    def answer(self, success, failure):
        try:
            with open(os.environ["EMU_POSITION"]) as f:
                place = json.load(f)
        except (OSError, ValueError):
            place = {}
        if "latitude" in place:
            wanted = ("latitude", "longitude", "accuracy", "altitude", "heading", "speed")
            self.runtime.enqueue(success, {"coords": {k: place.get(k) for k in wanted}})
        elif callable(failure):
            self.runtime.enqueue(failure, {"message": place.get("message", "no position"), "code": 1})
        return "message" not in place

    def watch(self, success, failure=None, options=None):
        try:
            every = max(0.2, float(json.loads(options.json())["frequency"]) / 1000)
        except (AttributeError, KeyError, TypeError, ValueError):
            every = 0.5
        self.watches = getattr(self, "watches", {})
        number = len(self.watches) + 1

        def run():
            while self.watches[number] and answer(self, success, failure):
                gevent.sleep(every)

        self.watches[number] = True
        self.runtime.group.spawn(run)
        return number

    def clear(self, number):
        if number in getattr(self, "watches", {}):
            self.watches[number] = False

    module.Geolocation._get_position = answer
    module.Geolocation.watchPosition = watch
    module.Geolocation.clearWatch = clear


PATCHES = {"pypkjs.javascript.navigator.geolocation": patch, "pypkjs.runner": bushline.patch}


class Finder(importlib.abc.MetaPathFinder):
    def find_spec(self, name, path, target=None):
        if name not in PATCHES:
            return None
        change = PATCHES.pop(name)
        spec = importlib.util.find_spec(name)
        run = spec.loader.exec_module

        def exec_module(module):
            run(module)
            change(module)

        spec.loader.exec_module = exec_module
        return spec


if os.environ.get("EMU_POSITION"):
    sys.meta_path.insert(0, Finder())
