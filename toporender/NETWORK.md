# The walking network

Every road and track in the country as one routable graph, so a leg in the
app can follow the lines the Topo map draws instead of only DOC's. Built from
the same LINZ rows as the map, so a routed leg lies on the printed line.

`crates/topo-net` is the file format, the tile reader and the router: pure
Rust, no I/O, the same code for Android and the browser. `crates/topo-netbuild`
turns source data into a network. `topo network`, `net-info` and `route` drive
them.

```sh
cargo build --release
# The whole country: about 8 s and 18 MB.
./target/release/topo network --doc ../data/doc-national/out/2026-11-03/doc-tracks.geojson -o out/nz.tnk
./target/release/topo net-info out/nz.tnk
# "lat,lon" or NZTM "east,north". Sky Tower to the summit of Maungakiekie / One Tree Hill:
./target/release/topo route --net out/nz.tnk --from=-36.8485,174.7622 --to=-36.9000,174.7830 --geojson out/way.geojson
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
   15 m: nationally 10,171 such crossings join and 1,899 stay apart. That rule
   came from the data: of LINZ's un-noded road-on-road crossings, 6,474 have no
   bridge within 10 m and 103 do, so they are ordinary intersections drawn
   through, not overpasses.
2. **DOC.** Each DOC part is compared with the lines every 20 m. Where a LINZ
   line runs within 30 m in the same direction, that line is the track: its
   edges take DOC's name, category and closure when DOC covers half of them
   (12,530 km, 10,365 edges). A road DOC follows keeps its own name and stays
   open when DOC closes the track. Stretches DOC runs alone (1,347 km) become
   edges with DOC's shape, tied to the LINZ line at the points they leave and
   rejoin it; DOC's own ends join each other within 12 m, as in the app's DOC
   graph.
3. **Motorways.** LINZ names a motorway's carriageways; their ramps are plain
   state highway in the data. A highway edge under 2 km that leaves a fork made
   only of highway and motorway edges, one of them motorway, is a ramp (373
   edges). Where a motorway simply ends, only two edges meet and the highway
   stays walkable.
4. **Edges.** Lines are cut at junctions, joined again through junctions where
   exactly two edges of the same kind meet, simplified to within 1 m and moved
   onto a 0.5 m lattice, the same step as the map pack.

## The file

`TOPONETW`, a header length, a header (lattice, build time, attribution lines,
tile index), then one zstd block per 16 km tile. Read the first 12 bytes for
the header's length, then the header, then tiles by byte range: from a file or
over HTTP.

A tile holds its junctions in Z-order, every edge touching one of them, and
each edge's shape as steps from its first junction. An edge between two tiles
is in both, with the far junction's tile, index and position, so a search can
weigh a neighbouring tile before loading it and never needs a tile it does not
walk through. Lengths are not stored; they are measured from the shape when a
tile is decoded.

Measured 2026-11-24 on the workstation (Ryzen 9 5900X), release 67 data:

| | |
|---|---|
| Network | 390,869 junctions, 456,309 edges, 5.84 million shape points; 276,000 km |
| File | 18.11 MB in 1,257 tiles; header 5.7 kB; largest tile (Auckland) 125 kB |
| Build | 8.2 s wall, 16.6 s CPU, from the GeoPackage |
| Decode | every tile in 0.28 s on one thread |
| Sky Tower to One Tree Hill | 9.40 km, 3 tiles and 343 kB read, 2,381 junctions settled, 8 ms |
| Mangaturuturu Hut to Mangaehuehu Hut | 13.3 km (9.7 km track, 3.5 km Ohakune Mountain Road), 1 tile and 17 kB, 0.2 ms |

Choices, by measurement: 8 km tiles make the file 20.0 MB and the Auckland
route 138 kB; 32 km tiles 17.0 MB and 661 kB. A 1 m lattice saves 13%;
simplifying to 2 m saves 16%; neither was taken, to keep the leg on the drawn
line. No phone or browser numbers yet.

## Routing

`Search` is A* over the tiles. It never does I/O: when it reaches a tile that
is not loaded it returns `Outcome::Need(tiles)`, the host loads them with
`Graph::insert` and calls `run` again.

- **Cost** is metres times a factor for the kind of line (`Profile::foot`):
  foot and cycle track 1, vehicle track 1.1, route and unmetalled road 1.15,
  metalled road 1.2, sealed road 1.3, state highway 2.5. Motorways, ferries
  and closed edges are never used. A track therefore beats a road going the
  same way, and a road is still walked when it is the only link.
- **Ends.** Each end may join the network at any of the eight nearest edges
  within 250 m, or failing that the single nearest within 2 km. The stretch
  between the point and the line costs five times a track and comes back as
  its own run (`Class::Off`), for the app to draw dotted. Trying several edges
  is what stops a leg starting on a stray fragment that happens to be nearest.
- **Straight.** The straight line, at the same five-times cost, is always a
  candidate. If nothing along the network beats it the route says so
  (`followed: false`), and the search never explores further than that cost.
- **Result.** Runs of one kind of line each, with name and flags (LINZ, DOC,
  DOC's category), in NZTM metres.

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
