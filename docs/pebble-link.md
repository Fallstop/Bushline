# The app and the watch

The [Bushline app for the Pebble Round 2](../pebble/README.md) gets its map from this app when it is on the phone, and from the Pebble app's phone script otherwise. The messages are in [formats.md](../pebble/docs/formats.md#messages).

## Who answers what

| Asked | Answered by |
| --- | --- |
| Map tiles at 32 m to the pixel and wider, to look at or to keep | This app, once it has the base file |
| Closer tiles | The phone script. This app says that it does not have them, and the watch asks the script at once |
| Position, lists, cards, routes, walks, the watchface | The phone script |

A tile that is not on the phone is never sent as empty, for that would mean open sea.

## How it runs

The Pebble app binds `WatchLinkService` when the watch app opens, starting Bushline's process if it must, and lets go of it 5 seconds after the watch app closes. After that nothing runs for the watch but the download of the base file. It is the one service that other apps can reach. PebbleKit takes calls only from the installed app that sends messages to the watch.

| In `androidApp/src/main/kotlin/nz/bushline/app/watch` | |
| --- | --- |
| `WatchLinkService` | The binding to PebbleKit. Acknowledges each message at once |
| `WatchLink`, `WatchQuestion` | When to say READY, the order of answers, and trying again. Plain Kotlin, with a fake sender in its tests |
| `WatchTiles` | From a tile's place to its bytes, "not here" or open sea |
| `WatchBase`, `WatchFiles` | The base file: finding, checking and replacing it |
| `GridPack` | Reads a tile from a grid pack on the disk |
| `WatchHost` | What outlives a visit of the watch app |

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
adb logcat -s Watch WatchBase
```

`Watch` then says when the service was bound, when READY was sent and taken, in milliseconds since the process started, and for each question how many tiles were asked for, sent and not here, the bytes, and the time. A message that the Pebble app or the watch did not take has a line with the reason. `WatchBase` logs only what went wrong. The setting lasts until the phone restarts.
