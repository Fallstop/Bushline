# Accessibility audit (W11)

**December 2026 update.** TalkBack 16 on the emulator reached the main actions, bearing tape and ruler. The run covered accessibility focus and actions without spoken output. A listening pass and outdoor phone use are still open. The November audit below records the earlier layout. For the current controls see the [field guide](field-guide.md).

Workstream W11 of [production-plan.md](production-plan.md), branch `t3/first-run`, 2026-11-04. The first run and the empty and edge states are described in [alidade-design.md](alidade-design.md#first-run-and-edge-states).

## Method

- **Device:** emulator `Bushline_Test` (Android 16, Pixel 6a profile, 1080 × 2400 at 420 dpi), debug build streaming release `2026.11-nz10`, with the debug sample library.
- **Large text:** font scale 2.0 (Android's largest Settings step, 200%) together with the largest display size, 540 dpi. That is the largest density that keeps the 320 dp minimum width on a 1080 px screen. Home, Library, the Routes list, a route with its profile, Layers, a hut, search, planning, the area chooser and the welcome page were checked before and after.
- **Screen reader:** TalkBack could not be driven live. agent-device's UiAutomation session suppresses other accessibility services, so TalkBack was enabled but never bound, and the device rules rule out driving it with adb input. Instead, `AccessibilityAuditTest` walks the merged semantics tree that TalkBack reads, on ten pages at 100% and again at 200%: Home, Welcome, the location question, Library, the Routes list, a route with its profile, Layers, the area chooser, a hut and Plan. It fails on any control without a name, any node whose description repeats its own text, or any page without a heading. It logs the tree in composition order (logcat tag `BushlineA11y`). That is close to TalkBack's order but not the same, because TalkBack orders by position on screen. It does not catch the same words repeated across separate nodes. A live TalkBack pass on a phone is still open.
- **Contrast:** WCAG 2.x relative luminance, computed from the Kōkōwai colours in `theme/Theme.kt`. For translucent surfaces the colours were composited over the darkest map background the chip can sit on.
- **Touch targets:** `assertTouchTargets()` (every node with a click action at least 48 × 48 dp) runs in the chrome tests, now including the welcome page, the location question and the Routes list at 200%.

## Findings

| # | Where | Before | After |
| --- | --- | --- | --- |
| 1 | Heading tape at 200% | The readout grew to fill the tape, and the tape's own labels clipped at both ends | Instrument faces (tape and ruler) cap their text at 130% (`InstrumentText`). Every value is also spoken, and Position shows the same figures at full size |
| 2 | Scale ruler at 200% | Labels drew below the 26 dp ruler into the page | Capped as above; labels fit inside the 30 dp handle |
| 3 | Search field | Hint hard-clipped ("Search or"); the hint was read as the field's name and again as text | Ellipsized; the visible hint is hidden from TalkBack |
| 4 | Routes list at 200% | Search field squeezed to "S", "Import GPX" clipped to "I", names cut to "Ancho…" by the distance column | Search takes its own line above the sort switch. Button rows wrap (`ActionRow` is a `FlowRow`). At 150% and up, list rows put the figure on the facts line and let names take up to three lines (`RowText`) |
| 5 | Search results, Library shelves, nav rows | Names and details cut to one line | Same row rules |
| 6 | Section eyebrows | "DOC TRACKS, HUTS AN…" | Up to three lines at large text |
| 7 | Fact rows (hut, area, place pages) | 112 dp label column wrapped word by word ("DOC / asset"); TalkBack needed two swipes per fact | Label stacks above value at large text; each fact is read as one item ("NZTM, E 1604091 N 5470556") |
| 8 | Action buttons | One line, clipped ("Plan" for "Plan from here") | Labels wrap and rows wrap |
| 9 | Page headers | Facts line cut at two lines | Up to five lines at large text |
| 10 | Credit line and locate button | On pages with no Half detent (a tall summary at large text) they stayed fully visible at Full, over the status bar | They fade once the sheet leaves Peek when there is no Half detent |
| 11 | Sheet handle | Announced "Show details", but its tap action started measuring | TalkBack's double-tap moves the sheet as announced; Measure distance is a custom action. A finger's tap still measures |
| 12 | Credit line | Read twice; at national zoom elevation alone named about 35 councils | Read once, as a button; a list of more than four names is shortened to "… and 32 more". About Bushline has them all |
| 13 | Compass button and tape | "Heading up. Return to north up." plus the same state again; bearings read as digits and letters ("zero two three degrees N E") | State ("North up") and action ("double-tap to turn the map with the phone") are separate; bearings are words ("23 degrees, north-east") |
| 14 | Layer chips in the area chooser | "Topo50, 12.3 MB, Topo50, 12.3 MB" | Read once, as checkboxes |
| 15 | Follow strip | Summary sentence, then each piece again, then "Show details" twice | Summary once; the visible pieces are hidden from accessibility services only |
| 16 | Elevation figures | "4.51 km" then "DISTANCE" as two items, value first | "Distance 4.51 km" |
| 17 | Plan points | Number, description and grid reference as three items | One item per point; Remove stays its own button |
| 18 | Page changes | Sliding a new page in was not announced | Each page header is a pane title, so TalkBack announces it like a new screen |
| 19 | Bezel cardinal ("NE") | White at 78% on red ochre: 4.0:1, under AA for 10 sp text | Full white: 5.5:1 |
| 20 | Camera moves | Centring and framing animated even with Remove animations on | They jump when Android's animator scale is zero (checked: with animations off, a route was already framed in a screenshot taken straight after the tap). Compose's own transitions follow the system scale by design; that was not measured separately |
| 21 | Location permission | The system dialog came with no explanation; once refused for good, the next tap opened Settings with no word why | A question page says why first, then leads to Android's dialog or, once Android stops asking, to Settings with the exact steps |
| 22 | Approximate location and dismissed dialogs | Any result with no rationale counted as "don't ask again". Granting approximate, or dismissing the dialog, sent people to Settings although Android would still ask | `Refusals` judges each result: approximate from nothing still offers the upgrade; a quiet refusal may be a dismissal, so only a second one counts, or one after a denial. Checked on the device: keeping approximate sets `USER_FIXED` on fine location, but dismissing the upgrade dialog does not, so the upgrade path also waits for a second quiet refusal. After a visit to Settings one quiet refusal is enough. The counts are kept across launches, as Android keeps its own record |
| 23 | Status slip | (new) | One merged node with a polite live region. It speaks a steady sentence, so a stale fix's age, which ticks every 2 s on screen, is not re-announced |

## Design pass (2026-11-10)

The pass described in [alidade-design.md](alidade-design.md#design-pass-2026-11-10) changed some of the findings above:

- **Heading tape (1, 13, 19).** Still capped at 130% and spoken as words, but drawn only in heading-up mode or on a walk. Exploring, the compass button alone carries the map's orientation as its state.
- **Credit (12).** The visible credit is already short ("© LINZ, OpenStreetMap, DOC and 2 more") and is read the same way, as a button that opens About Bushline.
- **Home.** The starts are labelled tiles at least 64 dp tall, so Plan a route, Record a walk, Offline maps and Library are read by name instead of as icon descriptions. With four tiles, Record a walk wraps to two lines even at 100% on a 411 dp screen, and all four take the tallest tile's height; at 150% every label wraps and the row still fits (checked on the emulator, 2026-11-10).
- **Disclosures.** "About this data", "Coordinates", "What's in this area" and "Only part of the way" are 48 dp buttons whose state is read as Expanded or Collapsed.
- **Elevation figures (16).** Four equal columns that wrap two to a line at 150% and up; each is still read label first ("Climb 506 m").
- `MapSpaceTest` measures unobstructed map while exploring (compass, heading tape and layers, locate, credit and the sheet); it must stay at 65% or more.

On the emulator, ChromeSemanticsTest, LibraryChromeTest, LiveChromeTest, FirstRunTest, AccessibilityAuditTest and MapSpaceTest passed (40 tests) after the pass. A large-text check at 150% covered Home, a DOC track and the Follow page.

## Contrast (WCAG AA: 4.5:1 for text, 3:1 for graphics)

| Pair | Ratio |
| --- | --- |
| Ink `#2a211b` on sheet `#faf9f7` | 15.0 |
| Ink2 `#4c4038` on sheet / tint `#efece8` | 9.5 / 8.5 |
| Ink3 `#6b6058` (meta, eyebrows, hints) on sheet / tint / mist `#e8e5e1` | 5.8 / 5.2 / 4.9 |
| Marker ink `#8e3320` on sheet / warn / marker tint | 7.6 / 7.0 / 6.6 |
| Paper on ink (primary buttons, chosen chips) | 15.8 |
| White on red ochre `#b5432a` (heading readout) | 5.5 |
| Fix blue `#1f63c6` on sheet / fix tint | 5.5 / 4.9 |
| Credit text (Ink2) on its 76% paper chip over the darkest map (aerial sea `#061a2c`, black) | 5.6 / 5.3 |
| Track red `#d8352a` on sheet (track marks, graphics only) | 4.5 |

Every text pair passes AA. Track red is used only for marks, where 3:1 applies. The Library's quiet-row chevron (Line `#d7d2cc`, 1.4:1) is decorative; the row's text names the control.

## Touch targets

Every control in the chrome tests is at least 48 × 48 dp, with one stated exception: the panel handle is a full-width strip 30 dp tall (1080 × 79 px on this screen). It is far larger than 48 dp in area and passes WCAG 2.5.8's 24 px minimum. Making it 48 dp tall would push every page down by 18 dp and hide map. The new status slip's action and the whole offline slip are 48 dp tall.

## Tests

- `AccessibilityAuditTest` (device): the ten-page semantics walk described above.
- `FirstRunTest` (device): the welcome page and its starts, the no-map variant, the location question in its three states (Continue, Allow precise, Open settings), the offline slip, and the Routes list at 200% (search field at least 200 dp wide, Import GPX shown, touch targets).
- `ChromeSemanticsTest` and `LiveChromeTest` were updated for the new handle action and the spoken bearings.
- `StatusTextTest` (host): status lines, the no-map card, spoken bearings and credits.

## Open

- A live TalkBack pass on a phone, outside an agent-device session.
- MapLibre's own description of the map view ("Showing a Map created with MapLibre…") is its default and has not been changed.
- In the area chooser, TalkBack reaches the frame and its corners before the instrument row, because the frame is drawn first.
