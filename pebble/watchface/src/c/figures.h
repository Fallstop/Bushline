#pragma once
#include "common/ink.h"

// The large figures of the time, made by tools/figures.py: each pixel says where it lies about a figure.
typedef enum {
  ZONE_FAR,
  ZONE_NEAR,       // up to 4 pixels from a figure
  ZONE_RIM,        // beside one
  ZONE_CLEAR,      // in a hole, or up to 3 pixels from the colon
  ZONE_CLEAR_RIM,
  ZONE_EDGE,       // of a figure, up to 4 pixels from its edge
  ZONE_CORE,
  ZONE_DOT,        // of the colon
} Zone;
#define ZONE_FIGURE ZONE_EDGE  // and all after it are figures

// A piece of a row of one figure. `hole` is 1 from where a figure's
// second hole starts, and -1 for the colon, which has none.
typedef void (*FigureTake)(void *context, int x, int y, int count, Zone zone, int hole);

#define FIGURE_BYTES 1536  // at the start of scratch, leaving the rest for holes

// Goes over the figures of `text`, "0" to "9" and ":", as one line in the middle of the screen, `y` its middle.
// With `lower` there is a second line as far below the middle. `done` is called after each figure.
void figures_each(uint32_t resource, const char *text, int y, const char *lower, FigureTake take, void (*done)(void *context), void *context);
