"""Missing/malformed data, failed or substituted tiles, null measurements, browser decode timing and dist limits."""
import json
import re

import pytest

from conftest import DIST, frames, open_app, st, tap, wait_tiles

HUT = "s=anchorage&x=0.486&y=0.585&z=2"
RESOURCE_404 = "Failed to load resource"


def serve_json(page, body: str, status=200):
    page.route("**/bench/benchmark.json", lambda r: r.fulfill(status=status, body=body, content_type="application/json"))


def notice(page) -> str:
    page.wait_for_function("document.querySelector('#app').dataset.state === 'error'", timeout=10000)
    return page.inner_text("#notice")


def test_missing_bundle(desk, base):
    page, log = desk
    log.allow.append(RESOURCE_404)
    serve_json(page, "not found", status=404)
    page.goto(base)
    text = notice(page)
    assert "This build has no benchmark data" in text and "no results are shown" in text
    assert page.locator(".tiles img").count() == 0
    assert page.is_disabled(".strip[data-side='a']")
    assert page.get_attribute("#notice", "role") == "alert"


@pytest.mark.parametrize("body, expect", [
    ("{not json", "not valid JSON"),
    ('{"schemaVersion": 2}', "schemaVersion 2"),
    ('[1, 2]', "JSON object"),
])
def test_malformed_bundle(desk, base, body, expect):
    page, _ = desk
    serve_json(page, body)
    page.goto(base)
    assert expect in notice(page)


def mutated(bench, fn):
    data = json.loads(json.dumps(bench))
    fn(data)
    return json.dumps(data)


def test_schema_field_errors_are_specific(desk, base, bench):
    page, _ = desk
    serve_json(page, mutated(bench, lambda d: d["sections"][1].pop("widthM")))
    page.goto(base)
    assert "sections[1]: `widthM` must be a positive number." in notice(page)


def test_unsafe_template_rejected(desk, base, bench):
    page, _ = desk
    serve_json(page, mutated(bench, lambda d: d["sections"][0]["reference"].update(urlTemplate="https://example.com/{x}-{y}.png")))
    page.goto(base)
    assert "relative path inside the bundle" in notice(page)


def test_null_measurements_show_dash_and_sort_last(desk, base, bench):
    page, _ = desk

    def nullify(d):
        for r in d["results"]:
            if r["sectionId"] == "anchorage" and r["modeId"] == "avif-q35-r025-t1024-s8-420":
                r["bytes"] = None
                r["rgbRmse"] = None
        d["estimates"] = [e for e in d["estimates"] if e["modeId"] != "avif-q35-r025-t1024-s8-420"]

    serve_json(page, mutated(bench, nullify))
    open_app(page, base, f"?{HUT}&led=table")
    assert page.inner_text(".strip[data-side='a'] .meas-size") == "—"
    last = page.locator(".modes tbody tr").last
    assert last.get_attribute("data-mode") == "avif-q35-r025-t1024-s8-420"
    assert last.locator("td").nth(0).inner_text() == "—"
    tap(page, "#tab-method")
    assert "1 mode has no scale-up estimate." in page.inner_text(".method")


def test_failed_tile_is_marked_not_hidden(desk, base):
    page, log = desk
    log.allow.append(RESOURCE_404)
    page.route("**/encoded/anchorage/avif-q35-r025-t1024-s8-420/1-2.avif", lambda r: r.fulfill(status=404, body="missing"))
    open_app(page, base, f"?{HUT}&z=0.6")
    assert "1 failed" in page.inner_text(".strip[data-side='a']")
    assert page.get_attribute(".side-a .cell[data-tile='1-2']", "data-state") == "error"
    assert "HTTP 404" in page.get_attribute(".side-a .cell[data-tile='1-2']", "title")
    assert page.locator(".side-a .tiles img").count() >= 1


def test_substituted_format_is_refused(desk, base):
    page, _ = desk
    png = (DIST / "bench/assets/reference/anchorage/3-4.png").read_bytes()
    page.route("**/encoded/anchorage/avif-q35-r025-t1024-s8-420/1-2.avif", lambda r: r.fulfill(status=200, body=png, content_type="image/avif"))
    open_app(page, base, f"?{HUT}&z=0.6")
    assert "1 wrong format" in page.inner_text(".strip[data-side='a']")
    assert page.locator(".side-a .tiles img[data-tile='1-2']").count() == 0


@pytest.mark.parametrize("mode, path, tile, mime", [
    ("avif-q35-r025-t1024-s8-420", "encoded/anchorage/avif-q35-r025-t1024-s8-420/1-2.avif", "1-2", "image/avif"),
    ("webp-q80-r025-t1024-m4", "encoded/anchorage/webp-q80-r025-t1024-m4/1-2.webp", "1-2", "image/webp"),
    ("original", "reference/anchorage/3-4.png", "3-4", "image/png"),
])
def test_undecodable_tile_fails_on_both_sides(desk, base, mode, path, tile, mime):
    page, _ = desk
    damaged = (DIST / "bench/assets" / path).read_bytes()[:32]
    page.route(f"**/assets/{path}", lambda r: r.fulfill(status=200, body=damaged, content_type=mime))
    open_app(page, base, f"?{HUT}&l=split&a={mode}&b={mode}")
    for side in ("a", "b"):
        cell = f".side-{side} .cell[data-tile='{tile}']"
        assert page.get_attribute(cell, "data-state") == "error"
        assert "decode" in page.get_attribute(cell, "title").lower()
        assert "1 failed" in page.inner_text(f".strip[data-side='{side}']")
        assert page.locator(f".side-{side} .tiles img[data-tile='{tile}']").count() == 0
    tap(page, "[data-act='grid']")
    assert "1 failed" in page.inner_text(".strip[data-side='a']")


def test_browser_decode_is_labelled_device_specific(desk, base):
    page, _ = desk
    open_app(page, base, f"?{HUT}&b=webp-q80-r025-t1024-m4&led=method")
    text = page.inner_text(".decode")
    assert "THIS DEVICE" in text and "not comparable" in text
    tap(page, ".decode .pbtn")
    page.wait_for_function("document.querySelectorAll('.decode-out p').length === 2", timeout=20000)
    out = page.inner_text(".decode-out")
    assert re.search(r"A · AVIF q35: median [\d.]+ ms per 1024×1024 tile", out)
    assert re.search(r"B · WebP q80: median [\d.]+ ms per 1024×1024 tile", out)
    assert "lab" not in page.url and "decode" not in page.url


def test_method_shows_real_provenance(desk, base, bench):
    page, _ = desk
    open_app(page, base, f"?{HUT}&led=method")
    text = page.inner_text(".method")
    assert bench["benchmark"]["hardware"]["cpu"] in text
    assert bench["attribution"] in text
    assert "illustrative 268000 km2" in text.lower() or "268000" in text
    assert page.locator(".method a[href^='https://']").count() == len(bench["sources"])
    assert page.inner_text("#credit-text") == bench["attribution"]


def test_hotspot_jump_centres_feature(desk, base, bench):
    page, _ = desk
    open_app(page, base, "?s=coast")
    page.emulate_media(reduced_motion="reduce")
    tap(page, "[data-act='jump'][data-v='rocks']")
    hs = next(h for s in bench["sections"] if s["id"] == "coast" for h in s["hotspots"] if h["id"] == "rocks")
    s = st(page)
    assert abs(s["x"] - hs["x"]) < 1e-9 and abs(s["y"] - hs["y"]) < 1e-9 and abs(s["zoom"] - 8) < 1e-9
    wait_tiles(page)
    frames(page)


def test_dist_is_sanitized_and_within_limits():
    files = [p for p in DIST.rglob("*") if p.is_file()]
    assert len(files) < 20000
    assert max(p.stat().st_size for p in files) < 25 * 1024 * 1024
    for p in files:
        if p.suffix in (".json", ".html", ".js", ".css"):
            text = p.read_text(errors="ignore")
            assert "/home/" not in text and "file://" not in text, p
    bench_files = {p.relative_to(DIST / "bench").as_posix() for p in (DIST / "bench").rglob("*") if p.is_file()}
    assert all(f == "benchmark.json" or f.startswith("assets/") for f in bench_files)
    assert not any(part.startswith(".") or part in ("work", "provenance") for f in bench_files for part in f.split("/"))
