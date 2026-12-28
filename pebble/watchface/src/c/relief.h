#pragma once
#include "common/ink.h"
#include "common/map.h"

// The shape of the ground around one place, from the phone, for contours that suit it
// (docs/formats.md, "RELIEF"). It is kept in flash, and in memory as it was sent.

void relief_open(void);
void relief_close(void);
// Whether it has the ground of a view, with contours about `apart` pixels from each other.
bool relief_has(const MapView *view, int apart);
void relief_take(const uint8_t *body, int length);

// Sets `line` in each pixel of the whole screen that a contour goes through, and `heavy` too for every fifth one.
void relief_lines(const Ink *ink, const MapView *view, uint8_t line, uint8_t heavy);
