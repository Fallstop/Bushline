#pragma once
#include <stdbool.h>
#include <stdint.h>

// Keeps the map on the watch for use with no phone or signal: around here, or along the route.
void keep_push(void);
// What to say of it in the menu, or an empty text.
void keep_note(char *to, int room);
// Starts keeping the map along the route whenever one is followed.
void keep_open(void);

// For the screen of it.
#define KEEP_NAME 26
typedef struct {
  int km;             // around the place kept, or 0 for none
  const char *name;   // of that place
  bool done;          // all there is room for is here
  int place, route;   // until then, how much of each is, in hundredths
  const char *waits;  // for what, or NULL
  int8_t lacks;       // the widest zoom of the place that is not all here, or NO_LEVEL
  uint32_t close;     // once done, metres of the route that are kept close up, or COVER_ALL
} KeepState;

KeepState keep_state(void);
void keep_around(int32_t e, int32_t n, int km);
void keep_forget(void);
// Someone is looking: try again now.
void keep_hurry(void);
