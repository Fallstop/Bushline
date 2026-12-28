# Memory, storage and the link

## Memory

An app has 128 KB for code, data and heap together, and a stack of 4 KB. `node tools/build.mjs app` prints how much of it the code takes. With the map on screen the heap holds:

| | KB |
|---|---|
| the picture of the map, given back while another screen is on top ([cells.c](../common/c/cells.c)) | 18 above the panel, 24 for the whole screen |
| fonts, and glyphs for text over the map | 6 |
| the inbox and outbox of messages | 4.5 |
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

Flash holds values of up to 256 bytes under a number, and [slots.c](../common/c/slots.c) spreads tiles over them. [store.c](../common/c/store.c) has those in memory.

```text
97              the edition of the map that Bushline's own app draws
98              what that app answered when it was last there
99              the edition of the server's map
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

**A new edition of the map** makes every tile an old one, and is noted last. An old tile is drawn, and kept, until its new one is here: that is asked for when the tile is in view, and by [keep.c](../app/src/c/keep.c) when it is one to keep. The new one is written to another slot before the old one is let go, for half of each under one key would pass for a whole tile. So with no signal nothing is lost. The server's map and what Bushline's own app draws have an edition each: that the other of the two answers now makes no tile old.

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

Each message makes the link fast, and costly, for ten seconds: the watch asks for that itself whenever it sends, and to say that a message has come is to send. Tiles are therefore asked for 16 at a time, and sent in as few messages as they fit in. They come at 25 to 30 KB a second. The outbox has 256 bytes, which is room for a body of 231. The longest is a request for 17 tiles, 85 bytes, and the build checks those whose length can vary.

**Who answers** ([link.c](../common/c/link.c)). The phone may have the phone script, which reads the server's map, and Bushline's own app, which draws the map from what the phone holds. The app is asked first for the tiles, if it says that it answers those. What the app lacks goes to the script at once, so a screen of such ground takes one message more each way. A request is kept, less the tiles that have come, until all are here or the script says that it cannot get them. The walk that the phone records and the routes that the phone has are asked of the app alone. Without it, whoever asked is told at once. Your routes and walks are asked of both. Everything else is for the script.

- An app that was there last time has 1.5 seconds to say so, from when the script does. Until then no tiles are asked for, as the script would do the work twice.
- An app that owes an answer and has said nothing for 6 seconds, or whose phone has refused three times in a row, whatever the script says meanwhile, is taken to be gone. The script is asked for the rest of the tiles and for all your routes and walks, and what the app alone was asked has failed. [formats.md](formats.md#bushlines-own-app) says when it is asked again.
- The phone also refuses for a dead app what is for the script. The script refuses nothing, so a request to it that was refused has been heard. If it were sent again, the script would begin again.

The watchface asks only the script, and is built without any of this.

**The walk that the phone records** ([phone.c](../app/src/c/phone.c)). The watch has only its figures, not its line, so it draws no line of it and does not say when to turn back for daylight. The time is counted from when the walk began. A walk that the watch records comes first, and hides the phone's until it has ended.

- Nobody tells the watch that Bushline has died. So with a walk under way, and no word of it for 30 seconds, the watch asks at the next minute. If nothing comes it is known within 6 seconds more. The panel then keeps the last distance and time, with their age under them, the mark at the clock is grey, and "Record a walk" is offered. A press of "Pause" finds out sooner. It goes on asking once a minute, for an app that was only slow has nothing to say by itself of a walk that is paused.
- Until the app has spoken nothing is shown as being recorded. The route that is followed is in flash, and is there at once.
- `KEY_PHONE` in flash has the id and name of the phone's route, the walk that it was for, whether it is the one that the watch follows, and which walk is known to have stopped by itself. So a route of the phone's ends with the phone's, also when the watch's app was closed meanwhile, and one that the walker picked here stays. The same route on another walk is followed anew, from its start.
- A phone that has stopped by itself no longer follows. The watch keeps the route then, until the phone has another or its walk is put away.
- A route needs some of the memory that the picture of the map has, so that is given back first, and taken again when the route is there.

**Your routes and walks** ([places.c](../app/src/c/places.c)). What either sends is shown as soon as it is here, and the row that was chosen stays chosen when the other's come in between. The rest of the order is in [formats.md](formats.md#bushlines-own-app). Of what both send 30 rows show.

- The body from each is kept as it came, and the rows point into them. With 30 rows from Bushline and 29 from the script 12.8 KB of the heap were left. If there is no room for the second, the first shows alone.
- Whose a route is goes with its id until the route is here. A route that is followed is kept in flash as its line, so after a restart it needs neither of the two.
- A route that the phone shows ([preview.c](../app/src/c/preview.c)) opens with a short pulse, and with its name until the line is here. It takes the place of another that was open, so one press of Back leads to what was there before. A recording goes on under it, and so does the question of whether to keep a walk that has ended.

**What the script and Bushline say to each other** passes through the watch without being kept. Each is sent on in the callback that it came in, straight from the inbox, or not at all: there is no queue, for it is cheaper that the phone says it again than that a tile, a list or the word of a walk waits. In the emulator a walk of 18.5 KB went over in 5.9 seconds, with a Bushline that answered at once, and the heap had no less free meanwhile. When the watch's app closes, Bushline goes on from the byte it had when it is opened again.

**What is on screen** ([fetch.c](../app/src/c/fetch.c)). A request takes the place of the one before it, on the phone too, so what was dragged past is not waited for. Tiles missing from the view go first. What is left of the 16 goes to the ground ahead of a drag, then to the next zooms. The map says that it has no signal when there is nothing to show and a request has failed, or has had no answer for 8 seconds. After a failure it asks again in 15 seconds, then twice as long each time up to 4 minutes, but for new ground in 4 seconds, or at once if Bushline's app answers. When the phone comes back it asks at once.

**What is kept** ([keep.c](../app/src/c/keep.c)). A place is kept when the wearer says so, and a route while it is followed and for a day after. Both wait while the map is being moved or filled. After a failure they wait 30 seconds, then twice as long each time up to 16 minutes. What to keep is saved, and which tiles are here is known from the directory, so it goes on after a restart where it was. What is missing comes before what is of an older map. With no signal, Bushline's app is still asked for all of it: tiles that it lacks are passed over, and tried again after the wait. A route that does not fit is planned again every 3 km.

**The launcher's line** ([glance.c](../app/src/c/glance.c)) is written as the app closes. A distance shows for 20 minutes after the position it was measured from, and then gives way to the route's name, or to nothing.

## Tests

`test/run.sh` runs the C on this machine, once with checks of memory and once without, as the watch gets it: some mistakes show in only one of them. `test/pebble.h` and `test/pebble.c` stand in for the watch: a flash that counts calls and can fill up, be spoiled or lose power at any write, and a heap that can run out. [`test/link/phone.h`](../test/link/phone.h) is the phone: a script and an app that each may be slow, silent, dead or not there, and an app that lacks some of the tiles. `link_test.c`, `link_alone_test.c` and `link_line_test.c` have named cases, `link_any_test.c` 20,000 phones made at random, and `sources_test.c` runs `fetch.c` and `keep.c` over the link. [`test/link/bushline.h`](../test/link/bushline.h) adds a Bushline that records a walk and follows a route, for `phone_test.c` and, with 400 days made at random, `phone_any_test.c`. `menu_test.c` has the rows of the menu by what is under way. `library_test.c` has the list of two and the routes that the phone shows, and `library_any_test.c` 500 lists made at random, each held against a plain sum of what should be on it.

`handover.test.ts` has the script's part of LINE, over a watch that loses some of what it should pass on.
