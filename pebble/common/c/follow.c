#include "follow.h"
#include <stdlib.h>
#include <string.h>

// A route can pass the same spot many times: out and back, a figure of eight, the
// next leg of a zigzag. So it keeps every place on the line we could be, each with
// what we would have to believe to be there, and the cheapest is where we are. A
// path pays for being far from the fix, for more line than the walker had time to
// cover, and for going back. None is dropped on one fix, and none can fall so far
// behind that a few hundred metres of evidence would not bring it back.

// Costs are in 1/64 of a nat (a factor of e in likelihood).
#define NAT 64
#define JUMP (10 * NAT)     // to be anywhere else on the line
#define MISSED (5 * NAT)    // the most one fix can say against a path
#define BACK 3              // for each metre: 213 m of it is a jump

#define POOR 50             // metres of accuracy
#define OFF 40              // metres from the line, over and above the accuracy
#define ON 25
#define LOOSE 5             // times those two, where the line is straight for want of a track
#define APART 25            // two places closer than this along the line are one
#define STEP 15             // metres walked before the paths are weighed again
#define SPAN 30             // metres walked for a fix to be fresh evidence: errors drift slowly
#define FINISH 30
#define NEXT_LEG 300
#define SURE 100            // metres gained before we count on going the right way
#define PASSED 50           // metres beyond a stop: the drawn line is that much out along a long route
#define PACE_AFTER (30 * 60)
#define NIGHT (6 * 3600)
#define LATE_BY 60          // seconds: a fix from longer before the last is by a clock put right
#define REST 600

typedef struct {
  int32_t along;
  int32_t e, n;
  int32_t away;
} Place;

typedef struct {
  int32_t along, cost;
  int8_t place;  // which one, or -1 for a path this fix does not show
  bool kept;     // carries on from the lead
} Path;

static int32_t lesser(int32_t a, int32_t b) {
  return a < b ? a : b;
}

static int32_t greater(int32_t a, int32_t b) {
  return a > b ? a : b;
}

// How far 0 is outside a to b.
static int32_t outside(int32_t a, int32_t b) {
  return greater(greater(lesser(a, b), -greater(a, b)), 0);
}

// The spots where the line passes closest, within reach, in order along it.
static int find_places(const Route *route, const Fix *fix, int32_t reach, Place *places, Place *nearest) {
  int count = 0, unit = 1 << route->shift;
  uint32_t drawn = 0;
  int32_t x = fix->e - route->e, y = fix->n - route->n;
  const RoutePoint *p = route->points;
  *nearest = (Place){ .away = INT32_MAX };
  int32_t ax = p[0].x * unit - x, ay = p[0].y * unit - y;
  for (int i = 1; i < route->point_count; i++) {
    int32_t bx = p[i].x * unit - x, by = p[i].y * unit - y;
    uint32_t length = geo_length((bx - ax) * 16, (by - ay) * 16);
    int32_t limit = greater(reach, nearest->away);
    if (outside(ax, bx) <= limit && outside(ay, by) <= limit) {
      Foot foot = geo_foot(ax, ay, bx, by);
      Place place = { .e = fix->e + foot.x, .n = fix->n + foot.y, .away = foot.away };
      place.along = share(drawn + (uint32_t)((uint64_t)length * foot.part >> 15), route->drawn, route->metres);
      if (place.away < nearest->away) *nearest = place;

      // A shared corner belongs to the segment before it, if the one after does not come closer.
      bool closest = place.away <= reach && (foot.part || i == 1);
      if (closest && foot.part == 1 << 15 && i + 1 < route->point_count) {
        int32_t dx = (p[i + 1].x - p[i].x) * unit, dy = (p[i + 1].y - p[i].y) * unit;
        closest = (int64_t)foot.x * dx + (int64_t)foot.y * dy >= 0;
      }
      if (closest) {
        Place *spot = &places[count];
        if (count && place.along - places[count - 1].along < APART) {
          spot = &places[count - 1];
        } else if (count == FOLLOW_PATHS) {
          spot = places;
          for (int k = 1; k < count; k++) if (places[k].away > spot->away) spot = &places[k];
        } else {
          count++;
          spot->away = INT32_MAX;
        }
        if (place.away < spot->away) *spot = place;
      }
    }
    drawn += length;
    ax = bx;
    ay = by;
  }
  return count;
}

// Going back for something is one thing. Keeping it up means the route is the wrong way
// round, and that shows sooner if it has never been the right way.
static bool goes_back(const FollowMemory *m) {
  return m->furthest - m->net > (m->furthest < SURE ? SURE : 450);
}

// Weighs every place against every path we had, and returns the paths we have now.
static int weigh(const FollowMemory *m, const Fix *fix, int32_t metres, int32_t moved, const Place *places, int count, Path *paths) {
  int32_t slack = moved + fix->accuracy + APART, surprise = 16 + m->gap / 2;
  int32_t spread = 100 + fix->accuracy * fix->accuracy * 4 / 9;
  int32_t weight = lesser(greater(moved, 5), SPAN);
  bool seen[FOLLOW_PATHS] = { false };
  int found = 0, forward = goes_back(m) ? -1 : 1;
  for (int i = 0; i < count; i++) {
    Path path = { .along = places[i].along, .place = i };
    // With nothing to go on, the start of a loop is more likely than its end.
    path.cost = m->path_count ? JUMP : share(path.along, metres, 2 * NAT);
    for (int k = 0; k < m->path_count; k++) {
      int32_t gained = path.along - m->paths[k].along, extra = abs(gained) - slack;
      if (extra <= 0) seen[k] = true;
      int32_t cost = m->paths[k].cost + (extra > 0 ? extra * NAT / surprise : 0) + greater(-gained * forward, 0) * BACK;
      if (cost < path.cost || (cost == path.cost && k == m->lead)) {
        path.cost = cost;
        path.kept = k == m->lead;
      }
    }
    path.cost += lesser(places[i].away * places[i].away * (NAT / 2) / spread, MISSED) * weight / SPAN;
    paths[found++] = path;
  }
  for (int k = 0; k < m->path_count; k++) {
    int32_t cost = m->paths[k].cost + MISSED * weight / SPAN;
    if (!seen[k] && cost < JUMP) paths[found++] = (Path){ m->paths[k].along, cost, -1, k == m->lead };
  }
  return found;
}

static int choose(const Path *paths, int count) {
  int best = 0;
  for (int i = 1; i < count; i++) {
    int32_t dearer = paths[i].cost - paths[best].cost;
    if (dearer < 0 || (dearer == 0 && paths[i].kept)) best = i;
  }
  return best;
}

// The pace is over new ground only: rests, noise and going back for things are not in it.
static void keep_going(FollowMemory *m, const Route *route, const Path *path, uint32_t time) {
  int32_t step = path->along - m->paths[m->lead].along;
  if (!path->kept) {
    // To take the next leg of a zigzag for this one, or to see that we had, is still the same
    // walk. Early on it only corrects a guess at where that began. Any further is another leg.
    if (abs(step) >= NEXT_LEG) m->net = m->furthest;
    else if (m->furthest >= SURE) m->net += step;
    m->furthest = greater(m->furthest, m->net);
    m->gain_time = time;
    return;
  }
  m->net += step;
  int32_t gained = m->net - m->furthest;
  if (gained < STEP) {
    // So long with no fix and no ground gained is a rest, or the night.
    if (m->gap >= REST) m->gain_time = time;
    return;
  }
  // A stretch with no fix that may hold a night says nothing of the pace.
  if (m->gap < NIGHT) {
    m->moved += geo_walking(gained, time - m->gain_time);
    m->predicted += route_between(route, greater(path->along - gained, 0), path->along).seconds;
  }
  m->furthest = m->net;
  m->gain_time = time;
}

static void remember(FollowMemory *m, const Fix *fix, const Path *paths, int count, int chosen) {
  int32_t least = INT32_MAX;
  for (int i = 0; i < count; i++) least = lesser(least, paths[i].cost);
  m->path_count = 0;
  for (int i = 0; i < count; i++) {
    int cheaper = 0;
    for (int k = 0; k < count; k++) cheaper += paths[k].cost < paths[i].cost || (paths[k].cost == paths[i].cost && k < i);
    if (cheaper >= FOLLOW_PATHS - 1 && i != chosen) continue;
    if (i == chosen) m->lead = m->path_count;
    m->paths[m->path_count].along = paths[i].along;
    m->paths[m->path_count++].cost = paths[i].cost - least;
  }
  m->mark_e = fix->e;
  m->mark_n = fix->n;
  m->gap = 0;
}

static bool has_track(const Route *route, int32_t along) {
  for (int i = 0; i < route->mark_count; i++) {
    const RouteMark *mark = &route->marks[i];
    if (mark->kind == MARK_NO_TRACK && (int32_t)mark->from <= along + APART && along <= (int32_t)mark->to + APART) return false;
  }
  return true;
}

static void judge(FollowMemory *m, const Fix *fix, int32_t away, int loose) {
  if (m->state != FOLLOW_ON) {
    if (away <= ON * loose + fix->accuracy) m->state = FOLLOW_ON;
    m->strays = 0;
  } else if (away <= OFF * loose + fix->accuracy) {
    m->strays = 0;
  } else {
    if (!m->strays++) m->stray_time = fix->time;
    if (m->strays >= 3 || (m->strays == 2 && fix->time - m->stray_time >= 20)) m->state = FOLLOW_OFF;
  }
}

static uint16_t pace(const FollowMemory *m) {
  if (m->moved < PACE_AFTER || !m->predicted) return PACE_ONE;
  uint32_t ratio = m->moved * PACE_ONE / m->predicted;
  return ratio < PACE_ONE * 6 / 10 ? PACE_ONE * 6 / 10 : ratio > PACE_ONE * 2 ? PACE_ONE * 2 : ratio;
}

static int32_t minutes(const Follow *f, uint32_t seconds) {
  return (seconds * f->pace / PACE_ONE + 30) / 60;
}

static void tell(Follow *f) {
  const FollowMemory *m = &f->memory;
  const Route *route = f->route;
  f->state = m->state;
  f->arrived = m->arrived;
  f->wrong_way = goes_back(m);
  f->pace = pace(m);
  f->done = m->done;
  f->left = route->metres - m->done;
  RouteLeg rest = route_between(route, m->done, route->metres);
  f->climb_left = rest.climb;
  f->descent_left = rest.descent;
  f->minutes_left = minutes(f, rest.seconds);

  f->next_stop = -1;
  f->next_metres = f->next_minutes = 0;
  for (int i = 0; i < route->stop_count; i++) {
    const RouteStop *stop = &route->stops[i];
    // Nor is the place we set out from to come.
    if ((int32_t)stop->along + PASSED < m->done || (stop->along < PASSED && i + 1 < route->stop_count)) continue;
    RouteLeg leg = route_between(route, m->done, greater(stop->along, m->done));
    f->next_stop = i;
    f->next_metres = leg.metres;
    f->next_minutes = minutes(f, leg.seconds);
    break;
  }

  f->mark = MARK_NONE;
  f->closed_ahead = -1;
  for (int i = 0; i < route->mark_count; i++) {
    const RouteMark *mark = &route->marks[i];
    int32_t ahead = greater((int32_t)mark->from - m->done, 0);
    if ((int32_t)mark->to < m->done) continue;
    if (ahead == 0 && f->mark != MARK_CLOSED) f->mark = mark->kind;
    if (mark->kind == MARK_CLOSED && (f->closed_ahead < 0 || ahead < f->closed_ahead)) f->closed_ahead = ahead;
  }
}

void follow_start(Follow *follow, Route *route, const FollowMemory *saved) {
  *follow = (Follow){ .route = route };
  if (saved) follow->memory = *saved;
  tell(follow);
}

static void put_near(Follow *follow, const Place *place) {
  follow->away = place->away;
  follow->near_e = place->e;
  follow->near_n = place->n;
}

void follow_look(Follow *follow, const Fix *fix) {
  Place places[FOLLOW_PATHS], nearest;
  find_places(follow->route, fix, 0, places, &nearest);
  put_near(follow, &nearest);
}

bool follow_fix(Follow *follow, const Fix *fix) {
  FollowMemory *m = &follow->memory;
  int32_t since = m->time ? (int32_t)(fix->time - m->time) : 1;
  // Much earlier than the last is a clock put right, not a late fix.
  if (fix->accuracy > POOR || (since <= 0 && since > -LATE_BY)) return false;
  if (since < 0) m->reach_time = m->gain_time = fix->time;
  m->time = fix->time;

  Place places[FOLLOW_PATHS], nearest;
  int count = find_places(follow->route, fix, OFF + fix->accuracy, places, &nearest);
  int loose = has_track(follow->route, nearest.along) ? 1 : LOOSE;
  bool there = count;
  judge(m, fix, nearest.away, loose);
  put_near(follow, &nearest);
  if (!count && nearest.away <= OFF * loose + fix->accuracy) {
    // How far that is says nothing against it.
    nearest.away = 0;
    places[count++] = nearest;
  }
  if (count) {
    uint32_t wait = m->reach_time ? fix->time - m->reach_time : 0;
    m->gap = greater(m->gap, wait < 60000 ? wait : 60000);
    m->reach_time = fix->time;
    int32_t moved = m->path_count ? geo_length(fix->e - m->mark_e, fix->n - m->mark_n) : SPAN;
    Path paths[FOLLOW_PATHS * 2];
    int path_count = weigh(m, fix, follow->route->metres, moved, places, count, paths);
    int chosen = choose(paths, path_count);
    if (paths[chosen].place >= 0) {
      const Place *place = &places[paths[chosen].place];
      m->done = place->along;
      if (there) put_near(follow, place);
    }
    // Not to be seen where we were says as much of one who rests as of one who walks.
    if (moved >= STEP || m->gap >= 60 || paths[chosen].place < 0 || !m->path_count) {
      if (m->path_count) keep_going(m, follow->route, &paths[chosen], fix->time);
      else m->gain_time = fix->time;
      remember(m, fix, paths, path_count, chosen);
    }
    int32_t whole = follow->route->metres;
    if (there && m->state == FOLLOW_ON && whole - m->done <= FINISH && m->net >= lesser(50, whole / 2)) m->arrived = true;
  }
  tell(follow);
  return true;
}

void follow_reverse(Follow *follow) {
  FollowMemory *m = &follow->memory;
  int32_t whole = follow->route->metres;
  route_reverse(follow->route);
  // At its start a loop is all to come, whichever way round.
  if (follow->route->loop && m->done < SURE) m->path_count = 0;
  // Until the route is reached, all of it is to come.
  m->done = m->path_count ? whole - m->done : 0;
  for (int i = 0; i < m->path_count; i++) m->paths[i].along = whole - m->paths[i].along;
  m->net = m->furthest = 0;
  m->arrived = false;
  tell(follow);
}
