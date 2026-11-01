"""Screenshot the built viewer at desktop and phone sizes: uv run --with playwright python tests/shots.py OUTDIR"""
import sys
from pathlib import Path

from playwright.sync_api import sync_playwright

sys.path.insert(0, str(Path(__file__).parent))
from serve import launch, start  # noqa: E402

OUT = Path(sys.argv[1] if len(sys.argv) > 1 else ".shots")
OUT.mkdir(parents=True, exist_ok=True)

STATES = {
    "fit": "",
    "hut": "?s=anchorage&a=avif-q35-r025-t1024-s8-420&b=original&x=0.486&y=0.585&z=8",
    "split-res": "?s=forest&a=webp-q80-r025-t512-m4&b=avif-q45-r05-t1024-s8-420&l=split&x=0.305&y=0.455&z=6&g=1",
    "coast-grid": "?s=coast&a=avif-q25-r025-t256-s8-420&b=webp-q90-r05-t2048-m4&g=1&x=0.4&y=0.3&z=1.2",
    "ledger-chart": "?s=anchorage&led=chart",
    "ledger-table": "?s=forest&led=table&sort=-rgbRmse",
    "ledger-method": "?s=coast&led=method",
}
SIZES = {"desktop": (1440, 900), "phone": (360, 780)}

with sync_playwright() as p:
    httpd, base = start()
    browser = launch(p)
    for size_name, (w, h) in SIZES.items():
        ctx = browser.new_context(viewport={"width": w, "height": h}, device_scale_factor=2 if size_name == "phone" else 1,
                                  has_touch=size_name == "phone", is_mobile=size_name == "phone")
        page = ctx.new_page()
        logs = []
        page.on("console", lambda m: logs.append(f"{m.type}: {m.text}") if m.type in ("error", "warning") else None)
        page.on("pageerror", lambda e: logs.append(f"pageerror: {e}"))
        for name, q in STATES.items():
            page.goto(base + q)
            page.wait_for_function("window.lab && !document.querySelector('.st-load')", timeout=30000)
            page.wait_for_timeout(300)
            page.screenshot(path=str(OUT / f"{size_name}-{name}.png"))
        if "phone" == size_name:
            page.goto(base + STATES["hut"])
            page.wait_for_function("window.lab && !document.querySelector('.st-load')", timeout=30000)
            page.click(".strip[data-side='a']")
            page.wait_for_timeout(200)
            page.screenshot(path=str(OUT / "phone-picker.png"))
            page.click(".strip[data-side='a']")
            page.click("[data-menu='view']")
            page.screenshot(path=str(OUT / "phone-view.png"))
        else:
            page.goto(base + STATES["hut"])
            page.wait_for_function("window.lab && !document.querySelector('.st-load')", timeout=30000)
            page.click(".strip[data-side='b']")
            page.wait_for_timeout(200)
            page.screenshot(path=str(OUT / "desktop-picker.png"))
        print(size_name, "console:", logs or "clean")
        ctx.close()
    browser.close()
    httpd.shutdown()
