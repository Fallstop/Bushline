"""Drive every flow in the built prototype headless, assert no errors or unhandled actions, save screenshots."""
import glob
import pathlib
import sys

from playwright.sync_api import sync_playwright

root = pathlib.Path(__file__).resolve().parent.parent
out = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "/tmp/bl02")
out.mkdir(parents=True, exist_ok=True)
exe = glob.glob(str(pathlib.Path.home() / ".cache/ms-playwright/chromium_headless_shell-*/*/chrome-headless-shell"))
problems, seen_acts = [], set()
# Sky-plot satellites are exempt: they are a dense diagram with the signal list as their larger alternative.
TARGETS_JS = """() => [...document.querySelectorAll('#app button, #app select, #app [role=button]')].filter((el) => {
  const r = el.getBoundingClientRect(), cs = getComputedStyle(el);
  if (!r.width || cs.visibility === 'hidden' || el.closest('[hidden]') || el.classList.contains('sat')) return false;
  if (r.bottom <= 0 || r.top >= innerHeight) return false;
  const named = (el.getAttribute('aria-label') || el.textContent).trim().length > 0;
  return r.width < 44 || r.height < 44 || !named;
}).map((el) => (el.dataset.act || el.tagName) + ':' + Math.round(el.getBoundingClientRect().width) + 'x' + Math.round(el.getBoundingClientRect().height))"""


def run(width):
    with sync_playwright() as p:
        b = p.chromium.launch(executable_path=exe[0] if exe else None)
        pg = b.new_page(viewport={"width": width, "height": 860 if width > 400 else 844 if width == 390 else 800}, device_scale_factor=2)
        pg.on("console", lambda m: problems.append(f"{width}px {m.type}: {m.text}") if m.type in ("error", "warning") else None)
        pg.on("pageerror", lambda e: problems.append(f"{width}px pageerror: {e}"))
        pg.goto((root / "index.html").as_uri())
        pg.wait_for_timeout(600)

        def act(sel, wait=250):
            # Controls folded into the plate must be reachable by expanding it, never stranded.
            for _ in range(3):
                if pg.locator(sel).locator("visible=true").count():
                    break
                pg.locator("#edge").click()
                pg.wait_for_timeout(350)
            pg.locator(sel).locator("visible=true").first.click()
            pg.wait_for_timeout(wait)

        def collapse():
            while pg.get_attribute("#app", "data-sheet") != "peek":
                pg.locator("#edge").click()
                pg.wait_for_timeout(350)

        def shot(name):
            acts = pg.eval_on_selector_all("[data-act]", "els => els.map(e => e.dataset.act)")
            seen_acts.update(acts)
            missing = pg.evaluate("[...document.querySelectorAll('[data-act]')].map(e => e.dataset.act).filter(a => !BL.app.actions[a])")
            if missing:
                problems.append(f"{width}px {name}: unhandled actions {sorted(set(missing))}")
            small = pg.evaluate(TARGETS_JS)
            if small:
                problems.append(f"{width}px {name}: targets under 44 px or unnamed {small[:6]}")
            pg.screenshot(path=str(out / f"{width}-{name}.png"))

        def tap_map(x, y):
            pg.mouse.click(x, y)
            pg.wait_for_timeout(200)

        shot("01-map")
        act("[data-act=sheet]", 400); shot("02-map-half")
        act("#nearList [data-act=poi]", 700); shot("03-poi")
        act("[data-act=layers]", 300); shot("04-layers")
        act("[data-act=base][data-id=img]", 300); act("[data-act=overlay][data-id=grid]")
        act(".pop-head [data-act=layers]"); shot("05-imagery")
        act("[data-act=layers]"); act("[data-act=base][data-id='3d']", 800)
        act(".pop-head [data-act=layers]"); shot("06-3d")
        act("[data-act=layers]"); act("[data-act=base][data-id=topo]", 700); act("[data-act=overlay][data-id=grid]")
        act(".pop-head [data-act=layers]")
        act("[data-act=poi-close]")
        act("[data-act=orient]", 700); shot("07-heading-up"); act("[data-act=orient]", 700)
        act("[data-act=zoom-in]", 300); act("[data-act=zoom-out]", 300); act("[data-act=locate]", 700)

        act("[data-act=plot-start]", 400)
        for x, y in [(150, 230), (215, 300), (260, 250), (300, 320)]:
            tap_map(x, y)
        shot("08-plot")
        act("[data-act=plot-undo]"); act("[data-act=plot-snap]"); collapse(); tap_map(310, 260)
        act("[data-act=plot-save]", 700); shot("09-saved-route")

        act("[data-act=tab][data-tab=packs]", 900); shot("10-packs-plan")
        act("[data-act=width][data-w='5000']"); act("[data-act=pk-layer][data-id=img]"); act("[data-act=maxz][data-z='16']")
        act("[data-act=sheet]", 400); shot("11-packs-full")
        act("[data-act=area][data-v=grid]"); collapse(); tap_map(120, 200); shot("12-packs-grid")
        act("[data-act=cells-visible]")
        act("[data-act=area][data-v=corridor]"); act("[data-act=width][data-w='1000']"); act("[data-act=pk-layer][data-id=img]")
        act("[data-act=dl-start]", 4000); shot("13-download")
        act("[data-act=dl-toggle]", 300); act("[data-act=dl-toggle]", 300)
        act("[data-act=dl-signal]", 300); shot("14-no-signal"); act("[data-act=dl-reconnect]", 400)
        act("[data-act=tab][data-tab=map]", 600); shot("15-map-while-dl")
        act("[data-act=tab][data-tab=packs]", 300)
        act("[data-act=dl-cancel]"); act("[data-act=dl-keep]")
        pg.wait_for_function("!BL.packs.state.dl", timeout=60000)
        pg.wait_for_timeout(300); shot("16-storage")
        act("[data-act=st-update]", 1400); act("[data-act=st-del]"); shot("17-delete-confirm")
        act("[data-act=st-del-no]"); act("[data-act=st-show]", 800); shot("18-coverage")

        act("[data-act=tab][data-tab=routes]", 500)
        if pg.locator("[data-act=rt-back]").count(): act("[data-act=rt-back]")
        shot("19-routes")
        act("[data-act=open-route][data-id=tac]", 800); shot("20-route-detail")
        act("[data-act=sheet]", 400); pg.select_option("select[data-sec=b]", index=3); pg.wait_for_timeout(300)
        act("[data-act=sheet]", 400); shot("21-route-full")
        act("[data-act=rt-back]"); act("[data-act=open-route][data-id=tnc]", 600)
        act("[data-act=hut][data-id=ohut]", 600); shot("22-hut")
        act("[data-act=hut-end]", 500); act("[data-act=hut][data-id=mhut]", 300); act("[data-act=hut-back]")
        act("[data-act=rt-back]"); act("[data-act=open-route][data-id=tac]", 600)
        act("[data-act=rt-follow]", 1500); shot("23-follow")
        act("[data-act=f-speed]"); act("[data-act=f-fix][data-s='1']"); pg.wait_for_timeout(1500)
        act("[data-act=f-off]", 600); shot("24-off-route")
        act("[data-act=f-rejoin]", 300); act("[data-act=orient-f]", 700); shot("25-north-up")
        act("#simChip"); act("#simChip"); shot("25b-sim-chip")
        act("[data-act=sheet]", 400); act("[data-act=sheet]", 400)
        act("[data-act=f-speed]")  # 60 → 300
        pg.wait_for_function("document.querySelector('.done-card')", timeout=90000)
        shot("26-follow-done"); act("[data-act=f-end]", 800)

        act("[data-act=tab][data-tab=sky]", 600); shot("27-sky")
        act("[data-act=sat]", 200); act("[data-act=sky-filter][data-c=R]"); act("[data-act=cold]", 2500); shot("28-cold")
        act("[data-act=go-sky]"); act("[data-act=tab][data-tab=map]")
        b.close()


for w in (430, 390, 360):
    run(w)
print("actions seen in UI:", len(seen_acts))
print("\n".join(problems) or "no console errors, warnings, small targets or unhandled actions")
sys.exit(1 if problems else 0)
