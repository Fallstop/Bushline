# DOC's data on the web as zstd

Part of the record of [how fast the site loads](web-performance.md), with its terms and its ways of measuring.

2026-12-29. DOC's data and the place names, eight files of GeoJSON, come as zstd where the tile server has them so
([tile-api.md](tile-api.md)). They are 3.89 MB instead of 5.97 as gzip, and a first visit downloads 5.27 MB instead of
7.31. Measured as [there](web-performance.md#loading-measured-again), builds in turns, load average 1 to 9. "Ready" is when the data
worker can use the file. Medians, ms, and the median of the paired differences with its 95% interval.

| View, window, link (pairs) | Tracks ready | Place names ready | Guide ready |
| --- | ---: | ---: | ---: |
| Country, phone, 4G (8) | 3,157 / 2,635 | 6,718 / 5,528 | 8,421 / 6,272 |
| | -522 [-528, -503] | -1,190 [-1,204, -1,169] | -2,146 [-2,162, -2,142] |
| Country, desktop, 4G (8) | 3,249 / 2,725 | 6,808 / 5,631 | 8,512 / 6,352 |
| | -532 [-563, -494] | -1,183 [-1,239, -1,155] | -2,159 [-2,212, -2,126] |
| Topo50, phone, 4G (8) | 4,281 / 3,759 | 8,601 / 7,189 | 10,485 / 8,323 |
| | -517 [-529, -511] | -1,404 [-1,426, -1,391] | -2,166 [-2,181, -2,146] |
| Country, desktop, no limit (12) | 224 / 220 | 465 / 419 | 466 / 415 |
| | -9 [-10, -3] | -45 [-54, -38] | -50 [-55, -38] |
| Country, phone, no limit (26) | 468 / 468 | 802 / 753 | 802 / 756 |
| | 2 [-3, 6] | -47 [-55, -40] | -47 [-56, -40] |

The map itself comes as before. On the phone's profile its picture of the country differs by 0 ms [-7, 14] on 4G and 2
[-6, 7] without a limit, the first paint by -6 [-12, 0] and 2 [-4, 6], and Topo50's picture without a limit by 10
[-3, 17] (24 pairs). Asking a tile server that has no zstd files costs DOC's data 0.1 s on 4G.

A page cannot count on the browser to unpack zstd (Chrome 159 has gzip alone for that), so the site brings a decoder:
Blood's, in a WebAssembly module of its own, fetched with the first file. The eight real files in Chrome, medians of six
rounds: milliseconds to unpack them all, and the most memory the page's process took for it in the worker.

| | Data worker | A page's thread slowed four times | Memory, MB | To download |
| --- | ---: | ---: | ---: | ---: |
| Browser's gzip | 87 | 335 | 84 | |
| Blood's zstd | 38 | 158 | 51 | 28 kB |
| fzstd, in JavaScript | 514 | 2,020 | 94 | 4 kB |

On a slow phone fzstd would have spent on the tracks the half second that the smaller file saves on 4G. The map's module
has the same decoder, but is 211 kB, and on a first visit it comes after DOC's data. Fetching the decoder with the
descriptor of the files, before them, changed nothing (13 pairs on 4G, 26 without a limit).

The files take turns in one instance of the decoder, which goes after five seconds without one. With an instance for
each file the page's process held 25 MB more at its most on the phone's profile, 283 MB, where it held 258 with gzip and
now holds 253. After 45 seconds it is at 132 to 135 in every case (medians of four rounds).

A gzip that a visitor already has, in the browser's cache or in an offline map, is used and not fetched again as zstd.

Measured again on 2026-12-30 with the server, the site and the packed files put together, against the main before them, load
average 0 to 8. On 4G, six pairs each, the tracks were ready 508 ms sooner on the phone's profile and 544 on the desktop, place
names 1,173 and 1,224, the guide 2,130 and 2,204. A first visit came to 5,266,211 bytes instead of 7,310,176 on the phone's
profile, 3,892,611 of them the eight files, which were 5,965,948. The phone's picture of the country came 3 ms [-1, 4]
later on 4G, of 1,360, over 48 pairs that ended with it, and 4 [-2, 9] of 564 over 40 without a limit; the site's scripts
are 1.1 kB longer. After 45 seconds the page's process held 133 MB there and 154 on the desktop,
136 and 156 before (four rounds).
