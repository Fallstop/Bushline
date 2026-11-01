# Imagery lab — design plan

## Subject, audience, job

- **Subject:** encoded aerial imagery for Bushline's offline packs: real Abel Tasman forest, hut, track and coast at 0.25 m.
- **Audience:** the person choosing Bushline's imagery codec, quality, pixel spacing and tile size. They read numbers, then check those numbers against pixels.
- **Single job:** show what each encoding does to the same patch of ground, next to what it costs.

The imagery is the interface. The chrome reads like the margins of an aerial photograph: film rebate, titling strip and fiducial marks.

## First pass

| Token | First pass |
| --- | --- |
| Colour | Near-black chrome `#151515`, one lime accent for the active side, white text |
| Type | Inter for UI, JetBrains Mono for numbers |
| Layout | Left sidebar of dropdowns (320 px), imagery right, stats cards under it |
| Signature | A glowing round loupe that follows the pointer |

### Critique of the first pass

- The colours are the stock "dark tool, single acid accent" look, and a dark surround makes judging imagery harder. Photo labs view prints against a **neutral mid-grey** surround for that reason (ISO 3664 viewing conditions).
- A 320 px sidebar is the bulky chrome the user rejected in Alidade. Stats cards push the imagery down.
- Inter and JetBrains Mono are what I'd pick for any dashboard. Nothing in them comes from aerial survey.
- Comparison tools often have loupes. A loupe also covers the very pixels you are trying to inspect.
- A single accent can't tell A from B, and A/B identity is the most important thing in this UI.

## Revised plan (built)

### Colour: viewing booth and chinagraph

| Name | Hex | Use |
| --- | --- | --- |
| Rebate | `#171817` | Film-rebate black: titling strips, control bar, popovers |
| Rebate 2 | `#2a2b2a` | Raised controls on the rebate, rules |
| Surround N5 | `#777877` | Neutral mid-grey behind the imagery (ISO 3664-style surround). Nodata and outside-scene areas show here, hatched |
| Print | `#e6e6e3` | Neutral, not cream. Surface for the ledger (table, chart, method) |
| Chinagraph yellow | `#f2c12e` | **Side A** only: strip letter, wipe edge, grid, chart ring |
| Chinagraph cyan | `#4fb8ea` | **Side B** only |
| Ink | `#161716` | Text on Print. A/B text on Print uses darker inks `#7a5c00` / `#0d6a96` for contrast |
| Grease red | `#ff6a55` | Errors only: failed tiles, invalid data |

Both accents are photo-interpreter chinagraph pencil colours. Yellow/cyan stays distinguishable for red–green colour blindness, and neither shares a hue with the canopy greens being judged. **Accent colour always means a side; it never decorates.**

### Type: cockpit display faces

- **B612**: UI and body text. It was designed for Airbus cockpit displays, so it reads well small, on dark backgrounds and at a glance, which suits an instrument for aerial imagery.
- **B612 Mono**: every measured number, plus the titling. The **display role** is B612 Mono Bold, upper-case, tracked +0.06 em. It appears only in the frame codes (`A`, `AVIF Q35`) and in scene names, so the display voice comes from the film-titling convention, not from a third family.
- Scale: 11 / 12 / 13 / 15 / 18 px. Data sits at 12–13 px mono, and nothing is larger than 18 px. The imagery is the only large thing on screen.
- Self-hosted latin subsets only (`@fontsource`), so a static build makes no network calls to fetch fonts.

### Measured vs estimated, typographically

- Measured values are upright mono (`2.41 MB`).
- Estimates always carry `~` (B612 has no `≈` glyph), are shown as ranges, and sit next to an `EST` tag plus their scope (`base layer only`, or `scope not stated in data`). They never appear in the titling strip, which holds measurements only.
- Null means "not measured" and is shown as `—` with that title. It is never shown as 0.
- Quality is always written with its codec (`AVIF q35`, `WebP q80`). The picker says the scales are not comparable.

### Layout

Desktop (≥ 760 px): the imagery fills the window. One titling strip per side sits along the top edge, aligned with that side. A single control bar runs along the bottom edge. The ledger is an optional right-hand drawer.

```
┌ A▸ AVIF Q35 · 0.25 m · 1024 │ 2.41 MB 16 t … ▾ ┃ B▸ WEBP Q80 · 0.5 m · 512 │ … ▾ ┐ 44
│                                              ┃                                  │
│  ⌜                       imagery A           ┃         imagery B             ⌝  │
│                                              ◆ (wipe handle)                     │
│  ⌞                                           ┃                               ⌟  │
├ ANCHORAGE ▾  Hut  Track  Shore │ Wipe|Split  Grid  Exact px  − + 1:1 Fit │ Ledger ┤ 52
└──────────────── 10 m ruler ─────────────────────────── © attribution ───────────┘
```

Phone (360 px): A strip on top, B strip just above the bar, so split mode stacks A over B in the same order. Hotspots and view options move into two popovers that reuse the same DOM.

```
┌ A▸ AVIF Q35 · .25 · 1024  2.41 MB ▾ ┐ 44
│ imagery (wipe or stacked split)     │
├ B▸ WEBP Q80 · .5 · 512   1.02 MB ▾  ┤ 44
│ Scene ▾ │ Jump ▾ │ View ▾ │ Ledger  │ 52
└─────────────────────────────────────┘
```

On a 360 × 800 phone, chrome takes 140 px of height, leaving about 82 % of the window for imagery. No panel opens over the imagery unless the user asks for it.

### Signature: the titling strip

Aerial survey film prints a data strip into the rebate of each frame (frame number, altimeter, clock). Here each side gets one. It shows the frame letter in its chinagraph colour, the mode in titling caps, then measured bytes, tile count and encode/decode sums, and the current magnification of that side's pixels (`1 px → 2.0 dev px`). The strip **is** the side's control: activating it opens that side's picker. Small fiducial ticks mark the corners of each side's frame and the wipe edge, so the comparison boundary is always explicit.

One risk taken: the mid-grey N5 surround. It isn't light mode or dark mode, and it can look unfinished. It is kept because it is the correct surround for judging colour, and the crisp black rebate and chinagraph marks give the UI its finish.

## Interaction model

- One camera in ground metres (centre plus CSS px per metre) is shared by both sides. Tiles are placed by ground footprint (`tileSize × resolutionM`), so changing resolution never moves or resizes the ground. Tile edges are snapped to whole pixels to avoid seams.
- **Wipe**: B is clipped to the right of a draggable, keyboard-operable edge (`role=slider`). **Split**: two panes with the same centre and scale.
- **Original**: either side can show the lossless PNG reference.
- **Native pixels** (`1:1`): one image pixel of the finer side equals one device pixel. **Exact px** switches to nearest-neighbour so magnified pixels show as squares.
- **Grid**: draws each side's tile boundaries in its own colour, with tile indices once tiles are large enough to label.
- **Loading**: only tiles intersecting each side's visible region (plus one tile of margin) are fetched, through a 6-request queue ordered by distance from centre. Requests that leave view are aborted. Encoded blobs sit in an LRU bounded by bytes and count. The complete benchmark is never preloaded.
- Keyboard: arrows pan, `+`/`-` zoom, `0` fit, `1` native, `G` grid, `W` wipe/split, `X` exact pixels, `[` `]` move the wipe. Touch: drag pans, pinch zooms, double-tap zooms in.
- URL keeps scene, both modes, layout, wipe, view centre/zoom, grid, pixels and the ledger tab.

## Critique log (from headless screenshots of the real bundle)

| Seen | Changed |
| --- | --- |
| A tappable credit button was shorter than 44 px and added chrome | Credit is plain, always-visible text; sources and links live in Ledger › Method |
| The phone scene picker truncated to "ANCH" | Removed the bar spacer on narrow bars; select drops tracked caps there |
| The table was cut to two columns in a 460 px drawer | Table tab widens the ledger to 70 vw; imagery stays visible beside it |
| With the table open, the stage became portrait and the wipe flipped axis while the strips stayed side by side | Wipe axis and split stacking follow the same `orientation` rule as the CSS grid |
| Rotated chart axis titles overflowed; quality labels collided | Short axis titles, explanations moved to the note; AVIF labels below, WebP above, probes unlabelled (tooltip) |
| "16 t" was cryptic; "1 tiles" | "16 tiles", "1 tile" |
| Phone credit took three lines | 9.5 px, tighter leading |

Removed accessory: an inline "loading" shimmer on pending tiles. The strip's `loading n` count says the same without moving pixels over the imagery.

Bugs found by the browser tests rather than by eye:

- The app root carried `data-menu`, so every click looked like a menu toggle and closed the picker.
- Several pointer events between two renders each started from the stale camera, which lost part of fast pinches and drags. Commits now chain from the live view.

## Notes for next time

- B612 has no `≈`, arrows or `▸`; draw with SVG/CSS or use `~`.
- An imagery tool's surround should be neutral. The N5 grey reads well behind both canopy and sand.
- Container queries on the strips and bar handled the ledger-open widths without extra breakpoints.
