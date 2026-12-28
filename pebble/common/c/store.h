#pragma once
#include <stdbool.h>
#include <stdint.h>

// Tiles as the phone sent them: a few in memory, more in flash (docs/watch.md).

typedef uint32_t TileKey;

// `level` is an index, 0 for 4 m a pixel to 4 for 64 m.
static inline TileKey tile_key(int level, int x, int y) {
  return (uint32_t)level << 26 | (uint32_t)x << 13 | (uint32_t)y;
}
static inline int tile_level(TileKey k) { return k >> 26 & 7; }
static inline int tile_x(TileKey k) { return k >> 13 & 0x1fff; }
static inline int tile_y(TileKey k) { return k & 0x1fff; }

// Room for `slots` tiles in flash, of STORE_EACH bytes on average, and `bytes` of them in memory.
#define STORE_EACH 640
void store_open(int slots, int bytes);
// If the tiles are of another edition of the map, each stays only until its new one is here. An edition of 0 is not known.
// Whether they are. The server's map and what the phone app draws each have their own, for a change of who answers is
// no change of the map.
bool store_edition(uint32_t edition, bool app);
// Gives back the memory that tiles take.
void store_spare(void);
// Writes what is waiting. Slow after many new tiles.
void store_close(void);

// A tile's bytes, good until the next call here, or NULL if it is not held.
// Open sea is held with a length of 0.
const uint8_t *store_get(TileKey key, int *length);
// Only its labels, which stay in memory long after the rest is let go.
const uint8_t *store_labels(TileKey key, int *length);
bool store_has(TileKey key);
// And of this edition of the map.
bool store_fresh(TileKey key);
bool store_kept(TileKey key);
// `keep` holds it in flash until store_keep says otherwise. False if there is no room for that; one of an older
// edition then stays, and passes for this one.
bool store_put(TileKey key, const uint8_t *data, int length, bool keep);
// Holds these, the first ones first, and no others. How many of them are here.
int store_keep(const TileKey *keys, int count);
// How many bytes can be kept, and how many more now: 0 when it is as good as full.
int store_keeps(void);
int store_room(void);

// Writes one waiting tile to flash, and says whether more are waiting. A write
// can stop the watch for tens of milliseconds, so call it when nothing moves.
bool store_settle(void);
