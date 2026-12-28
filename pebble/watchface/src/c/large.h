#pragma once
#include "common/ink.h"
#include "common/map.h"

// The time as large as the screen allows, on the bare map or on contours that run on through the figures.
typedef struct {
  bool stacked;  // the hours over the minutes, or all in one line
  bool white;    // contours and water only
} Large;

// Pixels between contours that suit the figures.
int large_apart(const Large *large);
void large_draw(const Ink *ink, const MapView *view, const Large *large, const char *clock);
