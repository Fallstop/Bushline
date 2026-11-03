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

## Round 3

All round 2 fixes were confirmed and the deferral of round 2 #10 was judged still reasonable.

| # | Sev | Finding | Verdict |
| --- | --- | --- | --- |
| 1 | M | No limit on lines, or on waypoints across files: one file of 50,000 two-point tracks, or 20 × 5,000 waypoints, flooded the preview and Yours | Valid. Fixed: at most 200 tracks and routes per file and per import, and 5,000 waypoints per import (`GpxLimits.maxLines`, `GpxInbox.parseEach`). Test for the per-file line limit. The Home list and places overlay still redraw every place; that pre-dates this work and is an open issue. |
| 2 | L | Standing at the end of part 1, Follow picked part 1 again; with no fix the note's "nearest you" was wrong | Valid. Fixed: within 50 m of a part's end, Follow takes the next part. The note now says "the one you're on or next to, else the first". Test. |
| 3 | L | Undo and Remove guards were checked at draw time but applied to the newest state | Valid. Fixed: both check `PlanMath.pinned` inside the update. |
| 4 | L | `afterImport` closed whichever import page was on top | Valid. Fixed: it takes the saved session's id; if another page is on top, only that import's page is removed. Test. |
| 5 | L | A field cut by the byte limit had no "…" and could end in half a reference | Valid. Fixed: the scanner reports a cut (`textCut`) and drops a trailing partial reference; the reader marks the field. Test with 3,000 `&#20013;`. |
| 6 | L | Editing a big imported route rebuilt all its GeoJSON on the main thread on every change | Valid. Fixed: each leg's feature is cached by identity, so an edit writes out only new legs. The doc's open issue is corrected. |
| 7 | L | Importing Bushline's own export turns a planned route's dashed straight legs into solid imported lines | Valid; recorded as a known limitation in `gpx-import.md`. Fixing it needs a Bushline-specific marker in exported segments. |
| 8 | L | No cumulative limit on imported geometry in `library.json` | Valid. Fixed in part: Save refuses past 300,000 imported points held in Yours, with a reason (`GpxInbox.MAX_HELD_POINTS`). Storing imported geometry outside `library.json` is listed as the real fix. |

## Round 4 (final)

Round 3 fixes were confirmed, and the merge with main (W3) left the touched files consistent.

| # | Sev | Finding | Verdict |
| --- | --- | --- | --- |
| 1 | M | Segments per track were unlimited: one track of 50,000 segments became 100,000 legs, and the gap check in `PlanLegs` was quadratic on the main thread | Valid. Fixed: at most 200 track segments per file and per import (`GpxLimits.maxSegments`, `GpxProblem.TooManySegments`). The ends of imported legs are worked out once per kept map (`PlanLegs.importedEnds`). Test. |
| 2 | M | Attribute values (`creator`), element names in error messages and provider display names were unbounded | Valid. Fixed: attributes are capped like text, with "…"; names in messages are cut at 40 characters; display names at 200. Test. |
| 3 | L | The cut-reference fix dropped everything after an earlier bare `&`; a byte cut could split a UTF-8 character | Valid. Fixed: only a tail of up to 11 characters is dropped, and the cut backs off to a UTF-8 lead byte. Test. |
| 4 | L | At a loop's start (also its end), Follow moved on to a far later part | Valid. Fixed: it moves on only when at a part's end and not also at its start. Test. |
| 5 | L | Round 3 dropped the reset of the Yours filter after saving several things | Valid. Restored (`filter = YoursFilter.All`). W7 removes `ShellState.filter`, so that merge should drop this line. |
| 6 | L | Saving into an unreadable library blamed storage | Valid. Fixed: `LibraryStore.readOnly` is readable, and the import page says the library couldn't be read. |
| 7 | L | The 300,000 held-point cap claimed to keep Bushline "quick to open" without a measurement, and two stacked imports could both pass the check | Valid. Fixed: the message now gives the measured reason (one file, read at every start and rewritten on every change), and the cap is checked again inside the library write. The cost at the cap is unmeasured and listed as open. |

This was the fourth and last round allowed. The remaining open issues are listed in `gpx-import.md`.
