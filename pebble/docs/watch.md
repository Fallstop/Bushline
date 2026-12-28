# Memory, storage and the link

## Memory

An app has 128 KB for code, data and heap together, and a stack of 4 KB. `node tools/build.mjs app` prints how much of it the code takes. With the map on screen the heap holds:

| | KB |
|---|---|
| the picture of the map, given back while another screen is on top ([cells.c](../common/c/cells.c)) | 18 above the panel, 24 for the whole screen |
| fonts, and glyphs for text over the map | 6 |
| the inbox and outbox of messages | 5 |
| the walk being recorded | 4 |
| a route being followed | 1 to 4, and 4 more for a moment as it loads |
| the directory of tiles in flash | 2.5 |
| the list of tiles to keep, until they are here | 1 |
| tiles, and the names on them | what is left, 6 at the most |

Any `malloc` can fail, and the system's own can too: opening a screen with nothing left ends the app. So the store leaves 1.5 KB free, and the map 4 KB for the store and the system. A map that finds too little loses its shading first, and then has blank squares, which means that the code has grown too large.

The store does with less when it must: it lets go of what it used longest ago, and with no memory at all it writes a tile straight to flash. No array on the stack is over 256 bytes: `g_scratch` is there for those.

**The watchface** has no walk, route or list to hold, and gives back what it does not need until the map moves: tiles, the blocks of the picture that stayed empty, the fonts if the look has no words, and the shape of the ground if it draws none. 56 to 67 KB of its heap are then free, and 47 to 61 KB of it are in one piece.

## Drawing

What a frame of the watchface takes, in milliseconds of 250,000 instructions, as [`tools/bench`](../tools/bench/run.py) counts them in the emulator. Waiting for flash and memory comes on top.

| | The first, with 6 to 12 tiles to decode | All of it again | Another minute |
|---|---|---|---|
| Topo, stacked and tall | 44 | 3 | 1 to 2 |
| White, stacked and tall | 52 | 6 to 7 | 6 |
| Faded, ruled, hands | 23 to 50 | 2 to 4 | 1 to 2.5 |

- The map goes to the frame buffer cell by cell, four pixels at a time, from a table of what each two pixels of a cell look like ([cells.c](../common/c/cells.c)).
- The white looks work on a row of the screen as 9 words, a bit for each pixel, with one such row for each kind of mark ([marks.h](../watchface/src/c/marks.h)).
- A run of pixels starts on any of them, not on a word. The processor allows that for a load or a store of one word, but not for two at once, which the compiler makes of neighbouring ones: hence `Four` in [ink.h](../common/c/ink.h). An app that gets this wrong ends in a fault on the watch and in the emulator, but passes the tests on this machine.
- What is written as words and changed by two bytes needs `Pair`, also in ink.h. With a plain `uint16_t` gcc may go on with the word it read before.
- The system's `memset` and `memcpy` take about 4 instructions a byte. `ink_fill` takes less than one.

## Storage

Flash holds values of up to 256 bytes under a number, and [store.c](../common/c/store.c) spreads tiles over them:

```text
99              the edition of the map
100 up          the directory: 8 bytes for each slot, 32 slots to a record
1000 + 12 n     the first record of slot n: the tile's key (4 bytes), then the tile
1001 + 12 n ... the rest of it
```

The app's own keys are in [app.h](../app/src/c/app.h), but for two: 120 to 138 are the last list of huts ([kept.c](../app/src/c/kept.c)), and 5000 up are the marks ([marks.c](../app/src/c/marks.c)). The watchface's are in its [main.c](../watchface/src/c/main.c), and 10 up are the shape of the ground ([relief.c](../watchface/src/c/relief.c)), about 6 KB.

**The system's file is a log.** A value that changes is added at the end, and what it was before stays as waste until the file is full, when all of it is written anew. On a Round 2 a write takes 2 ms while the file has room and 10 ms when it is nearly full, and the longest stop seen, with 360 KB written, was 0.4 s. A look-up walks the log from the last record used. So:

- In the app 200 KB are for tiles: 320 slots of 640 bytes on average. The file then has 307 KB, and is written anew after 70 to 110 new tiles. More tiles would mean more of those stops, and a larger file is untested. The watchface has 40 slots.
- The records of a tile are written together and read in order. Nothing is looked up that the directory does not list.
- What was last used when is written only as the app closes.

**A power cut can come between any two writes.** The directory is written after the tiles, so it can list a tile that another has taken the place of. The key at the start of the tile tells, and it is then fetched again.

**A new edition of the map** makes every tile an old one, and is noted last. An old tile is drawn, and kept, until its new one is here: that is asked for when the tile is in view, and by [keep.c](../app/src/c/keep.c) when it is one to keep. The new one is written to another slot before the old one is let go, for half of each under one key would pass for a whole tile. So with no signal nothing is lost.

**What is kept and what passes.** Up to four fifths of the room, 160 KB, are for tiles to keep, and are never written over. The rest is for what was looked at, the oldest going first. In average country the 160 KB hold one of these:

| | Tiles | KB |
|---|---|---|
| 2 km around a place, at every zoom | 103 | 67 |
| 3 km, at every zoom | 203 | 129 |
| 5 km, all but the closest zoom | 142 | 110 |
| 10 km, all but the two closest | 150 | 126 |
| a walk of 56 km at 8 and 16 m a pixel, and some of it from further off | 212 | 159 |

Steep country takes more: 3 km around Arthur's Pass lacks its edge at the closest zoom. [cover.c](../common/c/cover.c) decides which tiles, the most useful first, and `test/run.sh cover` prints these figures.

For a route these are 16 and 8 m a pixel, to follow it by, then 64 and 32, then the three widest zooms, then more ground on both sides, and 4 m last. Each goes from the walker to the end, and then back to the start. A route comes before a place that was kept earlier, and takes its room if it must. A place asked for while a route is followed comes before that. The watch says what is there, by looking for it, and not what was planned: "8.6 km of it kept" is how far ahead the map at 8 m a pixel goes without a gap.

## The link

Each message makes the link fast, and costly, for ten seconds: the watch asks for that itself whenever it sends, and to say that a message has come is to send. Tiles are therefore asked for 16 at a time, and sent in as few messages as they fit in. They come at 25 to 30 KB a second.

**What is on screen** ([fetch.c](../app/src/c/fetch.c)). A request takes the place of the one before it, on the phone too, so what was dragged past is not waited for. Tiles missing from the view go first. What is left of the 16 goes to the ground ahead of a drag, then to the next zooms. The map says that it has no signal when there is nothing to show and a request has failed, or has had no answer for 8 seconds. After a failure it asks again in 15 seconds, then twice as long each time up to 4 minutes, but in 4 seconds for new ground. When the phone comes back it asks at once.

**What is kept** ([keep.c](../app/src/c/keep.c)). A place is kept when the wearer says so, and a route while it is followed and for a day after. Both wait while the map is being moved or filled. After a failure they wait 30 seconds, then twice as long each time up to 16 minutes. What to keep is saved, and which tiles are here is known from the directory, so it goes on after a restart where it was. What is missing comes before what is of an older map. A route that does not fit is planned again every 3 km.

**The launcher's line** ([glance.c](../app/src/c/glance.c)) is written as the app closes. A distance shows for 20 minutes after the position it was measured from, and then gives way to the route's name, or to nothing.

## Tests

`test/run.sh` runs the C on this machine, once with checks of memory and once without, as the watch gets it: some mistakes show in only one of them. `test/pebble.h` and `test/pebble.c` stand in for the watch: a flash that counts calls and can fill up, be spoiled or lose power at any write, and a heap that can run out.
