"""Pan/zoom sync, keyboard, touch, resize, URL restoration, picker and ledger on the real bundle."""
from conftest import frames, open_app, rect, st, tap, wait_tiles

HUT = "s=anchorage&x=0.486&y=0.585"


def press(page, key):
    page.keyboard.press(key)
    frames(page)


def ground_under(page, sx, sy):
    return page.evaluate("""([sx, sy]) => {
      const c = window.lab.stage.camera(); const s = window.lab.stage.paneSize();
      return [c.cx + (sx - s.w / 2) / c.scale, c.cy + (sy - s.h / 2) / c.scale];
    }""", [sx, sy])


def test_drag_pans_and_wheel_zooms_about_cursor(desk, base):
    page, _ = desk
    open_app(page, base, f"?{HUT}&z=2")
    s0 = st(page)
    stage = rect(page, "#stage")
    page.mouse.move(stage["x"] + 300, stage["y"] + 300)
    page.mouse.down()
    page.mouse.move(stage["x"] + 200, stage["y"] + 250, steps=5)
    page.mouse.up()
    frames(page)
    s1 = st(page)
    assert abs((s1["x"] - s0["x"]) * 1024 * 2 - 100) < 1 and abs((s1["y"] - s0["y"]) * 1024 * 2 - 50) < 1
    before = ground_under(page, 400, 300)
    page.mouse.move(stage["x"] + 400, stage["y"] + 300)
    page.mouse.wheel(0, -300)
    page.wait_for_timeout(100)
    assert st(page)["zoom"] > 2
    after = ground_under(page, 400, 300)
    assert abs(before[0] - after[0]) < 0.05 and abs(before[1] - after[1]) < 0.05


def test_split_panes_share_camera(desk, base):
    page, _ = desk
    open_app(page, base, f"?{HUT}&l=split&z=1.5&a=avif-q55-r025-t1024-s8-420&b=webp-q70-r05-t512-m4")
    for _ in range(2):
        a, b = rect(page, ".side-a .scene-rect"), rect(page, ".side-b .scene-rect")
        pa, pb = rect(page, ".side-a"), rect(page, ".side-b")
        assert abs((a["x"] - pa["x"]) - (b["x"] - pb["x"])) < 0.6 and abs(a["w"] - b["w"]) < 0.6
        # Zooming over pane B must change both panes identically.
        page.mouse.move(pb["x"] + 100, pb["y"] + 200)
        page.mouse.wheel(0, -200)
        page.wait_for_timeout(80)


def test_keyboard_operation_and_focus(desk, base):
    page, _ = desk
    open_app(page, base, f"?{HUT}&z=2")
    press(page, "Tab")
    assert page.evaluate("document.activeElement.dataset.side") == "a"
    assert page.evaluate("getComputedStyle(document.activeElement).outlineStyle") == "solid"
    press(page, "Enter")
    page.wait_for_timeout(80)
    assert st(page)["picker"] == "a"
    assert page.evaluate("document.activeElement.closest('#picker') !== null")
    press(page, "Escape")
    page.wait_for_timeout(80)
    assert st(page)["picker"] is None and page.evaluate("document.activeElement.dataset.side") == "a"
    page.focus("#stage")
    x0 = st(page)["x"]
    press(page, "ArrowRight")
    assert st(page)["x"] > x0
    press(page, "+")
    assert st(page)["zoom"] > 2.9
    press(page, "1")
    assert abs(st(page)["zoom"] - 4) < 1e-6
    press(page, "w")
    assert st(page)["layout"] == "split"
    press(page, "w")
    page.focus(".wipe-grip")
    press(page, "ArrowRight")
    assert abs(st(page)["wipe"] - 0.52) < 1e-6
    assert page.get_attribute(".wipe-grip", "aria-valuenow") == "52"
    press(page, "0")
    page.focus("#stage")
    press(page, "0")
    assert st(page)["zoom"] is None


def test_wipe_drag(desk, base):
    page, _ = desk
    open_app(page, base, f"?{HUT}&z=2")
    grip = rect(page, ".wipe-grip")
    stage = rect(page, "#stage")
    page.mouse.move(grip["x"] + 22, grip["y"] + 22)
    page.mouse.down()
    page.mouse.move(stage["x"] + stage["w"] * 0.25, grip["y"] + 22, steps=4)
    page.mouse.up()
    frames(page)
    assert abs(st(page)["wipe"] - 0.25) < 0.01
    clip = page.eval_on_selector(".side-b", "e => e.style.clipPath")
    assert clip.startswith("inset(0px 0px 0px 320px")


def test_ledger_arrows_move_focus_and_selection_together(desk, base):
    page, _ = desk
    open_app(page, base, f"?{HUT}&z=2&led=chart")
    page.focus("#tab-chart")
    for key, tab in [("ArrowRight", "table"), ("ArrowRight", "method"),
                     ("ArrowRight", "chart"), ("ArrowLeft", "method"),
                     ("ArrowLeft", "table"), ("ArrowLeft", "chart")]:
        press(page, key)
        assert st(page)["ledger"] == tab
        assert page.evaluate("document.activeElement.id") == f"tab-{tab}"
        assert page.get_attribute(f"#tab-{tab}", "aria-selected") == "true"
        assert page.get_attribute(f"#tab-{tab}", "tabindex") == "0"
        assert page.get_attribute("#ledger-body", "aria-labelledby") == f"tab-{tab}"


def touch(cdp, kind, pts):
    cdp.send("Input.dispatchTouchEvent", {"type": kind, "touchPoints": [{"x": x, "y": y, "id": i} for i, (x, y) in enumerate(pts)]})


def test_touch_pan_pinch_and_stacked_layout(phone, base):
    page, _ = phone
    open_app(page, base, f"?{HUT}&z=2")
    a, b, stage = rect(page, ".strip[data-side='a']"), rect(page, ".strip[data-side='b']"), rect(page, "#stage")
    assert a["y"] < stage["y"] and b["y"] >= stage["y"] + stage["h"] - 1, "A above imagery, B below it"
    assert page.eval_on_selector(".wipe", "e => e.classList.contains('horizontal')")
    cx, cy = stage["x"] + 180, stage["y"] + 200
    cdp = page.context.new_cdp_session(page)
    s0 = st(page)
    touch(cdp, "touchStart", [(cx, cy)])
    for i in range(1, 6):
        touch(cdp, "touchMove", [(cx - 10 * i, cy)])
    touch(cdp, "touchEnd", [])
    frames(page)
    assert abs((st(page)["x"] - s0["x"]) * 1024 * 2 - 50) < 1.5
    z0 = st(page)["zoom"]
    touch(cdp, "touchStart", [(cx - 40, cy), (cx + 40, cy)])
    for i in range(1, 6):
        touch(cdp, "touchMove", [(cx - 40 - 12 * i, cy), (cx + 40 + 12 * i, cy)])
    touch(cdp, "touchEnd", [])
    frames(page)
    assert st(page)["zoom"] > z0 * 1.8


def visible_targets(page):
    return page.evaluate("""() => [...document.querySelectorAll('button, select, [role=slider], [role=tab]')]
      .filter(e => { const r = e.getBoundingClientRect(); const s = getComputedStyle(e);
        return r.width > 0 && r.height > 0 && s.visibility !== 'hidden' && !e.closest('[hidden]'); })
      .map(e => { const r = e.getBoundingClientRect(); return [e.textContent.trim().slice(0, 24) || e.getAttribute('aria-label'), r.width, r.height]; })""")


def test_targets_44px_and_resize(desk, base):
    page, _ = desk
    open_app(page, base, f"?{HUT}&z=2&led=chart")
    tap(page, ".strip[data-side='b']")
    small = [t for t in visible_targets(page) if t[1] < 44 or t[2] < 44]
    assert not small, small
    press(page, "Escape")
    press(page, "Escape")
    assert st(page)["ledger"] is None
    page.set_viewport_size({"width": 360, "height": 740})
    page.wait_for_timeout(150)
    wait_tiles(page)
    assert page.eval_on_selector(".wipe", "e => e.classList.contains('horizontal')")
    bar = rect(page, ".bar")
    assert bar["y"] + bar["h"] <= 741
    for menu in ["view", "jump"]:
        tap(page, f"button[data-menu='{menu}']")
        page.wait_for_timeout(60)
        small = [t for t in visible_targets(page) if t[1] < 44 or t[2] < 44]
        assert not small, (menu, small)
        press(page, "Escape")
    a, b = rect(page, ".side-a .scene-rect"), rect(page, ".side-b .scene-rect")
    assert abs(a["x"] - b["x"]) < 0.6 and abs(a["w"] - b["w"]) < 0.6


def test_url_restores_full_selection(desk, base, browser):
    page, _ = desk
    open_app(page, base, "")
    page.select_option("#scene", "coast")
    tap(page, ".strip[data-side='b']")
    tap(page, "#picker .chip:has-text('WebP')")
    tap(page, "#picker .chip:has-text('q90')")
    tap(page, "#picker .chip:has-text('512 px')")
    press(page, "Escape")
    tap(page, "[data-act='layout'][data-v='split']")
    tap(page, "[data-act='grid']")
    tap(page, "[data-act='jump'][data-v='rocks']")
    page.wait_for_timeout(700)
    tap(page, "[data-act='ledger']")
    tap(page, "#tab-table")
    page.wait_for_timeout(400)
    want = st(page)
    assert want["section"] == "coast" and want["b"] == "webp-q90-r025-t512-m4"
    url = page.url
    other = browser.new_context(viewport={"width": 1280, "height": 800}).new_page()
    open_app(other, url.split("?")[0], "?" + url.split("?")[1], settle=False)
    got = other.evaluate("({...window.lab.st})")
    for k in ["section", "a", "b", "layout", "grid", "ledger", "sort", "desc"]:
        assert got[k] == want[k], k
    assert abs(got["x"] - want["x"]) < 1e-4 and abs(got["zoom"] - want["zoom"]) / want["zoom"] < 1e-3
    other.context.close()


def test_stale_url_ids_fall_back(desk, base):
    page, _ = desk
    open_app(page, base, "?s=nowhere&a=not-a-mode&b=../../etc&sort=bogus&x=9&z=-3")
    s = st(page)
    assert s["section"] == "anchorage" and s["a"] == "avif-q35-r025-t1024-s8-420" and s["b"] == "original"
    assert s["sort"] == "bytes" and s["x"] == 1 and s["zoom"] is None


def test_picker_codec_switch_matches_size(desk, base, bench):
    page, _ = desk
    open_app(page, base, f"?{HUT}&a=avif-q55-r025-t1024-s8-420")
    tap(page, ".strip[data-side='a']")
    tap(page, "#picker .chip:has-text('WebP')")
    picked = st(page)["a"]
    res = {r["modeId"]: r["bytes"] for r in bench["results"] if r["sectionId"] == "anchorage"}
    cands = [m["id"] for m in bench["modes"] if m["codec"] == "webp" and m["group"] == "core" and m["resolutionM"] == 0.25 and m["tileSize"] == 1024]
    import math
    best = min(cands, key=lambda i: abs(math.log(res[i] / res["avif-q55-r025-t1024-s8-420"])))
    assert picked == best
    assert "WebP scale" in page.inner_text("#picker")
    tap(page, "#picker .chip:has-text('Probe')")
    assert "m6" in st(page)["a"]
    tap(page, "#picker .chip:has-text('Original')")
    assert st(page)["a"] == "original"


def test_table_sorts_and_assigns(desk, base):
    page, _ = desk
    open_app(page, base, f"?{HUT}&led=table")
    assert page.locator(".modes tbody tr").count() == 94
    tap(page, ".modes th:has-text('RMSE') button")
    vals = page.evaluate("[...document.querySelectorAll('.modes tbody tr')].map(r => parseFloat(r.children[3].textContent))")
    assert vals == sorted(vals)
    tap(page, ".modes th:has-text('RMSE') button")
    vals = page.evaluate("[...document.querySelectorAll('.modes tbody tr')].map(r => parseFloat(r.children[3].textContent))")
    assert vals == sorted(vals, reverse=True)
    assert page.get_attribute(".modes th:has-text('RMSE')", "aria-sort") == "descending"
    tap(page, ".modes tr[data-mode='webp-q55-r05-t2048-m4'] .row-pick")
    assert st(page)["b"] == "webp-q55-r05-t2048-m4"
    tap(page, ".assign button:has-text('A')")
    tap(page, ".modes tr[data-mode='avif-q65-r025-t256-s8-420'] .row-pick")
    assert st(page)["a"] == "avif-q65-r025-t256-s8-420"
    assert page.locator(".modes th.th-estimate .tag-est").count() == 4


def test_chart_points_and_estimates(desk, base, bench):
    page, _ = desk
    open_app(page, base, f"?{HUT}&led=chart")
    assert page.locator(".pt-g").count() == 14  # 11 core + 3 probes at 0.25 m, 1024 px
    tap(page, ".lseg button:has-text('256')")
    assert page.locator(".pt-g").count() == 11
    page.locator(".pt-g[data-mode='webp-q70-r025-t256-m4']").dispatch_event("click")
    frames(page)
    assert st(page)["b"] == "webp-q70-r025-t256-m4"
    text = page.inner_text(".scaleup")
    assert "EST" in text and "Base layer only" in text and "Illustrative NZ scenario" in text
    assert "not a confidence interval" in text and "not parallel" in text.lower()
    est = next(e for e in bench["estimates"] if e["modeId"] == "webp-q70-r025-t256-m4")
    mb = est["park"]["bytes"]["central"] / 1e6
    assert f"~{mb:.0f} MB" in text or f"~{mb:.1f} MB" in text
    tap(page, ".lseg button:has-text('Decode')")
    assert "not this browser" in page.inner_text(".chart .note")
