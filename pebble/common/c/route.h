#pragma once
#include "geo.h"
#include <stdbool.h>

// A stop's kind, and what its byte in a blob has besides.
#define ROUTE_FINISH 15
#define ROUTE_KIND 0x1f
#define ROUTE_CLOSED 0x80
#define ROUTE_ALERT 0x40
#define ROUTE_ASIDE 0x20
enum { MARK_NONE, MARK_CLOSED, MARK_NO_TRACK };

typedef struct {
  int16_t x, y;  // from the route's origin, in units of 1 << shift metres
} RoutePoint;

typedef struct {
  const char *name;
  uint32_t along;
  uint32_t id;
  uint8_t kind;
  uint8_t flags;  // PLACE_CLOSED and PLACE_ALERT, as they were when the route was asked for
  bool aside;     // some way off the route, which only passes the turn-off
} RouteStop;  // 16 bytes

typedef struct {
  uint32_t from, to;
  uint8_t kind;
} RouteMark;  // 12 bytes

// Distances along are true metres from where the walk starts, so all of this turns
// round when the route does.
typedef struct {
  const char *name;
  RoutePoint *points;
  RouteStop *stops;
  RouteMark *marks;
  int16_t *heights;  // evenly spaced, first and last at the ends
  int32_t e, n;      // the origin
  uint32_t metres;
  uint16_t climb, descent, minutes;
  uint16_t point_count;
  uint8_t height_count, stop_count, mark_count, shift;
  bool loop, reversed;

  // Private.
  uint16_t minutes_back;
  uint32_t drawn;                        // the line's length as simplified, in 1/16 m
  uint32_t rise, fall, effort;           // of the whole profile, before scaling to the figures above
} Route;  // 64 bytes, then its arrays and names: 5.4 KB at the most, 1 to 3 KB as a rule

typedef struct {
  uint32_t metres, seconds;
  uint16_t climb, descent;
} RouteLeg;

typedef struct {
  int32_t e, n;
  int16_t height;  // or NO_HEIGHT
} RouteSpot;

// Reads a Route blob (docs/formats.md) into one malloc: free() it. The blob is not
// kept. NULL if it is malformed or there is no room.
Route *route_load(const uint8_t *blob, int length);

// Walks it the other way.
void route_reverse(Route *route);

RouteSpot route_at(const Route *route, uint32_t along);

// DIN 33466 (WalkingTime.kt): 4 km/h, 300 m up and 500 m down an hour, the larger in full
// and half the smaller. In 1/80 s, with the climb and descent in 1/16 m.
uint32_t route_effort(uint32_t metres, uint32_t up, uint32_t down);

// What lies between two distances, in proportion to the route's own totals.
RouteLeg route_between(const Route *route, uint32_t from, uint32_t to);
