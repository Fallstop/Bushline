# Alidade (02) — compact refinement

The user picked Alidade and asked for much more visible map. This pass keeps the identity and cuts the chrome down to its instruments.

## Identity kept

- **Heading tape bezel** across the top. The orientation button moved into the same row; it doubles as the compass because its needle counter-rotates with the map. The separate compass rose in follow mode is gone.
- **Baseplate ruler**: the plate's top edge is still a live scale ruler. It shrank from 40 to 30 px, and the expand control now sits on the edge instead of taking its own row.
- Tokens are unchanged: ink `#13222e`, mist, marker `#e8590c`, fix blue, contour brown, the condensed display face and mono numerals.

## What changed

| Area | Before | After |
| --- | --- | --- |
| Frame | Fixed 844 px tall, so at 360×800 the tab bar fell off-screen | Fills `100dvh` on phones; framed 844 px device only at ≥ 500 px wide |
| Plate at peek | Ruler 40 + sheet 150 + tabs 62 ≈ 252 px | Ruler 30 + content-sized summary (≈ 56–150) + tabs 52 |
| Explore summary | Large readout plus two action buttons | One tappable readout row (elevation, NZTM grid, distance/bearing from you). Tapping it opens details: Plot, Save area, Nearby |
| Follow | Half sheet (~460 px) with 4-column grid, profile, controls | Profile strip with section and position, plus one row: next waypoint, distance, climb, bearing, arrival. Controls and the full grid are one tap away |
| Simulation honesty | "Interactive concept" pill under the bezel | Attribution-style line in the map corner: "Concept · simulated terrain, position & data". In follow mode a **Simulated walk** chip carries both the label and the pause control |
| POI / plot / route / packs | Opened at half height | Open at peek with a summary and primary actions; details expand |
| Map controls | 4 stacked buttons (192 px) | Zoom in, zoom out, locate (144 px); orientation moved into the bezel |

### Plate states

Every panel renders a `.sum` summary and a `.more` details block. At peek only the summary shows and the plate is as tall as its content (max 176 px). Half is 42% of the app height; full stops under the bezel. Panels without a summary (route list, hut card, storage, sky) default to half or full and scroll when collapsed. `.sum-only` actions such as the packs Download button appear only at peek, so no action is shown twice.

### Discoverability

- The grab chevron keeps a 56 × 48 px target and an accessible label that changes with state: "Show details", "Expand panel fully", "Collapse panel". It also reports `aria-expanded`.
- Each summary row is itself a button that expands the plate, so the biggest target on the plate leads to the details.
- `tools/flows.py` clicks every control through `act()`. If a control is hidden in a collapsed plate, `act()` expands the plate, then fails if the control still cannot be reached. That proves nothing is stranded behind a fold.

## Measured map area

Method (`tools/measure.py`): headless Chromium at device scale 1. At each window size it drives the state through the app's own APIs, hides transient toasts, and counts every CSS pixel of `#viewport` inside the window that no visible chrome bounding box covers. Containers with no paint of their own are recursed into, so gaps between floating buttons count as map. Rounded corners count as covered for both versions alike. Baseline = `git show e885570:prototypes/02/index.html`.

| Window | State | Before px² (% of window) | After px² (% of window) | Change |
| --- | --- | ---: | ---: | ---: |
| 390×844 | Explore | 190,510 (57.9%) | 242,096 (73.5%) | +27% |
| 390×844 | POI open | 107,482 (32.7%) | 198,806 (60.4%) | +85% |
| 390×844 | Plotting | 107,482 (32.7%) | 208,946 (63.5%) | +94% |
| 390×844 | Route detail | 107,482 (32.7%) | 202,706 (61.6%) | +89% |
| 390×844 | Following | 99,414 (30.2%) | 233,060 (70.8%) | +134% |
| 360×800 | Explore | 174,220 (60.5%)\* | 206,816 (71.8%) | +19% |
| 360×800 | POI open | 97,852 (34.0%)\* | 166,856 (57.9%) | +71% |
| 360×800 | Plotting | 97,852 (34.0%)\* | 176,216 (61.2%) | +80% |
| 360×800 | Route detail | 97,852 (34.0%)\* | 170,456 (59.2%) | +74% |
| 360×800 | Following | 90,684 (31.5%)\* | 199,100 (69.1%) | +120% |

\* The baseline frame was a fixed 844 px tall inside an 8 px body margin, so at 360×800 its tab bar sat partly below the window. Those pixels were not measured as chrome, which flatters the baseline at that size.

The tallest clear band across the full map width grew from 504 to 611 px in explore and from 240 to 588 px in following (390×844).

`measure.py --assert` fails if any state drops a few points below these results. CI runs it.

## Tests

```bash
cd prototypes/02
uv run tools/build.py                                  # rebuild index.html and presentation.html
uv run --with playwright tools/flows.py /tmp/bl02      # every flow at 430, 390 and 360 px
uv run --with playwright tools/measure.py --assert     # map-area table above
```

`presentation.html` is built from the same source for inline embeds, where the host frame grows to fit its content. It fixes the app at 844 px tall instead of `100dvh`, uses a transparent `html, body` and drops the body padding. The build fails if any viewport unit remains. Use `index.html` on phones.

At each screenshot, `flows.py` also asserts:

- no console errors or warnings;
- no `data-act` without a handler;
- every visible button, select or `[role=button]` is at least 44 × 44 px and has an accessible name.

Sky-plot satellites are exempt: they are a dense diagram, and the signal list is their large-target alternative. The latest run passed with 56 distinct actions exercised.

## Native carry-over

The Compose app (see `docs/native-foundation.md`) uses the same structure:

- bezel row: GNSS chip, heading tape, compass, layers;
- right-hand zoom group;
- source credits in the map corner;
- a ruler-edged plate with peek/half/full and the grab target overhanging its edge;
- four tabs.

Prototype-only features (plotting, simulated download, simulated follow) are not built natively yet.
