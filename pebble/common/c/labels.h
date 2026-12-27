#pragma once
#include "map.h"

// Names and symbols, read from the tiles in view.

typedef enum {
  LABEL_HUT, LABEL_CAMPSITE, LABEL_PEAK, LABEL_SADDLE, LABEL_SPOT, LABEL_LAKE, LABEL_STREAM, LABEL_TOWN, LABEL_GROUND, LABEL_WATERFALL, LABEL_SHELTER,
} LabelKind;

#define LABEL_ROOM 61

typedef struct {
  int32_t x, y;    // pixel of the level
  uint32_t id;     // place id, or 0
  int16_t height;  // metres, or NO_HEIGHT
  uint8_t kind, size;
  char name[LABEL_ROOM];
} Label;

// Calls `take` for every label in view, tile by tile, until it returns false.
typedef bool (*LabelTake)(void *context, const Label *label);
void labels_each(const MapView *view, LabelTake take, void *context);

// What a name keeps off where there is another place for it.
#define LABELS_YIELD GColorIndigo

// `plain` for the ground and water, `strong` for places and symbols. Nothing is written over the `count` places in `keep`,
// but a symbol may be under the first of them, the walker.
void labels_draw(const Ink *ink, const MapView *view, const Glyphs *plain, const Glyphs *strong, const GRect *keep, int count);

// The place with a card that is nearest to a point of the screen, within a fingertip.
bool labels_at(const MapView *view, int x, int y, Label *found);

// The nearest place of these kinds (1 << LABEL_HUT | ...) that the store knows of, and
// how many metres away it is, or LABELS_NONE. `found` has its position in x and y.
#define LABELS_NONE UINT32_MAX
uint32_t labels_near(int32_t e, int32_t n, uint32_t kinds, Label *found);
