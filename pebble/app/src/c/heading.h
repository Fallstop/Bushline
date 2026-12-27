#pragma once
#include <stdbool.h>
#include <stdint.h>

// Which way the watch points. The compass takes power, so it runs only while a
// screen shows it.

typedef enum {
  HEADING_NONE,   // not known: no compass, or not a word from it yet
  HEADING_ROUGH,  // the compass needs a wave of the wrist
  HEADING_GOOD,
} HeadingState;

// `change` is called when it has turned by `step` or more, a trig angle. NULL for no more of it.
void heading_watch(void (*change)(void), int32_t step);
HeadingState heading_state(void);
// Clockwise from grid north.
int32_t heading(void);
// What was added to the magnetic heading.
int32_t heading_declination(void);
