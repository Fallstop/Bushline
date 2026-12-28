# Formats the watch, the phone script and the builders share

All integers are little endian. `str8` is a length byte, then UTF-8. Positions are NZTM2000 whole metres, `E` east and `N` north, as `i32`. Outside NZTM's reach (the Chathams, overseas) there is no map.

## The pixel grid

A level is a number of metres per pixel, each twice the last: 4, 8, 16, 32, 64, 128, 256 and 512. Its index is 0 to 7.

```text
px = floor(E / mpp)            py = floor((8192000 - N) / mpp)
tile x = px >> 7               tile y = py >> 7            128 pixels a side
block x = tile x >> 2          block y = tile y >> 2       4 by 4 tiles
page x = block x >> 5          page y = block y >> 5       32 by 32 blocks
```

Grid north is up. True north is `atan(tan(lon - 173) sin(lat))` west of it, up to 4.7 degrees.

## Grid pack (`.tpk`)

An immutable file of blocks on a square lattice, read by range. Made for the map, its base and the heights.

```text
0    "BUSHGRID"
8    u32 version, 1
12   u32 headBytes: everything a reader needs before its first page
16   u32 jsonBytes, then JSON
     page tables: for each layer, cols * rows * u32, the file offset of a page, or 0 for none
headBytes: pages, each 1024 * u16 block length (row by row, 32 by 32), then those blocks back to back
```

The JSON: `{"what": "map" | "base" | "heights", "built": "YYYY-MM-DD", "sources": ["credit line", ...], "layers": [{"unit": 4, "x0": 0, "y0": 0, "cols": 0, "rows": 0, "table": <file offset of its page table>}, ...]}`. `x0`, `y0` is the first page. `unit` is metres per pixel for the map, metres between posts for heights. A block of length 0 has nothing in it.

### Map block

16 tiles, row by row: `16 * u16 length`, then the tiles. A tile is

```text
u16 coded       bytes of coded pixels
coded           see toporender/crates/topo-watch/src/codec.rs
labels to the end of the tile, most important first:
  u8 x, u8 y    pixel in the tile
  u8 kind       low nibble: kind; 0x10: a height follows; 0x20: a place id follows; bits 6-7: size, 0 to 3
  i16 height    metres, if flagged
  u32 id        if flagged
  str8 name     may be empty for a spot height
```

Kinds: 0 hut, 1 campsite, 2 peak, 3 saddle, 4 spot height, 5 lake or bay, 6 stream or river, 7 town or locality, 8 ground (range, ridge, valley, glacier, forest), 9 waterfall, 10 shelter.

### Base

What a phone app keeps of the map for the whole country, to draw 4, 8 and 16 m itself where it has Topo50. It is a pack with the layers of the map, made from it by `topo-watch base`, and is some 24 MB.

At 32 m and wider each block is the map's, byte for byte. At 4, 8 and 16 m a block has the same form, but a tile is names only: `coded` is 0, and the labels follow as they are in the map's tile. A tile with no names there is of length 0, and so is a block with none. So at these three levels, unlike elsewhere, a length of 0 says nothing about sea.

`built` is the date of the map, and so is the date in the file's name.

### Heights block

Layer unit 62.5 m. A block is 129 by 129 posts, 8 km a side, north west corner first, row by row; its last row and column repeat its neighbours' first, so a position never needs two blocks. The lattice is `block x = floor(E / 8000)`, `block y = floor((8192000 - N) / 8000)`; post `(i, j)` is at `E = bx * 8000 + i * 62.5`, `N = 8192000 - by * 8000 - j * 62.5`.

A post is its height in steps of 2 m plus 1, or 0 for no data; sea, and ground below it, is 1. It is coded as the residual against the median predictor (LOCO-I: a left, b up, c up left; `c >= max(a,b) ? min(a,b) : c <= min(a,b) ? max(a,b) : a + b - c`; off the block, 0; first row uses a, first column uses b), zigzag, then Rice with one parameter for each run of 129 posts (a row): 4 bits of `k`, then for each post the quotient in unary (`q` ones, a zero) and `k` low bits. Quotients of 24 or more are written as 24 ones and then 16 raw bits. Bits fill bytes from the top. A block with no land in it has length 0.

## Route

What the watch follows. Encoded by the walks builder and by the phone script, at most 4096 bytes.

```text
u8  version, 1
u8  flags        1: has heights, 2: ends where it starts
str8 name        at most 40 bytes, cut at a character
u32 metres       true length, before simplifying
u16 climb, u16 descent       metres
u16 minutes      walking time one way, DIN 33466 (shared/.../WalkingTime.kt), not rounded; the phone script puts DOC's own in
                 a walk of the guide where that is longer and of the same line, the least of a range, and in the way
                 back what it takes at the pace of the walk so far
u8  shift        points are in units of 1 << shift metres
i32 E, i32 N     the origin, in metres: the middle of the bounding box
u16 points       2 to 900
points * (zigzag varint dE, zigzag varint dN)      the first from the origin, each other from the one before
u8  heights      0, or 128
heights * i16    metres, evenly spaced, first and last at the ends
u8  stops        at most 24, in order
  u32 along      metres
  u8 kind        low 5 bits: as for labels, 14 a place a GPX file names, 15 the finish; 0x80 closed and 0x40 has an alert, as the phone last heard; 0x20 lies over 100 m off the line
  u32 id         place id, or 0
  str8 name      at most 30 bytes
u8  marks        at most 24
  u32 from, u32 to    metres
  u8 kind        1 closed, 2 no track (a straight line)
```

Flag 2 means the last point is the first. Without heights, climb and descent are 0 and the minutes are for the distance alone. The last stop is always where the route ends: a hut, campsite or shelter within 200 m of it and nearer to it than to the start, or a hut further on that the walk is named for, which the phone then marks as off the line, or else, and on every loop, one of kind 15 named "Finish". A hut on the tail of a loop, which is walked out and back, is a stop both times.

Distances along, those of the heights too, are measured on the points as they are here, in their units, and scaled evenly so that the whole comes to `metres`. A line loses more of its length where it winds, so what was measured on the full line is moved: between two points that were kept, in proportion. Both encoders do this in the same order with plain square roots, and agree to the byte.

`shift` is the least that lets every point fit an `i16` from the origin. Halves round up, and the origin rounds down. Simplify by Douglas-Peucker at 5 m, and 1.25 times coarser at a time only until the route fits both limits. The watch refuses a route of 0 metres, or one whose points are all in one place.

## Place id

CRC-32 (IEEE) of the feature id the guide and the live alerts use: `doc:<id>` for huts and campsites, `doc-walk:<guid>` for walks, `linz:<t50_fid>` for huts only LINZ has.

## `/topo/watch.json`

```json
{"schemaVersion": 1,
 "map":     {"url": "/topo/nz-watch-map-20261228-<12 hex>.tpk", "bytes": 0, "sha256": "", "headBytes": 0},
 "heights": {"url": "/topo/nz-watch-heights-...tpk", "bytes": 0, "sha256": "", "headBytes": 0},
 "base":    {"url": "/topo/nz-watch-base-20261228-<12 hex>.tpk", "bytes": 0, "sha256": "", "headBytes": 0}}
```

`base` is made from the `map` beside it, and the phone script has no use for it. The files named here stay for three days after others take their place, for a phone asks once a day. The walks file is route blobs back to back. `places.json`, in the phone script, names it and says where each blob is, so it stays for as long as an app that names it is in use.

## `places.json`

Bundled in the phone script, so that huts work with no coverage.

```json
{"date": "2026-12-13",
 "facilities": ["Heating", "..."],
 "stays": [[id, kind, E, N, height, "name", "category", bunksOrSites, flags, facilitiesMask], ...],
 "walks": [[id, E, N, "name", "time", "distance", "difficulty", flags, offset, length, metres, "rivers", "tides", endE, endN], ...],
 "walksFile": "nz-watch-walks-20261213-<12 hex>.tpk"}
```

`kind` is 0 hut, 1 campsite, 10 shelter. `height` and `bunksOrSites` are -1 when unknown. Stay flags: 1 bookable, 2 closed, 4 not a DOC hut. Walk flags: 1 no dogs, 2 closed, 4 dogs allowed on a lead or with a permit. `length` 0 means no line. Sorted by `E`.

A walk's `E`, `N` is the start of its line, or DOC's marker, which is not at the start, when it has none. `endE`, `endN` is where the line ends, or 0 for a loop and for a walk with no line. The builder never sets walk flag 2: the guide does not say when a walk is closed, only the live alerts do. `category` is DOC's for a DOC hut or campsite; for the others it is "Private", "Historic" or empty.

`rivers` and `tides` are DOC's own sentences on crossings, floods and tides, whole and at most 221 characters, chosen by the phrases in `tooling/maps/watch_water.py`. Empty means that DOC says nothing, not that there is nothing to cross.

## Messages

Between the watch and the phone script, both ways, an AppMessage of a `Type` (key 10000, u8) and a `Body` (10001, bytes). Every one from the watch also has `Room` (10002, u16), the longest body it can take. The phone sends one at a time, the next when the last is acknowledged. An answer is the word that a request was heard: an acknowledgement is not. The phone script starts from nothing each time the app does. It says READY then, in answer to HELLO, and when it hears of a new map.

From the watch:

```text
1 HELLO   u8 protocol
2 WHERE   u8 how: 0 any recent fix, 1 a good one now, 2 keep telling, 3 stop;  u8 seconds between them, from the app only
3 TILES   n * (u8 level, u16 x, u16 y)
4 LIST    u8 what: 0 huts, campsites and shelters near a place, 1 walks near it, 2 your routes and walks, 3 search
          i32 E, i32 N     the place, or 0, 0. For 2, E is 1 when Bushline is asked too: the script then leaves out what that has
          str8 words       of a search
5 CARD    u32 id           of a hut, campsite, shelter or walk
6 ROUTE   u8 from: 0 a walk of the guide, 1 a route of yours, 2 over the tracks, 3 back along the walk being recorded, 4 a recorded walk
          u32 id           comes back with the answer; for 3 and 4 when the walk began, for 2 any number
          and, of use for 2 only:
          i32 E, i32 N     where the walker is
          i32 E, i32 N     where to
          str8 name        of where to
7 WALK    u8 state: 1 being recorded, 2 paused, 3 ended, 4 thrown away
          u32 started      when it began, which is its id
          u32 metres, u32 seconds moving, u16 climb, u16 descent      as the watch counts them
8 KEEP    as TILES, to be kept for use with no signal
9 RELIEF  u8 level, i32 x, i32 y      a pixel of the map at that level
          u8 pixels between contours  that would be about right
11 LINE   what Bushline says to the script, passed on: see below
```

A TILES or KEEP takes the place of the last one of its type, whose tiles still to come are not sent. Of several RELIEFs only the last is answered.

From the phone:

```text
0x81 READY  u8 protocol;  u32 edition of the map: CRC-32 of its URL, or 0 for not known yet;  the watchface's settings
0x82 FIX    one or more, the oldest first, of:
            i32 E, i32 N (0, 0 outside New Zealand);  u32 time;  u16 accuracy;  i16 height or -32768
            u16 speed, cm a second, or 0xffff;  u16 course from true north, 65536 to the turn, or 0xffff
            i32 latitude, i32 longitude, in 1/100000 degree
0x83 TILES  n * (u8 level, u16 x, u16 y, u16 length, the tile)      a length of 0 is open sea
0x84 LIST   u8 what;  n * place         the best first: 24 at most, or all that are yours, as far as they fit. The watch takes 30
0x85 CARD   place
            u8 figures * (str8 label, str8 value)
            u8 alerts;  u8 how many of them, the first, are in the way of a visit;  u8 how many after those are no alerts but
                      what DOC says of rivers and tides;  alerts * (str8 heading, u16 length, text)
                      one with no text is only a word on the alerts, such as how old they are
            u8 facts * str8
0x86 ROUTE  u8 from;  u32 id;  a Route blob
0x87 WALK   u8 state;  u32 started                                as heard: the watch asks again until an ended walk is
0x88 KEEP   as TILES
0x89 RELIEF as asked;  75 * 75 varints
0x8b LINE   what the script says to Bushline
0x8f SORRY  u8 type of the request;  u8 why: 1 location not allowed, 2 no fix, 3 no network, 4 no track goes there, 5 not known,
                                         6 too far to look for a way, 7 you are there already
```

RELIEF is the shape of the ground for the contours of the watchface's white looks. They are 2 m to 1000 m apart, as suits the ground and the width of the map: the time is read through them. It has a height every 4 pixels, row by row, the 38th of the 38th row on the pixel asked for. The phone chooses the contour interval, and a height is in 64ths of it from half an interval over the sea, less a multiple of five intervals: a contour is wherever a multiple of 64 is passed, and a heavy one a multiple of 320. Heights are over 0 and under 16384. Each is sent as what it is more than a guess, zigzag coded: with `a` before it in the row, `b` over it and `c` over `a`, that is `a + b - c`, but no less than the lesser of `a` and `b` and no more than the greater. In the first row and the first of each row what is missing is 0, and the guess is `a + b`.

A place is `u32 id, u8 kind, u8 flags, i32 E, i32 N, i16 height or -32768, str8 name, str8 note`. Kinds are those of map labels, and 11 a walk of the guide, 12 a route of yours, 13 a recorded walk. Flags: 1 closed, 2 bookable, 4 has an alert, 8 has a line to follow, 16 not a DOC hut, 32 the place is the far end of a walk, which is nearer than its start, 64 its route is Bushline's to give and not the script's.

The phone sees every fix the watch does while the app is open, so it keeps the line of a recorded walk, with times and heights. WALK tells it when. The watch's own line is for drawing.

### Bushline's own app

The phone may have two who answer the watch's app: the phone script, and Bushline on Android. The phone gives both of them every message. A `Type` with the bit `0x40` is to or from Bushline, and one without it to or from the script. HELLO never has the bit. These are all there are:

```text
0x43 TILES, 0x48 KEEP   from the watch, as without the bit
0x44 LIST   u8 what: 2 your routes and walks;  the rest is as without the bit, and of no use
0x46 ROUTE  u8 from: 1 a route of its Library, 3 back along the walk that the phone records, 4 a walk of its Library,
                     5 the route that the phone follows
            u32 id           when the walk began, or the route's id;  for 3 the rest is as without the bit, and of no use
0x4a PHONE  u8 do: 0 only say how it is, 1 pause, 2 carry on, 3 end
            u32 started      which walk, or 0 for do 0
0x4b LINE   what the script says to it, passed on

0xc1 READY  u8 protocol;  u32 edition of the map that it draws, or 0 while it has none
            u32 what it answers now, a bit for each: 3 TILES, 8 KEEP, 10 PHONE, 11 LINE, 16 + 2 LIST of 2, 24 + n ROUTE from n
0xc3 TILES, 0xc8 KEEP   as from the script: as many tiles as fit in Room, in the order they were asked for
0xc4 LIST   u8 what;  n * place      the newest first, 30 at most, as far as they fit. Kinds 12 and 13, flags 64 and 8
0xc6 ROUTE  u8 from;  u32 id;  a Route blob
0xca PHONE  u8 state: 0 no walk, 1 being recorded, 2 paused, 3 stopped by itself or could not be saved, and only the phone's own screen can carry on
            u8 flags: 1 it follows a route
            u32 started      when the walk began, which is its id, or 0
            u32 metres       walked
            u32 route        the id to ask ROUTE from 5 for, or 0
0xcb LINE   what it says to the script
0xcc SHOW   u8 from: 0 a walk of the guide, 1 or 4 as in ROUTE;  u32 id;  str8 name
0xcf SORRY  u8 type of the request, without the bit;  u8 why: as from the script, 8 only on the phone itself, and 0 it takes too long, so ask again
```

- **READY** is said when the watch's app opens, in answer to HELLO, and on hearing anything if this process of Bushline has not said it since the watch's app opened. It is said again when what is in it changes.
- **Tiles that Bushline lacks** are left out, for a length of 0 is open sea. SORRY follows once, after the others. The watch then asks the script for those at once, and only the script's SORRY means that they cannot be had now.
- **The walk that the phone records** is Bushline's alone: PHONE, and ROUTE from 3 and 5, never go to the script, and WHERE and WALK never to Bushline. It answers PHONE and ROUTE from 5 whenever it is there, also with no map, and ROUTE from 3 while its walk is under way, recorded or paused. The watch asks it for that way back, and the script for the one along its own walk.
- **PHONE is said** right after READY and any SHOW, at once when the state, the flags or the route change, and at most every 12 seconds when only the metres do. It is also the answer to PHONE from the watch, with the state after what was asked is done. A `do` names a state and not a step, so to ask twice does no harm. One for another walk than the one under way does nothing, and is answered too.
- **State 3** is for a walk that was under way when Bushline was ended, which Android may not let it go on with. The watch says so once for each walk.
- **A route of the phone's** comes in the direction in which the phone follows it, with the phone's own figures. It has another id whenever its line, name or direction changes, and otherwise the same one, also on another walk.
- **Your routes and walks** are asked of both while Bushline answers for them. What it has comes first, and what only the script has is added: its routes at the top, and a walk by when it began. One that both have, with the same id, is Bushline's: a walk's is when it began, and a route that Bushline took over keeps the script's. How long a walk took is in Bushline's row from its beginning to its end, as in the Library, and in the script's without the rests. A search, LIST of 3, is of the script's alone.
- **SHOW** opens the look at that route on the watch, in the place of another that is open and over anything else. The watch then asks for the route as for one in a list. That of a walk of the guide, whose id is its place id, comes from the script.
- **An acknowledgement** says no more than that somebody was there. Both acknowledge every message at once, also what is for the other, and the watch goes by the first word that comes. If Bushline has died, the phone refuses messages for it.
- **Bushline says something within 6 seconds** while it owes an answer. If not, the script is asked for the tiles and for all your routes and walks, and what else Bushline was asked for has failed. A new request does not give it longer. Any word from it, and it is asked again. After three such silences with no answer between them it is not, until the watch's app is opened again or the phone comes back.
- **The script leaves a request with the bit alone,** and stops what it was sending of that type if that is TILES or KEEP. A ROUTE that it was asked for has nothing to do with one that Bushline is. Bushline does not stop for one without the bit: SORRY does not say which request it is about, so the watch may take one for its newest, and ground that Bushline has would then wait for a signal.
- **The two do not wait for each other,** so one can find the watch's inbox full. The message is refused then, and is to be sent again a moment later.

### LINE

By this Bushline takes over the walks and routes that the script has and its Library lacks. The two cannot speak to each other, so the watch passes on what each says: the body of a `0x8b` from the script goes out unchanged as `0x4b`, and that of a `0xcb` from Bushline as `0x0b`. It does so only while Bushline answers LINE and the watch itself has nothing on its way and waits for no answer. Otherwise what was said is lost, and whoever wants something says so again.

```text
from Bushline:
u8 0;  u32 library                        what have you that this Library lacks?  A random number that this installation keeps
u8 1;  u32 id, u32 from, u8 pieces        send that one from this byte on, in so many pieces, 1 to 4
u8 2;  u32 id                             it is here, or is not wanted

from the script:
u8 0;  n * (u32 id, u8 kind, u32 bytes, u32 crc)     what it has, 15 at most, or none.  kind: 0 a recorded walk, 1 a route of yours
u8 1;  u32 id, u32 from, bytes            a piece, of 200 bytes but for the last
```

- **What it offers** are its walks, the newest first, and then its routes. An id is that of LIST. The CRC-32 (IEEE) is of all the bytes of one. A walk with no line is not offered, nor the one being recorded.
- **It offers** when it is asked, when it is asked for a piece of something else than it last offered, and by itself when a walk has ended or a route was added, once a Library has ever asked.
- **It says one thing at a time.** It hears `0x4b` too, so it knows what the watch has passed on, and says it again if that does not come: after 1.2 seconds, then twice as long each time, six times in all. So a piece can come twice, and one asked for can come after Bushline has asked again. A new request takes the place of the pieces still to be sent. An offer still to be made comes after them.
- **After 2** that one is not offered again to the same library. To another number everything is new. Bushline says 2 also for what its user has deleted. So a file that is added on the settings page again after that does not come back to the Library, and is not in the list while Bushline answers. A name that is given there after 2 does not reach the Library either.
- **A walk that loses detail** to make room, or is given another name, has another CRC, and is then to be taken from its first byte. While the script goes on running, one that it has begun to send stays as it was offered.
- **Bushline** speaks only when it owes the watch nothing and has heard no other question for a second. It too says one thing at a time, for it hears `0x0b`: what the watch has not passed on is said again after 1.2 and then 2.4 seconds, and after 4.8 more it goes on. It asks once each time the watch's app opens, and again when it has everything if the list was full.

The bytes of a route are its Route blob. Those of a walk:

```text
u8  version, 1
str8 name
u32 metres, u32 seconds moving, u16 climb, u16 descent      as the watch counted them
points to the end, at least 2, each after the one before, and the first after time 0, place 0, 0 and height 0:
  varint     seconds * 2, and 1 more if it starts a new line after a pause or a gap
  zigzag varint dE, zigzag varint dN
  varint     0 for no height, or else twice the rise + 1, or twice the fall
```

A height after a point without one is a rise from 0. Time never goes back: if the phone's clock was put back during a walk, a new line starts there at the time of the point before, and the times from there on are ahead of the clock.

[`test/golden/link.json`](../test/golden/link.json) has some of these messages as bytes, and [`given.json`](../test/golden/given.json) a walk, for the tests of both.
