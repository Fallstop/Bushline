"""Verify a deployed build: uv run --with playwright python tests/public_smoke.py URL."""
import hashlib
import json
import sys
import urllib.request
from pathlib import Path

from playwright.sync_api import sync_playwright

from serve import DIST, launch

BASE = sys.argv[1].rstrip("/") + "/"
OUT = DIST.parent / ".shots" / "public"
OUT.mkdir(parents=True, exist_ok=True)


def fetch(path):
    request = urllib.request.Request(BASE + path, headers={"User-Agent": "Bushline-Public-Verification/1.0"})
    with urllib.request.urlopen(request, timeout=30) as response:
        return response.read(), response.headers


def settle(page):
    page.wait_for_function("() => window.lab && !document.querySelector('.st-load') && window.lab.store.stats.inflight === 0", timeout=45000)
    page.wait_for_function("() => [...document.querySelectorAll('.tiles img')].every(i => i.complete && i.naturalWidth > 0)", timeout=45000)
    assert page.locator(".st-err").count() == 0


body, headers = fetch("")
assert body == (DIST / "index.html").read_bytes()
assert headers["X-Content-Type-Options"] == "nosniff"
assert "default-src 'self'" in headers["Content-Security-Policy"]
raw, _ = fetch("bench/benchmark.json")
assert raw == (DIST / "bench/benchmark.json").read_bytes()
benchmark_hash = hashlib.sha256(raw).hexdigest()
benchmark = json.loads(raw)
inventory = json.loads((DIST / "bench/assets/inventory.json").read_text())
records = {r["path"]: r for r in inventory["files"]}
samples = []
for scene in ("anchorage", "forest", "coast"):
    for suffix, mime in [
        (f"encoded/{scene}/avif-q35-r025-t1024-s8-420/1-2.avif", "image/avif"),
        (f"encoded/{scene}/webp-q80-r025-t1024-m4/1-2.webp", "image/webp"),
        (f"reference/{scene}/3-4.png", "image/png"),
    ]:
        data, h = fetch("bench/assets/" + suffix)
        record = records["assets/" + suffix]
        assert len(data) == record["bytes"]
        assert hashlib.sha256(data).hexdigest() == record["sha256"]
        assert h.get_content_type() == mime
        samples.append(suffix)

screens = []
with sync_playwright() as p:
    browser = launch(p)
    for name, width, height in [("desktop", 1440, 900), ("phone", 360, 780)]:
        ctx = browser.new_context(viewport={"width": width, "height": height},
                                  device_scale_factor=2 if name == "phone" else 1,
                                  is_mobile=name == "phone", has_touch=name == "phone")
        page = ctx.new_page()
        errors = []
        page.on("console", lambda m: errors.append(m.text) if m.type in ("error", "warning") else None)
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.goto(BASE + "?s=anchorage&a=avif-q35-r025-t1024-s8-420&b=original&x=0.486&y=0.585&z=8")
        settle(page)
        page.screenshot(path=str(OUT / f"{name}-hut.png"))
        page.click(".strip[data-side='a']")
        page.click("#picker .chip:has-text('WebP')")
        page.click("#picker .chip:has-text('q90')")
        page.keyboard.press("Escape")
        settle(page)
        assert page.evaluate("window.lab.st.a.startsWith('webp-q90')")
        page.click("[data-act='ledger']")
        page.focus("#tab-chart")
        page.keyboard.press("ArrowRight")
        page.wait_for_function("() => document.activeElement.id === 'tab-table' && document.activeElement.getAttribute('aria-selected') === 'true'")
        assert page.locator(".modes tbody tr").count() == len(benchmark["modes"]) == 94
        page.click(".modes tr[data-mode='avif-q45-r05-t1024-s8-420'] .row-pick")
        page.keyboard.press("Escape")
        settle(page)
        assert page.evaluate("window.lab.st.b === 'avif-q45-r05-t1024-s8-420'")
        page.focus("#stage")
        page.keyboard.press("w")
        settle(page)
        assert page.evaluate("window.lab.st.layout === 'split'")
        for scene in ("forest", "coast"):
            page.select_option("#scene", scene)
            settle(page)
            assert page.evaluate("window.lab.st.section") == scene
        page.screenshot(path=str(OUT / f"{name}-coast.png"))
        assert not errors, errors
        screens.append(name)
        ctx.close()
    browser.close()

result = {"url": BASE, "benchmarkSha256": benchmark_hash,
          "verifiedImageSamples": len(samples), "viewports": screens,
          "modes": len(benchmark["modes"]), "consoleErrors": 0}
(OUT / "verification.json").write_text(json.dumps(result, indent=2) + "\n")
print(json.dumps(result, indent=2))
