"""Open the prototype headless, report console errors and save screenshots."""
import pathlib, sys
from playwright.sync_api import sync_playwright

root = pathlib.Path(__file__).resolve().parent.parent
out = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "/tmp/bl02")
out.mkdir(parents=True, exist_ok=True)
with sync_playwright() as p:
    import glob
    exe = glob.glob(str(pathlib.Path.home() / ".cache/ms-playwright/chromium_headless_shell-*/*/chrome-headless-shell"))
    b = p.chromium.launch(executable_path=exe[0] if exe else None)
    pg = b.new_page(viewport={"width": 430, "height": 860}, device_scale_factor=2)
    errs = []
    pg.on("console", lambda m: errs.append(f"{m.type}: {m.text}") if m.type in ("error", "warning") else None)
    pg.on("pageerror", lambda e: errs.append(f"pageerror: {e}"))
    pg.goto((root / "index.html").as_uri())
    pg.wait_for_timeout(800)
    pg.screenshot(path=str(out / "01-map.png"))
    print("\n".join(errs) or "no console errors")
    b.close()
