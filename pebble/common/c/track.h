#pragma once
#include "geo.h"
#include <stdbool.h>

#define TRACK_POINTS 1024
#define TRACK_CHUNK 256
// Slots a recording may use: the totals in 0, then the line. Eight or nine as a rule. What
// an older recording left in the rest does no harm.
#define TRACK_SLOTS 27

// Keeps `length` bytes, at most TRACK_CHUNK, in a slot. A length of 0 forgets it. False if it
// could not: what a full chunk held then stays in memory, and is saved when it can be.
typedef bool (*TrackSave)(int slot, const void *data, int length);
// Fills `data`, which has `room` bytes, from a slot. Returns how many, or 0 for an empty one.
typedef int (*TrackLoad)(int slot, void *data, int room);

typedef struct {
  uint16_t version;
  uint16_t chunks;       // full ones: the open one comes after them
  uint32_t started;      // seconds
  uint32_t moving;       // seconds
  uint32_t climb, descent;  // metres
  uint32_t sixteenths;   // of a metre walked
  int32_t e, n;          // the line's origin
  // Where the last metre was counted, in 1/16 m from the origin, and when we were last heard of.
  int32_t at_x, at_y;
  int32_t rest_x, rest_y;   // the middle of the fixes since, once standing still
  uint32_t at_time, heard;
  uint16_t accuracy;
  int16_t height;        // the climb is counted from here
  uint16_t rested;       // how many of those
  bool broken;           // the next fix starts a new line
  bool told;             // the walker was, that it is time to turn back
} TrackTotals;           // 64 bytes

typedef struct {
  int16_t x, y;          // from the origin, in units of 2 m
} TrackPoint;

typedef struct {
  TrackTotals totals;
  TrackSave save;
  uint32_t saved;
  Fix strange;           // a fix too far off to believe yet
  uint8_t stranger;
  uint16_t count, open;  // points, and the first of them in the last chunk
  TrackPoint points[TRACK_POINTS];
} Track;                 // 4.2 KB

// Forgets the recording before it, which would otherwise come back if this one is cut short.
// `now` is when it started, which it did even if there is no fix for a while.
void track_start(Track *track, TrackSave save, uint32_t now);
// Carries on with what an earlier run saved. False if there is nothing there to go on with.
bool track_resume(Track *track, TrackSave save, TrackLoad load);

// Takes the next fix. True if the walker has moved on.
bool track_fix(Track *track, const Fix *fix);
// What comes after is a new line, with nothing counted for the space between.
void track_pause(Track *track);
// Saves what has not been. It also does so by itself every five minutes of fixes.
void track_save(Track *track);

uint32_t track_metres(const Track *track);

typedef struct {
  int32_t e, n;
  bool joined;           // to the one before it
} TrackSpot;
// Steps through the line, `*at` from 0. False at its end.
bool track_next(const Track *track, int *at, TrackSpot *spot);
