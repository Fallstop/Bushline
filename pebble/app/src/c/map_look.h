#pragma once
#include "common/map.h"

// What lies on the map: the route, the walk so far, marks, and the walker.

typedef struct {
  MapView view;
  int32_t focus_e, focus_n;
  int focus_y;           // where on the screen the focus is
  bool away;             // the focus is not the walker
  int32_t ahead;         // metres along the route that is being looked at, or -1
  bool hints;            // show what the buttons do
  bool holds;            // and what holding them does
  uint8_t way;           // of the hints: up and down go 0 up and down, 1 sideways, or 2 zoom
  bool looking;          // of the hints: the buttons move the map
  bool panel;            // the map ends above a panel
  const char *pin;       // the name of a place being shown, or NULL
  int32_t pin_e, pin_n;
} Look;

// Pixels to a tick of a ruler of the ground. Each fifth is a long one, and those are
// 250 m apart at level 0, and twice as far at each more.
#define LOOK_TICK(i) ((i) * 25 / 2)

void look_draw(const Ink *ink, const Look *look);
// What the buttons do, beside them, while `hints` is set.
void look_hints(const Ink *ink, const Look *look);
