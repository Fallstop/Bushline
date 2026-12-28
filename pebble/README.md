# Bushline for Pebble

<img src="docs/pictures/face.png" width="150" alt="The watchface: large black figures on a topo map of Lake Harris"> <img src="docs/pictures/face-white.png" width="150" alt="The same in white: contours run on through the figures"> <img src="docs/pictures/map.png" width="150" alt="The app: the map around you"> <img src="docs/pictures/follow.png" width="150" alt="Following a way to a hut"> <img src="docs/pictures/hut.png" width="150" alt="A hut's card">

Two apps for the Pebble Round 2 (`gabbro`, 260 by 260, 64 colours), drawn from the same LINZ Topo50 data as Bushline on Android and the web:

- **[Bushline Topo](watchface/)**, a watchface: the time as large as the screen allows, on the topo map of where you are or on its contours alone. Three smaller looks add the date and a line of your choice.
- **[Bushline](app/)**, an app to walk with. Follow a DOC walk, a GPX file or the tracks to a hut, record a walk, find the next hut, read out a grid reference, and keep the map for when there is no signal.

The position comes from the phone, and so do new map tiles and DOC's alerts. What has been seen or kept stays on the watch. The app follows and records only while it is open.

When Bushline on Android records a walk, the app shows its distance and time, pauses it, carries on and ends it, and finds the way back along it. That walk goes on when the watch's app is closed. When Bushline follows a route, so does the watch. Another route can be followed on the watch meanwhile, and "Planned route" goes back.

The routes and walks of Bushline's Library are in the watch's list, and can be followed with no signal. A walk that the watch has recorded goes to that Library when it has ended, and so do the GPX files added on the watch app's settings page. A route or walk can also be opened on the watch from the phone.

## Build and run

You need the [Pebble SDK](https://developer.repebble.com/sdk/) 4.44 or later, Node 24, `uv`, and the website's packages, for esbuild comes from there: `pnpm install --frozen-lockfile` in `web/`.

```sh
node tools/build.mjs watchface            # or app
pebble install watchface/build/watchface.pbw --adb
```

`--adb` goes through the Pebble app on an Android phone that is plugged in, with USB debugging on. Over the network it is `--phone <the phone's address>`, with the developer connection on in the Pebble app.

The server's address is `BUSHLINE_WEB_DOMAIN` from the repository's `.env`, or an origin given as the last argument. The server needs:

| | | Made by |
| --- | --- | --- |
| `/topo/watch.json` and its files | The map (710 MB for the country, read a few kilobytes at a time), the base that a phone app keeps of it (24 MB), the heights and the walks | [`watch.sh`](../toporender/tools/watch.sh) |
| `/topo/network.json` and its file | The tracks, to find a way to a place | [`network.sh`](../toporender/tools/network.sh) |
| `/v1/live/doc-alerts.json` | DOC's alerts and closures | [the tile server](../docs/tile-api.md#live-data) |

The watchface uses only the first.

Without a watch, [`tools/emulator/emu.py`](tools/emulator/emu.py) drives the SDK's emulator: it sets the position, walks a line, presses, drags and takes screenshots. `app from FILE` puts Bushline's own app on its phone, which then answers from a pack of the map, and can lack tiles, fall silent or die. `app walks ROUTE` has it record a walk and follow a route, which can then be paused and ended there or from the watch. `app library DIR` gives it a Library of GPX files, `app "takes walks"` has it take over what the phone script has, and `app shows NAME` opens a route on the watch.

```sh
python3 tools/emulator/emu.py mine install app at -44.7265,168.1980,700 wait 3 shot map.png
```

After a change to how the watchface looks, `uv run tools/facepictures.py` takes the pictures for its settings page again. A new look needs a picture there before the build will pass.

## Test

```sh
test/run.sh                               # the watch's sums and storage, on this machine
node --test test/*.test.ts                # the phone script
../web/node_modules/.bin/tsc -p tsconfig.json
```

## Measure

```sh
python3 tools/bench/run.py --save before.json      # after a build of the watchface
python3 tools/bench/run.py --against before.json
```

It draws every look of the watchface on a fixed piece of the map, and prints how long that takes, the memory left and the stack used. The emulator counts instructions for it, so the figures repeat: the first drawing to 1 ms, and the others to about 4 %. With `--watch` it runs on a real watch.

## Where things are

| | |
| --- | --- |
| [docs/formats.md](docs/formats.md) | The files, and the messages between watch and phone |
| [docs/watch.md](docs/watch.md) | Memory, storage and the link |
| `common/c` | Shared by both apps: map, labels, tiles in memory and flash, messages, following, recording, sun and compass sums |
| `common/phone` | The phone script's parts: files read by range, position, ways over the tracks, GPX, alerts |
| `app`, `watchface` | The two apps, each with `src/c`, `phone` and its settings page in `config` |
| [`toporender/crates/topo-watch`](../toporender/crates/topo-watch) | Draws the country in the watch's colours at eight scales and packs it |
| `tooling/maps/watch_*.py` | Heights, huts, campsites and walks |

Maps and huts: LINZ and the Department of Conservation, CC BY 4.0. Roboto Condensed, Roboto Mono, Alfa Slab One and League Gothic: [SIL Open Font License](fonts/OFL.txt).
