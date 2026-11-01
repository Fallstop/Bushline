"""Shared fixtures: one static server over dist/, one Chromium, per-test pages with console capture."""
import json
import sys
from pathlib import Path

import pytest
from playwright.sync_api import Page, sync_playwright

sys.path.insert(0, str(Path(__file__).parent))
from serve import DIST, launch, start  # noqa: E402

BENCH = DIST / "bench" / "benchmark.json"


def pytest_sessionstart(session):
    if not BENCH.exists():
        pytest.exit("dist/bench/benchmark.json is missing: run `pnpm build` first", returncode=2)


@pytest.fixture(scope="session")
def bench():
    return json.loads(BENCH.read_text())


@pytest.fixture(scope="session")
def base():
    httpd, url = start()
    yield url
    httpd.shutdown()


@pytest.fixture(scope="session")
def browser():
    with sync_playwright() as p:
        b = launch(p)
        yield b
        b.close()


class Console:
    def __init__(self):
        self.errors: list[str] = []
        self.allow: list[str] = []

    def unexpected(self) -> list[str]:
        return [e for e in self.errors if not any(a in e for a in self.allow)]


def _page(browser, request, **ctx) -> tuple[Page, Console]:
    context = browser.new_context(**ctx)
    page = context.new_page()
    log = Console()
    page.on("console", lambda m: log.errors.append(f"{m.type}: {m.text}") if m.type in ("error", "warning") else None)
    page.on("pageerror", lambda e: log.errors.append(f"pageerror: {e}"))
    request.addfinalizer(context.close)
    return page, log


@pytest.fixture
def desk(browser, request):
    page, log = _page(browser, request, viewport={"width": 1280, "height": 800})
    yield page, log
    assert not log.unexpected(), log.unexpected()


@pytest.fixture
def phone(browser, request):
    page, log = _page(browser, request, viewport={"width": 360, "height": 780}, device_scale_factor=2, has_touch=True, is_mobile=True)
    yield page, log
    assert not log.unexpected(), log.unexpected()


def open_app(page: Page, base: str, query: str = "", settle=True):
    page.goto(base + query)
    page.wait_for_function("window.lab !== undefined", timeout=20000)
    if settle:
        wait_tiles(page)


def wait_tiles(page: Page):
    page.wait_for_function("window.lab && !document.querySelector('.st-load') && window.lab.store.stats.inflight === 0", timeout=30000)
    page.wait_for_timeout(120)


def st(page: Page) -> dict:
    return page.evaluate("({...window.lab.st})")


def rect(page: Page, sel: str) -> dict:
    return page.eval_on_selector(sel, "e => { const r = e.getBoundingClientRect(); return {x: r.x, y: r.y, w: r.width, h: r.height}; }")


def frames(page: Page):
    """Wait until the app's requestAnimationFrame render has run."""
    page.evaluate("new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)))")


def tap(page: Page, sel: str):
    page.click(sel)
    frames(page)
