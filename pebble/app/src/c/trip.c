#include "trip.h"
#include "app.h"
#include "common/sky.h"
#include "when.h"

#define HERE 300      // metres: any nearer and we are at its start
#define UNMARKED 100  // metres with no track that are worth a word

static int32_t to_end(const Route *route, bool far, int32_t *bearing) {
  RouteSpot spot = route_at(route, far ? route->metres : 0);
  int32_t de = spot.e - g_here.fix.e, dn = spot.n - g_here.fix.n;
  *bearing = geo_bearing(de, dn);
  return geo_length(de, dn);
}

// Metres along the route that we are, or -1 if it is out of reach.
static int32_t along(const Route *route) {
  uint32_t drawn = 0, best = HERE;
  int32_t found = -1;
  RoutePoint *p = route->points;
  for (int i = 1; i < route->point_count; i++, p++) {
    int32_t unit = 1 << route->shift, x = route->e - g_here.fix.e, y = route->n - g_here.fix.n;
    Foot foot = geo_foot(x + p[0].x * unit, y + p[0].y * unit, x + p[1].x * unit, y + p[1].y * unit);
    uint32_t length = geo_length((p[1].x - p[0].x) * 16 * unit, (p[1].y - p[0].y) * 16 * unit);
    if (foot.away < best) {
      best = foot.away;
      found = share(drawn + share(foot.part, 1 << 15, length), route->drawn, route->metres);
    }
    drawn += length;
  }
  return found;
}

Trip trip_now(const Route *route) {
  Trip trip = { .done = -1 };
  if (!here_known() || here_stale()) return trip;
  trip.done = along(route);
  int32_t metres = route->metres, near = metres / 2 < HERE ? metres / 2 : HERE;
  // Where a loop begins it also ends.
  if (route->loop && trip.done + near > metres) trip.done = 0;
  if (trip.done < 0 || (!route->loop && trip.done + near > metres)) {
    int32_t bearing, away = to_end(route, false, &bearing);
    words_distance_coarse(trip.start, WORDS_ROOM, away);
    strcat(strcat(trip.start, " "), words_point(bearing));
    return trip;
  }
  if (here_rough()) {
    trip.done = -1;
    return trip;
  }
  time_t now = time(NULL);
  struct tm *t = localtime(&now);
  SkyTimes sky = sky_times(t->tm_year + 1900, t->tm_mon + 1, t->tm_mday, g_here.lat_e5, g_here.lon_e5, t->tm_gmtoff / 60);
  // A loop is walked all the way round, wherever one joins it.
  int minute = t->tm_hour * 60 + t->tm_min, minutes = route_between(route, route->loop ? 0 : trip.done, metres).seconds / 60;
  // At night, and for a walk of days, the dark is no news. With no climb the time is too short.
  if (!route->height_count || minute + 60 < sky.sunrise || minute > sky.dark || minutes > A_DAY / 60) return trip;
  trip.late = minute + minutes > sky.dark;
  when_clock(trip.there, WORDS_ROOM, now + minutes * 60);
  when_bare(trip.dark, WORDS_ROOM, now + (sky.dark - minute) * 60);
  return trip;
}

bool trip_turns(const Route *route) {
  int32_t bearing;
  return here_known() && !route->loop && to_end(route, true, &bearing) < to_end(route, false, &bearing) / 2;
}

bool trip_warning(const Route *route, bool walked, int skip, char *to, int room) {
  uint32_t shut = 0, open = 0;
  int closed = 0, alerts = 0;
  const char *name = "", *told = "";
  for (int i = 0; i < route->mark_count; i++) {
    const RouteMark *mark = &route->marks[i];
    *(mark->kind == MARK_CLOSED ? &shut : &open) += mark->to - mark->from;
  }
  for (int i = 0; i < route->stop_count; i++) {
    const RouteStop *stop = &route->stops[i];
    if (stop->flags & PLACE_CLOSED) closed++, name = stop->name;
    else if (stop->flags) alerts++, told = stop->name;
  }
  if (shut && !skip--) {
    strcat(words_distance(to, room, shut), " closed");
  } else if (closed && !skip--) {
    if (closed > 1) snprintf(to, room, "%d closed on the way", closed);
    else snprintf(to, room, "Closed: %s", name);
  } else if (alerts && !skip--) {
    if (alerts > 1) snprintf(to, room, "Alerts at %d stops", alerts);
    else snprintf(to, room, "Alert: %s", told);
  } else if (open > UNMARKED && !skip--) {
    strcat(words_distance(to, room, open), walked ? " unrecorded" : " no track");
  } else {
    return false;
  }
  return true;
}

