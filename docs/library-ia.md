# Library and navigation (W7)

The reasoning is in [alidade-design.md](alidade-design.md#navigation). This page covers where things are and how to work on them.

## Where things are

| Page | Route | File |
| --- | --- | --- |
| Library | `Route.Library` | `panels/LibraryPage.kt` |
| Routes, Places, Walks lists | `Route.Yours(kind)`, opened with `ShellState.showYours` | `panels/YoursList.kt`, shared parts in `panels/Manage.kt` |
| Your layers | `Route.YourLayers` | `panels/YourLayersPage.kt` |
| Pebble, only while the Pebble app refuses Bushline | opens the Pebble app | `PebbleRow` in `panels/LibraryPage.kt`, see [pebble-link.md](pebble-link.md) |
| About Bushline | `Route.About` (replaces `Credits` and `Notices`) | `panels/AboutPage.kt`, with `MapSources` in `CreditsPanel.kt` and `OpenSourceNotices` in `NoticesPage.kt` |

Deletion is deferred (`Pending` and `UndoState` in `panels/Manage.kt`). A pending delete finishes after its timer (none with a screen reader, which `LocalScreenReader` overrides in tests), on the next delete, on leaving the page, or when the app stops. So does anything that recreates the activity: rotation, dark mode and density are handled in place (`configChanges`), but a locale or font-scale change is not. That is accepted.

The lists' search and sort live in `ShellState.list`, so they survive opening an item and coming back. Opening a list from the Library clears the search and keeps the sort.

## GPX import

The Library header and the Routes list both open `gpxPicker()`. One saved route or place opens directly. Several open Library → Routes, or Places if only places were saved, with a fresh search and Recent order. The [GPX notes](gpx-import.md) cover geometry, timestamps and gaps.

## Launcher labels

The benchmark build (`nz.bushline.app.bench`) is "Bushline bench", with a pale blue icon background. Debug builds are "Bushline debug". Release keeps "Bushline". These come from `src/benchmark/res` and `src/debug/res`.

## Sample library (debug builds only)

A debug build can seed a believable library for reviews and screenshots: four routes (Abel Tasman, Routeburn, Powell Hut, Tongariro), four places, two walks (one with a lost-fix gap) and two hidden layers. Every name ends in "(sample)" and every id starts with `sample-`, so the samples can be told apart and removed without touching anything else.

```sh
adb shell am broadcast -n nz.bushline.app/.sample.SampleLibraryReceiver                 # seed, replacing earlier samples
adb shell am broadcast -n nz.bushline.app/.sample.SampleLibraryReceiver --ez clear true  # remove the samples
```

Routes follow DOC tracks when the national DOC data has loaded (the receiver waits up to 20 s for it), and are straight dashed legs otherwise. Logcat tag `BushlineSample` says which. The receiver lives in `src/debug`, so release and benchmark builds do not contain it. It is guarded by the `DUMP` permission, which the adb shell holds and ordinary apps cannot get.
