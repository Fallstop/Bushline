#pragma once
#include "route.h"

#define FOLLOW_PATHS 8
#define PACE_ONE 256

typedef enum {
  FOLLOW_AWAY,  // has not reached the route yet
  FOLLOW_ON,
  FOLLOW_OFF,
} FollowState;

// What it must remember between fixes. Save this to carry on after the app restarts.
typedef struct {
  uint32_t time;         // of the last fix
  uint32_t reach_time;   // of the last one with the line in reach
  uint32_t stray_time;   // of the first one of those off it now
  uint32_t gain_time;    // of the last that got further than before
  uint32_t moved, predicted;  // seconds: walked, and for the same ground by the route's times
  int32_t mark_e, mark_n;     // where the paths were last weighed
  uint16_t gap;          // the longest wait between fixes since
  uint16_t strays;
  int32_t done;          // metres along
  int32_t net, furthest; // metres gained since it was sure of this leg, and the most of that
  struct {
    int32_t along;
    int32_t cost;
  } paths[FOLLOW_PATHS];  // every place on the line we could be
  uint8_t path_count, lead;
  uint8_t state;
  bool arrived;
} FollowMemory;  // 116 bytes

typedef struct {
  Route *route;

  FollowState state;
  bool arrived;
  bool wrong_way;        // keeps going back: offer to turn the route round
  uint8_t mark;          // the MARK_ kind of the ground here
  int8_t next_stop;      // index in route->stops, or -1
  uint16_t pace;         // time walked over time predicted, 256 to the one; PACE_ONE until it is known
  int32_t done, left;    // metres
  int32_t away;          // metres from the line, and its nearest point to us, once there is a fix or a look
  int32_t near_e, near_n;
  int32_t climb_left, descent_left;
  int32_t minutes_left;  // at the walker's own pace, once known
  int32_t next_metres, next_minutes;
  int32_t closed_ahead;  // metres to the next closed stretch, 0 in one, -1 for none

  FollowMemory memory;
} Follow;  // 172 bytes

// `saved` is the memory of an earlier follow of this route turned this way, or NULL.
void follow_start(Follow *follow, Route *route, const FollowMemory *saved);

// Only how far the route is from there, for a position too old or too rough to follow by.
void follow_look(Follow *follow, const Fix *fix);

// Takes the next fix. False if it is no use: too poor, or not newer than the last.
bool follow_fix(Follow *follow, const Fix *fix);

// Turns the route round and carries on from here.
void follow_reverse(Follow *follow);
