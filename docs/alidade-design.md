# Alidade design direction

The native app follows option 02 (Alidade), chosen from three HTML prototypes. The prototypes were removed on 2026-11-01; see commit `e885570` and later history for their source. These notes record the refinement the native UI carries.

The user picked Alidade and asked for much more visible map. This pass keeps the identity and cuts the chrome down to its instruments.

## Identity kept

- **Heading tape bezel** across the top. The orientation button moved into the same row; it doubles as the compass because its needle counter-rotates with the map. The separate compass rose in follow mode is gone.
- **Baseplate ruler**: the plate's top edge is still a live scale ruler. It shrank from 40 to 30 px, and the expand control now sits on the edge instead of taking its own row.
- Tokens are unchanged: ink `#13222e`, mist, marker `#e8590c`, fix blue, contour brown, the condensed display face and mono numerals.

## What changed from the first prototype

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

