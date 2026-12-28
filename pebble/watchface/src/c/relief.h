#pragma once
#include "marks.h"

// The shape of the ground around one place, from the phone, for contours that suit it
// (docs/formats.md, "RELIEF"). It is kept in flash as sent, and in memory as posts or lines.

void relief_open(void);  // from flash, unless it is in memory
void relief_close(void);
// Whether it has the ground of a view, with contours about `apart` pixels from each other.
bool relief_has(const MapView *view, int apart);
void relief_take(const uint8_t *body, int length);

// Marks the contours of a view that it has, also outside the disc. Every fifth is heavy.
void relief_lines(Marks *rows, const MapView *view);
