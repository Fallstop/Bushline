#pragma once
#include "../common/c/map.h"
#include "../common/c/tile.h"
#include "check.h"
#include "pebble.h"

// A country made of one real block of the map, over and over, at every level: golden/block.bin is of
// hills, and golden/city.bin of a city at the sea.

#define PRIORS "../../toporender/crates/topo-watch/src/priors.bin"

static uint8_t s_block[16384];
static uint8_t s_ground[512][512];  // its classes

static const uint8_t *ground_tile(TileKey key, int *length) {
  int i = (tile_y(key) & 3) * 4 + (tile_x(key) & 3), at = 32;
  for (int t = 0; t < i; t++) at += s_block[t * 2] | s_block[t * 2 + 1] << 8;
  *length = s_block[i * 2] | s_block[i * 2 + 1] << 8;
  return s_block + at;
}

typedef struct { int x, y; } Corner;
static bool ground_row(void *context, int y, const uint8_t *row) {
  Corner *c = context;
  memcpy(&s_ground[c->y + y][c->x], row, TILE_SIZE);
  return true;
}

static void ground_load(const char *file) {
  static uint8_t priors[TILE_CONTEXTS];
  FILE *f = fopen(file, "rb");
  if (!f || fread(s_block, 1, sizeof s_block, f) < 1000) abort();
  fclose(f);
  g_resources[0] = PRIORS;
  resource_load(0, priors, sizeof priors);
  for (int i = 0; i < 16; i++) {
    int length;
    const uint8_t *data = ground_tile(tile_key(1, i % 4, i / 4), &length);
    Corner c = { i % 4 * TILE_SIZE, i / 4 * TILE_SIZE };
    if (length < 2) for (int y = 0; y < TILE_SIZE; y++) memset(&s_ground[c.y + y][c.x], CLASS_WATER, TILE_SIZE);
    else tile_decode(priors, data + 2, data[0] | data[1] << 8, ground_row, &c);
  }
}

static void ground_bring(const MapView *view) {
  TileKey keys[MAP_TILES];
  int missing = map_missing(view, keys);
  for (int i = 0; i < missing; i++) {
    int length;
    const uint8_t *data = ground_tile(keys[i], &length);
    store_put(keys[i], data, length, false);
  }
}

// In the middle of the country.
static MapView ground_view(int level) {
  return (MapView) { .level = level, .x = 300 * 512 >> level, .y = 760 * 512 >> level, .top = 0, .bottom = SCREEN };
}
