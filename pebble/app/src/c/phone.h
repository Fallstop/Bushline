#pragma once
#include "app.h"

// The walk that Bushline records on the phone, as the watch shows and steers it, and the route that it
// follows. The phone has the line of it: here are only its figures.

void phone_open(void);
// TELL_PHONE. Whether it is an answer, if anything was asked.
bool phone_told(const uint8_t *body, int length);
void phone_gone(void);                             // the app is not there: what it told may have changed since
void phone_minute(void);
void phone_do(uint8_t what);  // PHONE_: to its walk. What comes of it is told on the map

// The walk that the wrist shows: the watch's own, or else the phone's.
typedef struct {
  uint8_t by;       // BY_APP if it is the phone's
  bool paused;
  uint32_t started, metres;
  uint32_t old;     // when that was so, if the app has gone since, or 0
} WalkShown;
// NULL without one. What it points to stays, and is new at each call.
const WalkShown *walk_shown(void);
// Pauses it, or carries on.
void walk_shown_pause(bool pause);

// The name of the phone's route, if the watch does not follow it, or NULL. It is empty until it is known.
const char *phone_plan(void);
void phone_follow(void);      // goes back to it
void phone_left(void);        // the walker follows another, of their own choice
