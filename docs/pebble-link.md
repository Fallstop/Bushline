# The app and the watch

The [Bushline app for the Pebble Round 2](../pebble/README.md) gets its map from this app when it is on the phone, and from the Pebble app's phone script otherwise. The messages are in [formats.md](../pebble/docs/formats.md#messages).

## Who answers what

| Asked | Answered by |
| --- | --- |
| Map tiles at 32 m to the pixel and wider, to look at or to keep | This app, once it has the base file |
| Closer tiles | This app, where the phone has the Topo50 to [draw them](#closer-tiles) from. Otherwise it says that it does not have them, and the watch asks the phone script at once |
| Position, lists, cards, routes, walks, the watchface | The phone script |

A tile that is not on the phone is never sent as empty, for that would mean open sea.

## Closer tiles

At 4, 8 and 16 m to the pixel this app draws a tile itself, as the watch asks for it, from the Topo50 that is on the phone: kept for an offline area, or still in the cache from looking at the map. The renderer is [`toporender/blood/watch`](../toporender/blood/PERFORMANCE.md#the-watchs-tiles). The names come from the base file.

- **Only a pack that says [what print hides](../toporender/style/README.md#what-print-hides)** is drawn from. An area saved from an older one gets its closer tiles through the phone script until it is updated, which the app offers as for any new edition of the map. While it is updated the old blocks stay in use until the last new one is here.
- **A tile comes from the newest pack that has all of its ground on the phone.** Ground just beyond the tile has a say in it, so at the rim of an area the script is asked.
- **Open sea is drawn like other ground,** in 4 bytes, and may have a name on it.
- **The edition in READY** changes with the newest such pack that an offline area keeps, and with the base file. The watch then asks for its tiles again. A pack that is only in the cache does not count, for it can go at any time.
- **What was unpacked stays for the next tile,** up to some 40 MB for each of at most two packs. It goes after ten seconds without a question, and when the watch app closes.
- **One thread draws,** at the low priority of those that prepare the map on screen. Tiles that are ready are sent when the next ones take longer than a second.
- **A bug in the renderer** costs the tile that it was drawing, or all tiles on the block that it was reading. The memory in use is lost, so after four of them nothing more is drawn until the app starts anew.

Emulators have no such renderer ([vector-topo.md](vector-topo.md#how-it-fits-together)), so there the script answers for all of these.

## How it runs

The Pebble app binds `WatchLinkService` when the watch app opens, starting Bushline's process if it must, and lets go of it 5 seconds after the watch app closes. After that nothing runs for the watch but the download of the base file. It is the one service that other apps can reach. PebbleKit takes calls only from the installed app that sends messages to the watch.

| In `androidApp/src/main/kotlin/nz/bushline/app/watch` | |
| --- | --- |
| `WatchLinkService` | The binding to PebbleKit. Acknowledges each message at once |
| `WatchLink`, `WatchQuestion` | When to say READY, the order of answers, and trying again. Plain Kotlin, with a fake sender in its tests |
| `WatchTiles` | From a tile's place to its bytes, "not here" or open sea. Also the edition |
| `DrawnTiles` | The closer tiles, over `LocalTopo` and `WatchNative` in `topo/` |
| `WatchBase`, `WatchFiles` | The base file: finding, checking and replacing it |
| `GridPack` | Reads a tile from a grid pack on the disk |
| `WatchHost` | What outlives a visit of the watch app, and the thread that reads and draws tiles |

The user has to allow Bushline in the Pebble app, which asks when the watch app first opens. Until then the Library has a row "Pebble" that opens the Pebble app. Benchmark builds have another package name, which the watch app does not list, so they are never spoken to.

## Files

They are in `watch/` under the app's no-backup folder:

- `nz-watch-base-<date>-<hash>.tpk`, 24 MB: the country at 32 m to the pixel and wider, and the names for the closer levels. `/topo/watch.json` on Bushline's server names it under `base`. It is fetched whole and its SHA-256 checked before it takes the place of the last.
- `watch.json`: which file that is.
- `met`: there once a watch app has spoken to this phone. Without it nothing is fetched.
- `refused`: there while the Pebble app does not let Bushline speak.

The base file is fetched on a network that is not metered, or on any network once an offline area is kept, like the [walking network](../toporender/NETWORK.md). "Unmetered downloads only" on the Offline maps page holds for it too.

## Seeing what happens

```sh
adb shell setprop log.tag.BushlinePerf DEBUG
adb logcat -s Watch WatchBase BushlineTopo
```

`Watch` then says when the service was bound, when READY was sent and taken, in milliseconds since the process started, and for each question how many tiles were asked for, sent and not here, the bytes, how many were drawn from which pack, and the time. "cold kit" is what the first tile from a pack took: opening it, reading blocks, and the tile with both. A message that the Pebble app or the watch did not take has a line with the reason. `WatchBase` logs only what went wrong, and `BushlineTopo` says at which tile or block the renderer failed, and why. The setting lasts until the phone restarts.
