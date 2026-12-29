# Offline tiles, idle and recovery

Section started 2026-11-03 from W3's finding: on a device that had stored a release and the national DOC dataset, `OfflineMapSmokeTest` failed with "map never became idle", offline and online alike.

## How MapLibre 13.7.1 handles a failed tile

- `TileRuntime` forces `MapLibre.setConnected(true)` so that native requests reach the OkHttp interceptor, which serves installed areas (see [tile-client.md](tile-client.md)).
- On an offline miss, the interceptor used to throw a plain `IOException`.
- In the 13.7.1 AAR, `HttpRequestImpl$OkHttpCallback.getFailureType` classifies failures as follows:
  - `NoRouteToHostException`, `UnknownHostException`, `SocketException`, `ProtocolException` and `SSLException` are connection errors (0).
  - `InterruptedIOException` is temporary (1).
  - Any other exception is permanent (2), and the log says "Request failed due to a permanent error".

## Measured behaviour before the fix

Emulator `Bushline_Release`, Android 16, debug build against `2026.11-nz7`/`nz8`. Interceptor calls were counted with temporary log probes. Each run used a place the device had not viewed before, so MapLibre's ambient cache held none of its tiles.

| Offline miss answered as | Calls while offline | Map idle offline | After reconnecting (60 s) | Relaunched online |
| --- | --- | --- | --- | --- |
| `IOException` (permanent, as shipped) | 37 in the first minute, then none | never | no request, tiles stay blank | — |
| `UnknownHostException` (connection) | 39, then none | never | no request, tiles stay blank | — |
| 404 | 28, then none | yes | no request | 16 fetched, so nothing is cached across processes |
| 204 | 23, then none | yes | no request | 16 fetched |

- **Battery.** No variant retries. A failed tile is requested once when it comes into view and never again. At rest offline for 10 minutes (shipped code, Fiordland z10), there were 42 calls in the first minute and none in the next nine. The connection-error variant did not back off and retry either, contrary to what `OnlineFileRequest` suggests, so a different error type would not have caused a retry storm.
- **Recovery.** None. Tiles that failed offline stayed blank after the network returned until they left the tile cache, for example after zooming well away and back.
- **Idle.** A tile whose request failed never counts as loaded. The map never sends `onDidFinishRenderingMap(fully)` or `onDidBecomeIdle` while one is in view. In the app this affects:
  - the reveal of the map cover (MapHost falls back after 1.5 s);
  - layer previews (`MapSnapshotter` waits for a fully loaded map);
  - any future code that waits for idle.

  Saving the camera is not affected: it uses `onCameraIdle`, which is a different event.
- **Why the smoke test failed with a release stored.** The test called `MapLibre.setConnected(false)`. That stops native dispatch altogether (`TileHttpHookTest` proves it), so every tile stays pending and the map cannot idle. With no release there were no tile sources, so it passed on a fresh device.
- **Wasted requests.** Each launch in Topo also requested satellite tiles. Layer visibility was applied only after the style loaded, and MapLibre had already asked for every visible layer's tiles. In one online launch at Tongariro, 11 of 22 tile requests were for the hidden satellite basemap.

## Fix

1. **Offline misses are empty tiles.**
   - Offline, the interceptor first asks OkHttp's `live-tiles` cache with `FORCE_CACHE`, which never touches the network. Tiles seen online still draw, whichever reload generation MapLibre asks for.
   - A tile that is not cached, or a user's own layer, gets a 404 marked `Cache-Control: no-store` with an empty body (`TileInterceptor.OFFLINE_MISS`). MapLibre loads it as "no data here", the map goes idle, and nothing is retried.
   - OSM is the exception. Its sea is the style's background, so an empty tile looked like open water. A missing `osm` tile is a 200 with one square over all of it in the source layer `missing` (`TileInterceptor.MISSING`), which the layer `vec-missing` draws as the paper colour Topo uses for its gaps. While a tile loads there is no such square, and online the map draws as before. The answer says `no-store, must-revalidate`: MapLibre keeps every 200 in its ambient cache, and `must-revalidate` makes it ask the interceptor again for that tile the next time it is wanted. `max-age=0` would not do, as MapLibre then asks again and again while the tile is in view.
   - When the map goes idle after a miss, `MapCamera.osmDetail` looks for that paper in view and `MapStatusSlip` says "No OSM detail here" (the middle of the map is paper) or "Some OSM missing", with "Wider map" offline and "Try again" online. With nothing missed, nothing is looked up.
   - A fetch that fails while the network is up (a server that does not answer, a captive portal, or a body cut off midway) gets the same answer, so the map still goes idle. The interceptor reads tile bodies itself so that a body failure is caught too, and it reads the network state once per request.
2. **Reload when the network returns.**
   - The interceptor reports each empty tile, and says whether the network was down.
   - `TileRuntime` watches the default network and bumps `TileRuntime.reloads` only when that network *returns*: it becomes validated after not being so, or a different network, for example mobile data after Wi-Fi, takes over validated. Waiting for validation keeps a captive portal from spending the reload. Reloading only on a return means a failure while the network is up waits for the next real return instead of reloading in a loop.
   - A miss that saw the network down just after it came back reloads at once, because no further return would come for it.
   - "Try again" on the map asks for the missed tiles again as well, if there is a network.
   - On a reload, `MapHost` rebuilds the style with a reload generation, which adds a URL fragment (`…/{y}#1`) to each release source's tiles. Re-setting an identical style did not work: MapLibre kept the sources' loaded, empty tiles and requested nothing (measured).
   - The interceptor strips the fragment before OkHttp, whose cache key would otherwise include it. So the route check and the HTTP cache see the same request, and tiles that loaded before come back from the cache.
   - MapLibre's own ambient cache stores each generation's URLs separately. That costs cache space after each reload, but the HTTP cache above still serves those tiles offline.
3. **Visibility at build time.** `AlidadeStyle.build` takes the shown basemap and overlays and writes each layer's visibility into the JSON. Hidden basemaps no longer fetch at launch.
4. **Test.** `OfflineMapSmokeTest` sets `TileRuntime.offlineForTest`, a test-only switch that makes the tile client behave offline, instead of disconnecting MapLibre. It passes on a fresh device and on one with a stored `nz8` release and national DOC. It checks the no-release notice only in a build without an origin, because the release metadata refresh does not go through the tile client.

### Measured after the fix

- Offline at an unseen place (z10), at rest for 10 minutes: 8 calls in the first minute and none after. Idle fired. The hidden satellite basemap made no requests, against 37–42 calls before.
- Online → offline → online: offline, the view held cached parent tiles and went idle. About 1 s after the network returned, the style reloaded, the 12 missed tiles were fetched, and the map was fully rendered 2.4 s after the reload.
- `OfflineMapSmokeTest`: passed twice on a device with the `nz8` release and DOC dataset stored, once with a stored release under Gradle, and once fresh. The wider instrumented set passed 29/29.

## Elevation (W8) after the merge

- **Reload fragment.** It reaches the `elevation` raster-dem source and the `dem` and `dem-overview` sources split from it, because `ReliefStyle.split` copies the cell source's tiles (`ReliefTest.aReloadGenerationReachesBothDemSources`).
- **Profile sampling.** It reads tiles through `TileRuntime.http`, the same client. The interceptor strips the fragment before OkHttp, and profiles never send one, so their cache keys are unchanged.
- **Offline gaps.** `DemTileStore` treats the empty 404 as "unavailable", exactly as it treated the old exception, so profile gaps offline are unchanged.
- **Reloads.** A profile sampled offline also counts as a miss, so it can cause one reload when the network returns.
- **Cache size.** W8 saw only 696 KB in the HTTP cache after several online profiles. Neither the interceptor nor the response headers prevent caching:
  - Tiles are served `Cache-Control: public, max-age=31536000, immutable, no-transform` with a strong ETag. Only the gzip MVT tiles add `Vary: accept-encoding`, and the interceptor always sends that header the same way.
  - `liveRasterTilesAreStoredOnceAndAnsweredFromTheCache` shows a raster tile written once, then answered from the cache under three reload generations.
  - Likely causes, not measured:
    - MapLibre answers tiles it has seen from its own ambient cache without calling OkHttp, so OkHttp only stores first fetches.
    - `DemTileStore` keeps decoded DEM tiles in memory, so a profile refetches nothing it already has.
    - Empty (204) DEM tiles are only a few hundred bytes each.
  - To confirm, measure the `live-tiles` directory after profiles over ground the device has never shown.

## Main-thread disk access (W4's StrictMode findings)

- `MapView(context)` builds its options with `MapLibreMapOptions.createFromAttributes`. That reads resources, drawables and `filesDir` on the main thread: 6 StrictMode violations per launch. MapHost now passes explicit options; the compass, logo and attribution were already off. Measured over three launches each:

  | MapView options | Violations | Construction |
  | --- | --- | --- |
  | Default | 6 | 5.0–10.0 ms |
  | Explicit | 0 | 3.1–4.5 ms |

  W4's 865 ms was measured on a busier emulator.
- `LayerFiles.dir` no longer creates the directory; `ImagePin` does, on IO.
- Pinned images are read and decoded on `Dispatchers.IO`, and only those not yet in the style. They used to be decoded on the main thread at every `userLayers` change, opacity drags included.
- Deleting a removed image file runs on IO.
- After this, a launch, a pan and opening Layers show only the `libmaplibre.so` load, which W4 keeps.

## Tile memory settings worth trying (not changed here)

W4 measured 388–512 MB PSS on the Pixel 9 Pro. These MapLibre 13.7.1 settings bear on it and are cheap to try in the memory task:
- `MapLibreMap.setPrefetchZoomDelta` (default 4): parent tiles fetched and kept ahead of the view.
- `MapLibreMap.setTileCacheEnabled`.
- `Source.setMaxOverscaleFactorForParentTiles`.
- `OfflineManager.setMaximumAmbientCacheSize`: disk only.

Each should be measured on the phone before it is changed.

## Open

- Tiles that failed while the network was up stay missing until the network next returns, "Try again" is tapped, or a pan or zoom requests them again. MapLibre would not have retried them either.
- Every reconnect after a miss reloads the whole style. The map keeps its camera, but tiles redraw from the caches.
