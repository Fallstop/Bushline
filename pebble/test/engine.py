"""Bundles the phone library as an app does and runs it in the engine pebble-tool's emulator uses.

    <pebble-tool's python> pebble/test/engine.py
"""
import base64
import json
import pathlib
import subprocess
import sys

import quickjs

HERE = pathlib.Path(__file__).parent
# A dependency of vite, so pnpm links it here and not in web/node_modules/.bin.
ESBUILD = HERE / "../../web/node_modules/.pnpm/node_modules/.bin/esbuild"

bundle = subprocess.run([ESBUILD, HERE / "engine.ts", "--bundle", "--target=es2015", "--format=cjs", "--log-level=warning"],
                        check=True, capture_output=True, text=True).stdout
golden = [(HERE / "golden" / name).read_bytes() for name in ("network.json", "routes.json", "heights.json", "heights.tpk")]
texts = [raw.decode() for raw in golden[:3]] + [base64.b64encode(golden[3]).decode()]

context = quickjs.Context()
context.eval(bundle)
context.eval("start")(*texts)
while not context.eval("globalThis.result || ''"):
    while context.execute_pending_job():
        pass
    if not context.eval("nextTimer()") and not context.eval("globalThis.result || ''"):
        sys.exit("The script stopped without an answer")
result = context.eval("result")
if not result.startswith("{"):
    sys.exit(result)
for what, ms in json.loads(result).items():
    print(f"{ms:6} ms  {what}")
