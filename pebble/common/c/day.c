#include "day.h"
#include "sky.h"
#include "trig.h"
#include <time.h>

#define DAY 86400
#define ENOUGH_METRES 500
#define ENOUGH_SECONDS 600
#define SAME_TRACK 40    // metres: here before
#define LOOK_BACK 300    // metres walked, to tell which way we go
#define STANDING_AT 100  // metres: we are there

enum { HUT = 0, CAMPSITE = 1 };

static bool times(Day *day, int32_t number, int32_t lat_e5, int32_t lon_e5, int east) {
  time_t noon = (time_t)number * DAY;
  struct tm *t = gmtime(&noon);
  SkyTimes sky = sky_times(t->tm_year + 1900, t->tm_mon + 1, t->tm_mday, lat_e5, lon_e5, east / 60);
  if (sky.sunrise == SKY_NEVER || sky.sunset == SKY_NEVER || sky.dark == SKY_NEVER) return false;
  int sunset = sky.sunset + (sky.sunset < sky.sunrise ? 1440 : 0), dark = sky.dark + (sky.dark < sunset ? 1440 : 0);
  uint32_t midnight = noon - east;
  *day = (Day) {
    .light = true,
    .dawn = midnight + (sky.sunrise - (dark - sunset)) * 60,
    .sunrise = midnight + sky.sunrise * 60,
    .sunset = midnight + sunset * 60,
    .dark = midnight + dark * 60,
  };
  return true;
}

bool day_at(Day *day, uint32_t now, int32_t lat_e5, int32_t lon_e5, int seconds_east) {
  int32_t today = (now + seconds_east) / DAY;
  if (!times(day, today - 1, lat_e5, lon_e5, seconds_east)) return false;
  for (int32_t number = today; now >= day->dark; number++) {
    Day next;
    if (!times(&next, number, lat_e5, lon_e5, seconds_east)) return false;
    if (now < next.dawn) {
      day->light = false;
      day->dawn = next.dawn;
      day->sunrise = next.sunrise;
      return true;
    }
    *day = next;
  }
  return true;
}

// How far along the line a place was first come to.
static uint32_t first_there(const Track *track, int32_t e, int32_t n) {
  TrackSpot last = { 0 }, spot;
  uint32_t along = 0;
  for (int at = 0; track_next(track, &at, &spot); last = spot) {
    if (!spot.joined) continue;
    Foot foot = geo_foot(last.e - e, last.n - n, spot.e - e, spot.n - n);
    if (foot.away < SAME_TRACK) return along + geo_length(e + foot.x - last.e, n + foot.y - last.n);
    along += geo_length(spot.e - last.e, spot.n - last.n);
  }
  return along;
}

// The line's length, or where it was when that much of it was still to come.
static uint32_t line_to(const Track *track, uint32_t stop, TrackSpot *found) {
  TrackSpot last = { 0 };
  uint32_t along = 0;
  for (int at = 0; along < stop && track_next(track, &at, found); last = *found) {
    if (found->joined) along += geo_length(found->e - last.e, found->n - last.n);
  }
  return along;
}

bool day_return(const Track *track, int32_t e, int32_t n, uint32_t now, uint32_t by, DayReturn *r) {
  const TrackTotals *t = &track->totals;
  uint32_t metres = track_metres(track);
  if (metres < ENOUGH_METRES || t->moving < ENOUGH_SECONDS) return false;
  TrackSpot then;
  uint32_t whole = line_to(track, UINT32_MAX, &then);
  if (whole <= LOOK_BACK) return false;
  line_to(track, whole - LOOK_BACK, &then);
  uint32_t here = first_there(track, e, n);
  r->returning = first_there(track, then.e, then.n) > here + LOOK_BACK / 3;

  uint32_t out = route_effort(metres, t->climb * 16, t->descent * 16), home = route_effort(metres, t->descent * 16, t->climb * 16);
  uint32_t seconds = share(share(t->moving, whole, here), out, home);
  int32_t spare = by - now - seconds;
  r->back = now + seconds;
  r->turn = now + share(spare, out + home, out);
  return true;
}

// A shelter has no bunks.
static bool is_stay(int kind) { return kind == HUT || kind == CAMPSITE; }

bool day_goal(const Follow *follow, uint32_t now, uint32_t dark, DayGoal *goal) {
  const Route *route = follow->route;
  if (follow->state == FOLLOW_AWAY || follow->arrived) return false;
  *goal = (DayGoal) { route->stop_count ? route->stops[route->stop_count - 1].name : route->name, now + follow->minutes_left * 60, false };
  if (goal->at <= dark) return true;
  for (int i = 0, found = 0; i < route->stop_count; i++) {
    const RouteStop *stop = &route->stops[i];
    int32_t ahead = stop->along - follow->done;
    if (!is_stay(stop->kind) || ahead < -STANDING_AT) continue;
    // One where we stand is a place to stay too, if the next is too far.
    uint32_t at = now + (ahead < STANDING_AT ? 0 : share(route_between(route, follow->done, stop->along).seconds, PACE_ONE, follow->pace));
    if (found++ && at > dark) break;
    *goal = (DayGoal) { stop->name, at, at <= dark };
  }
  return true;
}
