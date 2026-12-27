#pragma once
#include <stdbool.h>
#include <stdint.h>

// A map tile: 128 by 128 pixels, each one of 16 classes (see topo-watch's class.rs).
#define TILE_BITS 7
#define TILE_SIZE (1 << TILE_BITS)
#define TILE_CONTEXTS (384 * 4 + 256)

enum {
  CLASS_PAPER, CLASS_PAPER_SHADE, CLASS_FOREST, CLASS_FOREST_SHADE, CLASS_SCRUB, CLASS_SCRUB_SHADE, CLASS_WATER, CLASS_STREAM,
  CLASS_CONTOUR, CLASS_INDEX, CLASS_ROAD, CLASS_TRACK, CLASS_INK, CLASS_ROCK, CLASS_ICE, CLASS_URBAN,
};

// Takes one row of TILE_SIZE classes, and says whether to go on.
typedef bool (*TileRow)(void *context, int y, const uint8_t *row);

// Decodes what topo-watch's codec.rs encodes. `priors` is its priors.bin, which may
// be in the last bytes of g_scratch.
void tile_decode(const uint8_t *priors, const uint8_t *data, int length, TileRow row, void *context);
