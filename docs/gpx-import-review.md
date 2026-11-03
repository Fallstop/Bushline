# GPX import review ledger (W5)

Reviewers: Opus 5.5 at high effort (claudeAgent), read-only, against `main...t3/gpx-import`. Each finding is judged on its merits; "fixed" names where.

## Round 1

| # | Sev | Finding | Verdict |
| --- | --- | --- | --- |
| 1 | M | `unescape` searched for `;` to the end of the string: a run of `&` without `;` was quadratic, so a 25 MiB file could hang the import | Valid. Fixed: the search is bounded to the reference length (`XmlScanner.unescape`). Test: 2,000,000 `&` in an attribute and a name parse in linear time. |
| 2 | M | No budget across files: 20 × 25 MiB held at once; points capped per file only; OOM uncaught | Valid. Fixed in `GpxInbox`: 50 MiB total per import (later files are refused with a reason), files parsed one at a time with their bytes dropped, 100,000 points across the import (`GpxProblem.TooManyTogether`), any throwable turned into failed files instead of a stuck page. |
| 3 | M | Editing an imported route: removing a segment-end point or Undo replaced an imported line with a straight leg; Follow tracks re-routed the dashed gap | Valid. Fixed: points that end an imported leg have no remove button and Undo is hidden while the last leg is imported (`PlanPage`), with a note why. The straight gap between two imported legs is kept whatever the follow setting (`PlanLegs.kept`). Test: toggling follow leaves every leg of an imported route as it was. |
| 4 | L | Provider exceptions other than I/O crashed; a failing parse left "Reading file…" forever | Valid. Fixed: `load` catches any exception and OOM per file; the parse is wrapped; the reading state has Discard. |
| 5 | L | On a cold start, "already in Yours" was judged against a library not yet loaded | Valid. Fixed: `LibraryStore.loaded`; the inbox waits for it before choosing defaults. |
| 6 | L | The picker's result launcher lived in a page, so a pick across process death was lost | Valid. Fixed: registered in `MainActivity` (`pickGpx`); pages call it through `gpxPicker()`. |
| 7 | L | One line kept from a multi-track file was saved under the file's name | Valid. Fixed: `ImportDraft.name` follows the single kept line until a name is typed (`Choice.named`). Test added. |
| 8 | L | Summary and duplicate checks redone on every recomposition and keystroke | Valid. Fixed: summary remembered per choice of lines and places; duplicates worked out once per draft and library (`ImportDraft.alreadySaved(existing)`). |
| 9 | L | Export wrote whole seconds, losing sub-second times | Valid. Fixed: `Exchange.iso` writes `.SSS` when present. Test: a 0.250 s time survives export → import → export. |
| 10 | L | The re-fit after the sheet settles was an animation that heading-up could cancel | Valid. Fixed: it is a camera move. |
| 11 | L | Builds before `LegMode.IMPORTED` can't read a library holding an imported route | Valid as a fact; no code change. Older builds already refuse an unreadable library and never overwrite it, so nothing is lost, and downgrades are not supported. Bumping `schemaVersion` gives the same refusal. Recorded in `gpx-import.md`. |
| 12 | L | The doc linked a ledger that didn't exist | Valid. Fixed: this file. |

Found while checking the fixes on the emulator (not a reviewer finding): an imported route's length counted the dashed gap between segments, so Routeburn read 5.14 km in the preview and 8.29 km once saved. Fixed: `RoutePlanner.length` leaves out gaps (`RoutePlanner.isGap`), and the route and plan pages label them "gap between parts, not counted".

## Round 2

The round 1 fixes were confirmed; #2 and #3 had small leftovers (findings 6 and 5).

| # | Sev | Finding | Verdict |
| --- | --- | --- | --- |
| 1 | M | Follow put the whole route into one journal record (about 66 bytes per vertex, 4 MiB cap), so routes over about 63,000 points failed with a storage message | Valid. Fixed: a followed section carries at most 20,000 vertices (`PlanMath.FOLLOW_VERTICES`). Longer parts are simplified with Douglas–Peucker, tolerance doubled from 0.5 m until it fits (`RoutePlanner.simplify`). On the emulator the 90,000-point import now starts following, with a 64 KB journal. Test: 50,000 points to ≤ 2,000 stay within 10 m and keep their ends. |
| 2 | M | Follow and the elevation profile treated gaps between parts as a line | Valid. Fixed: Follow takes one part, the one nearest the walker's position, else the first, with a note on the route page (`PlanMath.section`, `RoutePlanner.parts`). The profile is built per part with nothing counted between parts (`ElevationProfile.fromParts`). Tests for both. |
| 3 | M | A big saved route's map GeoJSON was rebuilt on the main thread on every live update | Valid. Fixed: `UserOverlays.planGeoJson` reuses its last result while given the same legs list (`SavedRoute.legs`, and planner legs from `PlanLegs`). The first build is still on the main thread, once per route instance. Not measured on device. |
| 4 | L | `<!DOCTYPE html>` pages got the DTD message, not "this is a web page" | Valid. Fixed: `sniff` recognises `<!doctype html` and `<html` before the scanner. Test with a doctype. |
| 5 | L | Edit guards read legs worked out in the background, so a quick second Undo could remove an imported line's end | Valid. Fixed: `PlanMath.pinned` reads `plan.kept` synchronously. Test. |
| 6 | L | A refused file's points still counted against later files | Valid. Fixed: only kept files add to the point budget. |
| 7 | L | Discard during "Saving…" closed the page but the save landed and opened the route | Valid. Fixed: Discard is hidden while saving. |
| 8 | L | The share receiver showed nothing while reading a slow provider | Valid in part. Fixed: a short "Reading GPX for Bushline…" toast after 400 ms. Leaving with Back or Home while it reads cancels the import; that is the person's choice, and the empty session is evicted. |
| 9 | L | Bushline listed itself in its own GPX export share sheet | Valid. Fixed: the chooser excludes `GpxReceiverActivity`. |
| 10 | L | Editing a joined route whose two imported legs share both ends could swap one line for the other (`kept` is keyed by end points) | Valid, deferred. It needs the plan's kept-leg keying (shared with the planner) to change, and it only happens when two lines with identical ends are deliberately joined. Recorded as an open issue in `gpx-import.md`. |
| — | — | Doc said nothing is truncated, but text fields are cut at 4,000 characters | Valid. Fixed: a cut field ends in "…" and the doc says so. |
