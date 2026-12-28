# The app and the watch

The [Bushline app for the Pebble Round 2](../pebble/README.md) gets its map from this app when it is on the phone, and from the Pebble app's phone script otherwise. The messages are in [formats.md](../pebble/docs/formats.md#messages).

## Who answers what

| Asked | Answered by |
| --- | --- |
| Map tiles at 32 m to the pixel and wider, to look at or to keep | This app, once it has the base file |
| Closer tiles | This app, where the phone has the Topo50 to [draw them](#closer-tiles) from. Otherwise it says that it does not have them, and the watch asks the phone script at once |
| The walk that this phone records, the route it follows, and the way back along that walk | This app alone |
| "Routes and walks", and each route of that list | This app: it is [the Library](#the-library-on-the-watch). The script adds what it alone has |
| Position, the other lists, cards, walks of the guide, ways over the tracks, walks that the watch records, the watchface | The phone script |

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

## The walk that this phone records

The watch shows it, and can pause it, carry on and end it.

- **What the watch is told** is what the app's own screen shows: whether the walk is being recorded, how far it is, and which route it follows. It is told at once when any of these change, and at most every 12 seconds when only the distance has, and only while the watch app is open.
- **What the watch asks for** goes to `TrackingService`, as from the notification, with the walk it is meant for. For another walk nothing is done. The app's screen follows the recording, so it looks as after its own buttons.
- **It goes on with the phone locked.** A paused walk keeps the service in the foreground, with the right to the position that it got when the walk was started on the screen, so carrying on need not ask Android again. On an Android 16 emulator that was locked with a PIN, positions came again after a pause of 70 seconds, after one in deep Doze, and with the app swiped away.
- **A walk that was cut short,** because Android ended the app or the phone restarted, comes back paused. Android does not let the app use the position again from out of sight, so carrying on and ending are left to the app's screen, and the watch is told so. It is told the same of a walk that stopped because this phone could not save it, until that is put away on the app's screen. Until the app has looked for such a walk it says neither READY nor PHONE, for "no walk" could be wrong.
- **The route it follows** is sent in the direction it is followed, with the app's own length and what is closed or has no track. The stops are DOC's huts and campsites within 150 m, or within 200 m of its end, and from the names in the base file the shelters, and the huts that DOC does not have. It has heights, a climb and a time that counts it only if this phone has the elevation of the whole line. Otherwise it goes without them, and is made again when it is asked for later. A line abroad is not sent, for New Zealand's grid does not hold there.
- **The way back** is the line walked so far, thinned to fit a message, at the pace of the walk.

The code that makes a route's bytes, in `shared/src/commonMain/kotlin/nz/bushline/shared/watch`, is the twin of the phone script's. Both have to make the bytes in `pebble/test/golden/lines.json`.

## The Library on the watch

- **The list** has saved routes and recorded walks, the newest first: a route by when it was last changed, a walk by when it began. It is made anew for each question, so a change in the Library is there the next time. A walk that is being recorded is not in it, nor is one that was cut short.
- **A row** reads as the phone script's own do, and is where the line starts. A route has the distance and the time of the route that the watch will get for it. They are made one after another for at most 1.5 seconds, and those that are not ready by then have their time in the next list. One of more than 512 points is not opened for the list, so it has the distance only. A walk has its day, its distance and how long it took from beginning to end, as in the Library. The script's own row of a walk leaves out the rests. Two walks with one name on one day have the time that they began in place of how long they took.
- **A route** is made as the one that is followed, over all of its parts, with "no track" from each to the next. A walk is thinned to a point every 15 m and smoothed as the script does it, and goes in the direction in which it was walked. The heights are only those that this phone has. The last 40 are kept as long as the process lives.
- **Ids** are the walk's start in seconds, and for a route a CRC-32 of its id in the Library. One that came from the watch keeps the id that the script has for it, so that it is one row also while the script has not heard that it is here.
- **The watch gets an answer within 6 seconds.** For a route that takes longer the watch says "The phone did not answer" and offers to try again. It is still made, so it is there when it is asked for again. One that was deleted in the meantime is "Not found".
- **READY names all this once the Library has been read.** It does not wait for that: there is a second one. If the Library cannot be read it never does, and the watch has the script's list, as without this app.

## What a watch recorded

A walk that was recorded on the watch is kept by the phone script. This app asks it, through the watch, for the walks and the wearer's own routes that this Library lacks, and adds them without a word (LINE in [formats.md](../pebble/docs/formats.md#messages)).

- **All else goes first.** A LINE message is sent only when the watch waits for nothing else and has asked nothing for a second.
- **Any message can be lost.** The watch passes a word on to the script only if it has nothing else to do at that moment, and this app hears that too. Until it does, it says the word again, up to three times. A list that does not come is asked for three times, after 10, 20 and 40 seconds, and pieces after 5. What comes in another state than the list says is asked for from its beginning, after a new list. After the third such trouble, or if the phone has no room, it is left for the next time that the watch app opens.
- **What has arrived is kept in a file,** so that the rest can come another day. Such a file goes when its thing is in the Library, when the script has another version of it, or when nothing was added for a month.
- **A walk becomes an ordinary recording** with its own times, heights and gaps, called `watch-<start in seconds>`. It is written beside the others under another ending, gets its title, and then its name, so that the process can end anywhere and leave all of it or nothing. The recording that is under way has files of its own and is not touched, nor is a walk that this phone recorded from the same second on.
- **A route becomes an imported one,** with the names along it as named points and "no track" as gaps. Its line is the thinned one that the watch follows, so it is a little shorter than the script says: under 1% on fifteen invented routes of 3 to 46 km, and up to 9% on six of about 100 km and more, which have to be thinned most.
- **The script is told that this Library has a thing** only once it is on the disk, or if nothing can ever be made of it: bytes that make no sense although their checksum is right, or a line outside New Zealand. The log then says which. One that was written in a later version of the format is left, with its bytes, for a later version of this app.
- **What the user deletes does not come back.** The Library remembers the ids of those that came from a watch. It is known to the script by a random number, which is lost together with the Library. After an installation from new the script offers everything again.

## Show on watch

A saved route has it in its "⋯", as has a walk of the DOC guide that has a line. A recorded walk has a button with a watch on it. It is only there on a phone that a watch app has spoken to, that is allowed to speak to it, and that still has the Pebble app.

If the watch app is open it is told at once (SHOW). Otherwise the Pebble app is asked to open it, and it is told once it has said its first word. After 15 seconds without that the phone says "Couldn’t reach the watch". So it does if the watch does not have the app, and at once if no watch is connected.

With two watches connected both open the app, and each shows the preview if it speaks up in time. The second has 5 more seconds after the first.

The route of a guide walk comes from the phone script, which knows the guide as it was when the watch app was made. For a walk that is not in that one the watch says "Not found".

## How it runs

The Pebble app binds `WatchLinkService` when the watch app opens, starting Bushline's process if it must, and lets go of it 5 seconds after the watch app closes. After that nothing runs for the watch but the download of the base file. It is the one service that other apps can reach. PebbleKit takes calls only from the installed app that sends messages to the watch.

| In `androidApp/src/main/kotlin/nz/bushline/app/watch` | |
| --- | --- |
| `WatchLinkService` | The binding to PebbleKit. Acknowledges each message at once |
| `WatchLink` | When to say READY, one message at a time, and trying again. Plain Kotlin, with a fake sender in its tests |
| `WatchTopic` | One kind of thing to speak of: `ShowTopic` what the user wants to see there, `PhoneTopic` the walk, `RouteTopic` a route, `ListTopic` the list, `TileTopic` tiles, with a `WatchQuestion` for each request, and `LineTopic` what the script has over. That is also the order in which the link lets them speak |
| `PhoneWalk` | The recording as a watch sees and steers it |
| `WalkRoutes`, `WatchStays` | The route that is followed, the way back and the lines of the Library, and the places to stay along them |
| `WatchLibrary`, `PhoneLibrary`, `WatchRow` | The Library as a watch sees it, and a row of the list |
| `LineParts` | What has arrived of a walk or a route |
| `WatchShow` | "Show on watch", until a watch has it or the time is up |
| `WatchTiles` | From a tile's place to its bytes, "not here" or open sea. Also the edition |
| `DrawnTiles` | The closer tiles, over `LocalTopo` and `WatchNative` in `topo/` |
| `WatchBase`, `WatchFiles` | The base file: finding, checking and replacing it |
| `GridPack` | Reads a tile from a grid pack on the disk |
| `WatchHost` | What outlives a visit of the watch app, and the thread that reads and draws tiles |

What came from a watch gets into the Library with `LibraryStore.takeWalk` and `takeRoute`, and `library/WristThings.kt`.

The user has to allow Bushline in the Pebble app, which asks when the watch app first opens. Until then the Library has a row "Pebble" that opens the Pebble app. Benchmark builds have another package name, which the watch app does not list, so they are never spoken to.

## Files

They are in `watch/` under the app's no-backup folder:

- `nz-watch-base-<date>-<hash>.tpk`, 24 MB: the country at 32 m to the pixel and wider, and the names for the closer levels. `/topo/watch.json` on Bushline's server names it under `base`. Its SHA-256 is checked before it takes the place of the last.
- `nz-watch-base-<...>.tpk.part`: what is here of one that is still being fetched. Android takes the network from the app a few seconds after the watch app has closed, if nothing else keeps it going, and the next visit goes on from there.
- `watch.json`: which file that is.
- `met`: there once a watch app has spoken to this phone. Without it nothing is fetched.
- `refused`: there while the Pebble app does not let Bushline speak.
- `line/`: what has arrived of walks and routes that are not in the Library yet. The names say what each is a part of.

`library/watch.txt`, beside the Library's own file, has the number that the script knows this Library by, and then the ids of what came from a watch and was deleted.

The base file is fetched on a network that is not metered, or on any network once an offline area is kept, like the [walking network](../toporender/NETWORK.md). "Unmetered downloads only" on the Offline maps page holds for it too, and its size is in "Map data" there. It leaves 16 MB of the phone's storage free, as an area does.

When the watch app starts Bushline's process, Android opens the network to it only some hundred milliseconds later. Until Android says so nothing is asked of the server (`NetworkParts` in `tileapi/`).

## Seeing what happens

```sh
adb shell setprop log.tag.BushlinePerf DEBUG
adb logcat -s Watch WatchBase BushlineTopo
```

`Watch` then says when the service was bound, when READY was sent and taken, in milliseconds since the process started, and for each question how many tiles were asked for, sent and not here, the bytes, how many were drawn from which pack, and the time. So it does for each route and list, for what came of each thing that the script had over, and for what the watch wanted done with the walk. "cold kit" is what the first tile from a pack took: opening it, reading blocks, and the tile with both. A message that the Pebble app or the watch did not take has a line with the reason. `WatchBase` logs only what went wrong, and `BushlineTopo` says at which tile or block the renderer failed, and why. The setting lasts until the phone restarts.
