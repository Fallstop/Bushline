# AV1 decode spike (`nz.bushline.av1bench`)

A standalone app that measures how raster AVIF tiles decode on a phone: the platform path, and app-owned long-lived MediaCodec sessions. Findings are in [docs/av1-hardware-decoding.md](../../docs/av1-hardware-decoding.md). It is not part of the Bushline build and never touches `nz.bushline.app`.

## Run

```sh
export JAVA_HOME=$HOME/.local/share/bushline/jdk21 ANDROID_HOME=$HOME/Android/Sdk ANDROID_SERIAL=<serial>
python3 -I tools/fetch_tiles.py                  # ~260 tiles into ~/.cache/bushline-av1/tiles (not in git)
./gradlew assembleRelease && adb install -r app/build/outputs/apk/release/app-release.apk
HW=c2.google.av1.decoder; SW=c2.android.av1-dav1d.decoder   # use ${SW}, not $SW:, in zsh
tools/run.sh caps --es mode caps                 # decoder capabilities (JSON in the results dir)
tools/run.sh platform --es mode decode --es route platform --es passes 1
tools/run.sh hw --es mode decode --es route "session:${HW}+${SW}" --es passes 3 [--es threads 4]
python3 -I tools/energy.py e-hw 90 --es mode decode --es route "session:${HW}+${SW}" --es passes 4
tools/run.sh dump --es mode dump --es groups aerial-18,topo50-11 --es routes "platform,session:${HW}+${SW}"
python3 -I tools/compare.py ~/.cache/bushline-av1/tiles <pulled dump dir>   # needs numpy and Pillow
```

Routes: `platform`, `session:<colour codec>+<alpha codec>[:rgba]` (long-lived), `pertile:...` (a new codec per tile, as CrabbyAvif does), and `bmp` (BitmapFactory on ready BMPs).

Map flight (not yet measured): `adb reverse tcp:8088 tcp:8088`, then `AV1_ACTIVITY=MapBenchActivity AV1_SUMMARY=mapsummary.py tools/run.sh map-hw --es route "session:${HW}+${SW}" --es layer aerial --es release <id>`. The first run fills the tile cache from the server; later runs read only that cache.

`tools/energy.py` needs Perfetto's `trace_processor_shell` in `~/.cache/bushline-av1/perfetto-dl/`; `--reanalyse <label>` recomputes a stored run against before, after and mean idle baselines.

Converter check on the host: `c++ -O2 -std=c++17 -fsanitize=address -I app/src/main/cpp tools/yuv_test.cpp -o /tmp/yuv_test && /tmp/yuv_test`.

Map flights take `--es sessions N` (decoder routes, default 1) and `--es shareAlpha true` (alpha on the colour session), and skip requests MapLibre has cancelled. For energy: `AV1_ACTIVITY=MapBenchActivity python3 -I tools/energy.py map-sw 120 --es route ... --es layer aerial --es release <id>`. Per step, `afterAnimationMs` is the wait for tiles after the fixed 1.5 s animation; frame gaps count only while the camera moves.
