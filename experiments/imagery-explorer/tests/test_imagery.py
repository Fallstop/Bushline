"""Real-bundle imagery: codec asset loading, visible-only fetching, ground registration and the tile grid."""
import io

import numpy as np
from PIL import Image

from conftest import open_app, rect, st, wait_tiles

HUT = "s=anchorage&x=0.486&y=0.585"


def tile_requests(page, action):
    urls = []
    page.on("request", lambda r: urls.append(r.url) if "/bench/assets/" in r.url else None)
    action()
    wait_tiles(page)
    return urls


def test_default_loads_real_avif_and_png_reference(desk, base, bench):
    page, _ = desk
    urls = tile_requests(page, lambda: open_app(page, base, "", settle=False))
    s = st(page)
    assert s["a"] == "avif-q35-r025-t1024-s8-420" and s["b"] == "original"
    assert any(u.endswith(".avif") and "/encoded/anchorage/avif-q35-r025-t1024-s8-420/" in u for u in urls)
    assert any(u.endswith(".png") and "/reference/anchorage/" in u for u in urls)
    assert not any("/encoded/" in u and u.endswith(".png") for u in urls), "encoded side must never use PNG"
    fmts = page.evaluate("[...document.querySelectorAll('.side-a .tiles img')].map(i => [i.dataset.format, i.naturalWidth, i.src.startsWith('blob:')])")
    assert fmts and all(f == ["avif", 1024, True] for f in fmts)
    assert page.inner_text(".strip[data-side='a'] .code") == "AVIF Q35"
    measured = next(r for r in bench["results"] if r["sectionId"] == "anchorage" and r["modeId"] == s["a"])
    assert page.get_attribute(".strip[data-side='a'] .meas-size", "title").startswith("Measured")
    assert page.inner_text(".strip[data-side='a'] .meas-size") == f"{measured['bytes'] / 1000:.0f} kB"


def test_webp_tiles_are_sniffed_webp(desk, base):
    page, _ = desk
    open_app(page, base, f"?{HUT}&a=webp-q80-r025-t512-m4&b=avif-q45-r05-t1024-s8-420&z=4")
    entries = page.evaluate("[...document.querySelectorAll('.tiles img')].map(i => [i.closest('.side').dataset.side, i.dataset.format, i.naturalWidth])")
    a = [e for e in entries if e[0] == "a"]
    b = [e for e in entries if e[0] == "b"]
    assert a and all(e[1:] == ["webp", 512] for e in a)
    assert b and all(e[1:] == ["avif", 1024] for e in b)
    sniffed = page.evaluate("[...window.lab.store['entries'].values()].filter(e => e.state === 'ready').map(e => [e.url.split('.').pop(), e.format])")
    assert sniffed and all(ext == fmt for ext, fmt in sniffed)


def test_only_visible_tiles_are_fetched(desk, base):
    page, _ = desk
    open_app(page, base, f"?{HUT}&a=avif-q25-r025-t256-s8-420&b=webp-q40-r025-t256-m4&z=8")
    urls = page.evaluate("[...window.lab.store['entries'].keys()]")
    a = [u for u in urls if "avif-q25-r025-t256" in u]
    b = [u for u in urls if "webp-q40-r025-t256" in u]
    # 256 tiles exist per side; at 2 px/px only a few plus a one-tile margin are wanted.
    assert 0 < len(a) < 60 and 0 < len(b) < 60
    assert all("avif-q25-r025-t256" in u or "webp-q40-r025-t256" in u for u in urls), "no other mode may be fetched"


def test_changing_mode_aborts_or_drops_unwanted_tiles(desk, base):
    page, _ = desk
    open_app(page, base, f"?{HUT}&a=avif-q75-r025-t256-s8-420&z=0.3", settle=False)
    page.evaluate("window.lab.pick('a', 'avif-q25-r05-t2048-s8-420')")
    wait_tiles(page)
    wanted = page.evaluate("[...window.lab.store['wanted'].get('a').keys()]")
    assert wanted and all("avif-q25-r05-t2048" in u for u in wanted)
    assert page.evaluate("window.lab.store.stats.inflight") == 0


def test_ground_registration_across_resolutions_and_tile_sizes(desk, base):
    page, _ = desk
    open_app(page, base, f"?{HUT}&a=avif-q35-r025-t256-s8-420&b=webp-q80-r05-t256-m4&l=split&z=2&g=1")
    a, b = rect(page, ".side-a .scene-rect"), rect(page, ".side-b .scene-rect")
    pa, pb = rect(page, ".side-a"), rect(page, ".side-b")
    assert abs(a["w"] - b["w"]) < 0.6 and abs(a["h"] - b["h"]) < 0.6
    assert abs((a["x"] - pa["x"]) - (b["x"] - pb["x"])) < 0.6 and abs((a["y"] - pa["y"]) - (b["y"] - pb["y"])) < 0.6
    # Ground (512 m, 512 m): A cell 8-8 (64 m tiles) and B cell 4-4 (128 m tiles) share an origin.
    ca = page.eval_on_selector(".side-a .cell[data-tile='8-8']", "e => e.getBoundingClientRect().toJSON()")
    cb = page.eval_on_selector(".side-b .cell[data-tile='4-4']", "e => e.getBoundingClientRect().toJSON()")
    assert abs((ca["x"] - pa["x"]) - (cb["x"] - pb["x"])) < 0.6
    assert abs((ca["y"] - pa["y"]) - (cb["y"] - pb["y"])) < 0.6
    assert abs(cb["width"] - 2 * ca["width"]) < 1.2


def best_shift(a: np.ndarray, b: np.ndarray, r=4):
    h, w = a.shape[:2]
    best = None
    for dy in range(-r, r + 1):
        for dx in range(-r, r + 1):
            pa = a[r + dy:h - r + dy, r + dx:w - r + dx]
            pb = b[r:h - r, r:w - r]
            err = float(np.abs(pa - pb).mean())
            if best is None or err < best[0]:
                best = (err, dx, dy)
    return best


def pane_pixels(page, side):
    box = rect(page, f".side-{side}")
    png = page.screenshot(clip={"x": box["x"] + 40, "y": box["y"] + 40, "width": box["w"] - 80, "height": box["h"] - 80})
    return np.asarray(Image.open(io.BytesIO(png)).convert("L"), dtype=np.float32)


def test_pixels_register_against_original(desk, base):
    """Split view of the lossless reference against encoded modes: best alignment is zero shift."""
    page, _ = desk
    for mode in ["avif-q75-r025-t256-s8-420", "webp-q90-r05-t2048-m4", "avif-q45-r025-t1024-s8-444"]:
        open_app(page, base, f"?s=forest&x=0.305&y=0.455&z=6&l=split&a=original&b={mode}")
        err, dx, dy = best_shift(pane_pixels(page, "a"), pane_pixels(page, "b"))
        assert (dx, dy) == (0, 0), f"{mode} misregistered by {dx},{dy} (err {err:.2f})"


def test_tile_grid_matches_tile_footprint(desk, base):
    page, _ = desk
    open_app(page, base, f"?{HUT}&a=avif-q35-r025-t512-s8-420&b=webp-q80-r05-t1024-m4&z=1")
    assert page.locator(".cell.show").count() == 0
    page.focus("#stage")
    page.keyboard.press("g")
    page.wait_for_timeout(100)
    assert st(page)["grid"] is True
    z = st(page)["zoom"]
    wa = page.eval_on_selector(".side-a .cell.show", "e => e.getBoundingClientRect().width")
    wb = page.eval_on_selector(".side-b .cell.show", "e => e.getBoundingClientRect().width")
    assert abs(wa - 128 * z) < 1.2 and abs(wb - 512 * z) < 1.2
    assert page.eval_on_selector(".side-a .cell.show", "e => getComputedStyle(e).borderRightStyle") == "solid"
    labels = page.evaluate("[...document.querySelectorAll('.side-a .cell.show')].map(c => c.dataset.label).filter(Boolean)")
    assert labels and all("," in l for l in labels)


def test_exact_pixels_toggles_nearest_neighbour(desk, base):
    page, _ = desk
    open_app(page, base, f"?{HUT}&z=16")
    assert page.eval_on_selector(".side-a .tiles img", "e => getComputedStyle(e).imageRendering") != "pixelated"
    page.click("[data-act='exact']")
    page.wait_for_timeout(80)
    assert page.eval_on_selector(".side-a .tiles img", "e => getComputedStyle(e).imageRendering") == "pixelated"
    assert page.inner_text(".strip[data-side='a'] .mag") == "px ×4.0"
