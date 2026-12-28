# The walking network

Every road and track in the country as one routable graph, so a leg in the
app can follow the lines the Topo map draws instead of only DOC's. Built from
the same LINZ rows as the map, so a routed leg lies on the printed line.

Most of it is written twice, with the same files and the same answers. All but
the tool and the readers of source data is without I/O:

| Blood | Rust | |
|---|---|---|
| `blood/net` | `crates/topo-net` | The file format, the tile reader and the router |
| `blood/net/write` | `crates/topo-net` | Writing the file, cutting edges at tile boundaries |
| `blood/net/make` | `crates/topo-netbuild` | Making a network of lines and DOC's tracks |
| | `crates/topo-netbuild` | Reading the lines from the GeoPackage and DOC's GeoJSON |
| `blood/net/web` | | The browser module, with its JavaScript |
| `blood/net/tool` | `topo net-info`, `topo route` | Looking into a file, and checks |

The website uses the Blood; Android and `topo`, which builds the network, use
the Rust.

```sh
cargo build --release
# The whole country: about 10 s and 18 MB.
./target/release/topo network --doc ../data/doc-national/out/2026-11-03/doc-tracks.geojson -o out/nz.tnk
./target/release/topo net-info out/nz.tnk
# "lat,lon" or NZTM "east,north". Sky Tower to the summit of Maungakiekie / One Tree Hill:
./target/release/topo route --net out/nz.tnk --from=-36.8485,174.7622 --to=-36.9000,174.7830 --geojson out/way.geojson
# Build, check and publish for the apps (see "Publishing").
tools/network.sh
```

## Sources

| Source | Used for | Licence |
|---|---|---|
| LINZ Topo50 `road_line`, `track_line`, `ferry_line` | Every edge's shape and kind | CC BY 4.0 |
| LINZ Topo50 `bridge_line`, `tunnel_line` | Telling a crossing on the ground from one line passing over another | CC BY 4.0 |
| DOC tracks (`doc-tracks.geojson`, see `../docs/doc-national.md`) | Names, categories and closures on the lines DOC runs along; shape only where LINZ has no line | CC BY 4.0 |

OpenStreetMap is not used. It would add urban footpaths and a real motorway
flag, but a network derived from it would have to be offered under the ODbL;
that is a decision for the owner, not a build flag.

## How the graph is made

1. **Junctions.** A line's end joins every other line it touches (LINZ's ends
   meet to the centimetre; half a metre is allowed). Two lines that cross
   without either ending there also join, unless a bridge or tunnel lies within
   15 m: nationally 10,232 such crossings join and 1,901 stay apart. That rule
   came from the data: of LINZ's un-noded road-on-road crossings, 6,474 have no
   bridge within 10 m and 103 do, so they are ordinary intersections drawn
   through, not overpasses.
2. **DOC.** Each DOC part is compared with the lines every 20 m. Where a LINZ
   line runs within 30 m in the same direction, that line is the track: its
   edges take DOC's name, category and closure when DOC covers half of them
   (12,530 km, 11,045 edges). DOC's closure applies to tracks, vehicle tracks included. A road DOC follows keeps its own name and stays
   open when DOC closes the track. Stretches DOC runs alone (1,368 km) become
   edges with DOC's shape, tied to the LINZ line at the points they leave and
   rejoin it; DOC's own ends join each other within 12 m, as in the app's DOC
   graph. That includes the short ones: where LINZ drew a track in two pieces
   and DOC's record runs through, DOC's stretch is the link (only along
   DOC's own direction: across it the two pieces are the legs of a zigzag).
   Only a short stretch that leaves a line and comes straight back to it is
   dropped, as DOC's line wandering.
3. **Motorways.** LINZ names a motorway's carriageways; their ramps are plain
   state highway in the data. A highway edge under 2 km is a ramp where it
   peels off a motorway that carries straight on: a junction of highway and
   motorway edges only, two motorway edges running through it in opposite
   directions, and the highway edge leaving within 75 degrees of one of them
   (224 edges). Where a motorway ends, its carriageways arrive from one side
   and nothing runs through, so the highway beyond stays walkable. A ramp this
   misses is harmless: it leads only onto a motorway.
4. **Gaps.** A foot track's dead end within 50 m of another line's dead end
   is joined to it by a straight edge of class `Off` (103 nationally): LINZ
   draws a track up to a hut and starts the next one on the far side, or stops
   at a river bank and carries on from the other. Two road ends near each
   other are left alone; they are two culs-de-sac.
5. **Edges.** Lines are cut at junctions, joined again through junctions where
   exactly two edges of the same kind meet, simplified to within 1 m and moved
   onto a 0.5 m lattice, the same step as the map pack.

## The file

`TOPONETW`, a header length, a header (lattice, the data's date, attribution lines,
tile index), then one zstd block per 16 km tile. Read the first 12 bytes for
the header's length, then the header, then tiles by byte range: from a file or
over HTTP.

A tile holds its junctions in Z-order, every edge touching one of them, and
each edge's shape as steps from its first junction. Edges are cut where they
leave a tile (`write/split.blood`), so each lies in one tile and has a junction there
(a stretch that only clips a tile's far corner gets one in the middle):
whatever is near a point is in the tiles around that point. An edge ending in
a neighbouring tile is in both, with the far junction's tile, index and
position, so a search can weigh a neighbouring tile before loading it and
never needs a tile it does not walk through. Lengths are not stored; they are
measured from the shape when a tile is decoded. A tile may have a million
junctions (`MAX_JUNCTIONS`); the densest has 7,720.

The build is repeatable. Nothing in the file comes from the clock or from
file times: the header carries the DOC snapshot's date, so the same data gives
the same bytes and the same file name.

Measured 2026-11-24 on the workstation (Ryzen 9 5900X), release 67 data:

| | |
|---|---|
| Network | 391,565 junctions and 457,946 edges before tiling (about 415,000 and 503,000 edge records in the file, with the cuts at tile boundaries); 276,000 km |
| File | 17.60 MB in 1,267 tiles; header 5.7 kB; largest tile (Auckland) 125 kB |
| Build | 10 s wall, 18 s CPU, from the GeoPackage |
| Decode | every tile in 0.29 s on one thread |
| Sky Tower to One Tree Hill | 9.18 km, 4 tiles and 356 kB read, 2,454 junctions settled, 9 ms |
| Mangaturuturu Hut to Mangaehuehu Hut | 13.3 km (9.7 km track, 3.5 km Ohakune Mountain Road), 2 tiles and 23 kB, 0.5 ms |

**Hut to hut.** Every DOC hut with its three nearest huts within 15 km in a
straight line: 1,618 pairs, median 5.8 km apart. The app's DOC graph joins 24%
of them. This network follows a line for 66%: 85% where both huts are within
150 m of a line, 64% where one is 0.5 to 2 km off (the last stretch comes back
as `Class::Off`), and none of the 326 pairs with a hut more than 2 km from any
line. Searches took 0.4 ms at the median and 36 ms at worst (the machine was
busy), reading 2 tiles at the median and 20 at worst.

Choices, by measurement (before edges were cut at tile boundaries): 8 km tiles
made the file 20.0 MB and the Auckland route 138 kB; 32 km tiles 17.0 MB and
661 kB. A 1 m lattice saves 13%;
simplifying to 2 m saves 16%; neither was taken, to keep the leg on the drawn
line. No phone or browser numbers yet.

## Routing

`Search` is A* over the tiles. It never does I/O: when it reaches a tile that
is not loaded it returns `Outcome::Need(tiles)`, the host loads them with
`Graph::insert` and calls `run` again.

- **Cost** is metres times a factor for the kind of line (`Profile::foot`):
  foot and cycle track 1, vehicle track 1.1, route and unmetalled road 1.15,
  metalled road 1.2, sealed road 1.3, state highway 2.5. Motorways and
  ferries are never used. A track therefore beats a road going the same way,
  and a road is still walked when it is the only link.
- **Closed** lines (DOC's closures, LINZ's `closed`, a road under
  construction) cost three times as much, so an open way up to three times as
  long is preferred; a closed line that is used keeps its `CLOSED` flag for
  the app to say so. DOC's closures are as of the snapshot's date.
- **Ends.** Each end may join the network at any of the eight nearest edges
  within 250 m, or failing that the single nearest within 2 km. The stretch
  between the point and the line costs five times a track and comes back as
  its own run (`Class::Off`), for the app to draw as a straight line. Trying
  several edges is what stops a leg starting on a stray fragment that happens
  to be nearest. If the search still ends with the straight line, it runs
  once more from every edge within 2 km of each end, since the nearest line
  may be a spur that joins nothing.
- **Straight.** The straight line between the two points costs eight times a
  track and is always a candidate: with following on, a track round the range
  is wanted rather than a line over it, until the track is eight times as
  far. If nothing along the network beats it the route says so
  (`followed: false`). The search never explores past that cost, nor past
  150,000 junctions.
- **Result.** Runs of one kind of line each, with name and flags (LINZ, DOC,
  DOC's category), in NZTM metres.

**Last digits decide.** Which of two ways as good as each other is taken hangs
on the order junctions leave the heap, and a cost is a sum of rounded numbers.
So `heap.blood` keeps the order of a standard binary heap, `hypot.blood` gives
the double nearest to the true length, and `msun.blood` has the sines and
logarithms of FreeBSD's msun: the same bits on every machine. The Rust takes
these functions from the system it is built for. In a browser that gave the
bits of the Blood; with glibc, 5,000 questions had the same ways for an answer,
and no point or length was off by more than about 0.1 mm.

## Checking and measuring

```sh
cd blood
PATH="$(sh ../../tooling/blood.sh):$PATH"
blood test net net.write net.make net.tool net.web
blood build net.tool.main --release -o out/net-tool
out/net-tool info ../out/nz.tnk
```

Without arguments `net-tool` lists what else it does: `tiles` prints a digest
of what each tile says, `rewrite` writes every tile again and compares,
`routes` answers a list of questions into a file, `time` and `decode` take the
time. Two builds of the router are the same if their `tiles` and `routes` are.

Measured 2026-12-29 on the same workstation, with other work running; the
instructions are those of the whole program, on the published network:

| | Blood | Rust |
|---|---|---|
| 400 routes of under 10 km | 1.05 G instructions, 0.08 s | 2.32 G, 0.19 s |
| 200 routes of 10 to 60 km | 3.28 G, 0.28 s | 7.35 G, 0.76 s |
| 150 routes of over 60 km | 26.1 G, 2.24 s | 60.4 G, 5.57 s |
| Every tile decoded three times | 3.35 G, 0.23 s | 8.59 G, 0.76 s |
| The same 150 in the browser module, under node | 39.5 G, 2.9 s | 163.8 G, 12.7 s |
| Its memory after them | 33 MB | 54 MB |
| The module, with Brotli 11 | 62 kB | 77 kB |

The browser module in Rust is no longer in the tree. `c307eef` is the last commit
that has it.

## Publishing

`tools/network.sh` builds the network, decodes every tile, checks that Sky
Tower to One Tree Hill still follows streets and tracks and no motorway, then
copies the file into the directory the dev server serves at `/topo/`
(`TOPO_PACKS`) as `nz-network-<YYYYMMDD>-<first 12 hex of its sha256>.tnk` and
replaces `network.json` (`{"schemaVersion":1,"url":"/topo/<file>","bytes":N,"sha256":"<hex>"}`)
by a rename. Unchanged bytes keep the name they were first published under.
The previous file is deleted after 24 hours, like a pack.

The Android app reads the pointer, the header and then tiles by range request
(`androidApp/.../topo/WalkNetwork.kt`), and keeps every tile it has read. A
phone that keeps an offline area, or is on a network that is not metered,
fetches the whole file once and checks it against the pointer's SHA-256, so
legs route anywhere without a signal.
`Session` (`blood/net/session.blood`, `crates/topo-net/src/session.rs`) is what
the app and the website drive: points in degrees, tiles in, bytes out.

## Known gaps

- Motorways are found by name. An expressway that bans walkers but is not
  called a motorway is treated as a highway (cost 2.5, not forbidden).
- LINZ does not map footpaths under 100 m in towns, steps, or most park
  paths, so city routes follow streets.
- Vehicle tracks are mostly farm and forestry tracks. LINZ records nothing
  about public access, and neither does the network yet.
- Unbridged stream crossings are not marked (the survey found 15,730 places
  where a LINZ foot track crosses a mapped watercourse, 971 near a mapped
  bridge).
- Tracks on the subantarctic islands (70 lines) are outside the two boxes
  the builder reads.
- No turn costs, no slope: cost is distance by kind of line.
