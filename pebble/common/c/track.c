#include "track.h"
#include <stdlib.h>
#include <string.h>

#define VERSION 1
#define POOR 50             // metres of accuracy
#define FASTEST 6           // metres a second: more is an error, or a ride
#define BELIEVED 3          // strange fixes in a row that agree
#define NEAREST 10          // metres: less than this is noise, or than half as much again as the accuracy
#define STILL_AFTER 60      // seconds within it, and we are standing about
#define SETTLES 60          // fixes to average for where that is
#define LOST_AFTER 600      // seconds without a fix, and the line breaks
#define LATE_BY 60          // a fix this much older than the last is late, and an older one is by a clock put right
#define SAVE_EVERY 300
#define CLIMB_STEP 8        // metres: beside the track the ground goes up and down where the track does not
#define UNIT 2

// A break in the line, among the points.
static const TrackPoint BREAK = { INT16_MIN, INT16_MIN };

static bool is_break(TrackPoint p) {
  return p.x == INT16_MIN;
}

// A chunk stands alone: each point is two zigzag varints from the one before, the first
// from the origin, and each dx is 1 more than that makes it, for 0 to be a break.
static uint8_t *put(uint8_t *to, uint32_t v) {
  for (; v > 127; v >>= 7) *to++ = v | 128;
  *to++ = v;
  return to;
}

static uint32_t zigzag(int32_t v) {
  return (uint32_t)v << 1 ^ (uint32_t)(v >> 31);
}

// Packs from point `from` on into a chunk, and returns the first point that did not fit.
static int pack(const Track *t, int from, uint8_t *chunk, int *length) {
  uint8_t *to = chunk;
  TrackPoint last = { 0, 0 };
  for (; from < t->count && to <= chunk + TRACK_CHUNK - 6; from++) {
    TrackPoint p = t->points[from];
    if (is_break(p)) {
      *to++ = 0;
      continue;
    }
    to = put(put(to, zigzag(p.x - last.x) + 1), zigzag(p.y - last.y));
    last = p;
  }
  *length = to - chunk;
  return from;
}

static void unpack(Track *t, const uint8_t *chunk, int length) {
  const uint8_t *end = chunk + length;
  int32_t at[2] = { 0, 0 };
  while (chunk < end && t->count < TRACK_POINTS) {
    if (*chunk == 0) {
      chunk++;
      t->points[t->count++] = BREAK;
      continue;
    }
    for (int i = 0; i < 2; i++) {
      uint32_t v = 0;
      for (int shift = 0; chunk < end && shift < 28; shift += 7) {
        v |= (*chunk & 127u) << shift;
        if (!(*chunk++ & 128)) break;
      }
      if (i == 0) v--;
      at[i] += (int32_t)(v >> 1) ^ -(int32_t)(v & 1);
    }
    t->points[t->count++] = (TrackPoint){ at[0], at[1] };
  }
}

// Saves the open chunk, and starts another for each it fills. True if it filled any.
static bool save_line(Track *t, bool all) {
  uint8_t chunk[TRACK_CHUNK];
  int length, next, before = t->totals.chunks;
  while ((next = pack(t, t->open, chunk, &length)) < t->count && t->totals.chunks < TRACK_SLOTS - 2) {
    if (!t->save(1 + t->totals.chunks, chunk, length)) break;
    t->totals.chunks++;
    t->open = next;
  }
  if (all && length) t->save(1 + t->totals.chunks, chunk, length);
  return t->totals.chunks != before;
}

void track_save(Track *track) {
  save_line(track, true);
  track->save(0, &track->totals, sizeof track->totals);
  track->saved = track->totals.heard;
}

// Drops the points that say least, more roughly each time round, until a quarter of the
// room is free. No two neighbours go in one round, so the errors do not pile up.
static void thin(Track *t) {
  int tolerance = 4 / UNIT;
  while (t->count > TRACK_POINTS * 3 / 4) {
    int kept = 1, dropped = 0;
    bool dropping = false;
    for (int i = 1; i < t->count; i++) {
      TrackPoint a = t->points[kept - 1], b = t->points[i], c = i + 1 < t->count ? t->points[i + 1] : BREAK;
      dropping = !dropping && !is_break(a) && !is_break(b) && !is_break(c)
          && geo_foot(a.x - b.x, a.y - b.y, c.x - b.x, c.y - b.y).away <= (uint32_t)tolerance;
      if (dropping) dropped++;
      else t->points[kept++] = b;
    }
    t->count = kept;
    if (dropped < TRACK_POINTS / 16) tolerance *= 2;
    // A line of nothing but breaks: the oldest go.
    if (tolerance > INT16_MAX) {
      t->count -= TRACK_POINTS / 4;
      memmove(t->points, t->points + TRACK_POINTS / 4, t->count * sizeof *t->points);
    }
  }
  int before = t->totals.chunks;
  t->totals.chunks = t->open = 0;
  track_save(t);
  for (int slot = t->totals.chunks + 1; slot <= before; slot++) t->save(1 + slot, NULL, 0);
}

static void add(Track *t, TrackPoint p) {
  if (t->count == TRACK_POINTS) thin(t);
  t->points[t->count++] = p;
}

static void add_spot(Track *t, int32_t e, int32_t n) {
  int32_t x = (e - t->totals.e) / UNIT, y = (n - t->totals.n) / UNIT;
  // 65 km from where it began, the line stops. The sums go on.
  if (abs(x) <= INT16_MAX && abs(y) <= INT16_MAX) add(t, (TrackPoint){ x, y });
}

static void stand_at(TrackTotals *s, const Fix *fix) {
  s->at_x = s->rest_x = (fix->e - s->e) * 16;
  s->at_y = s->rest_y = (fix->n - s->n) * 16;
  s->at_time = fix->time;
  s->accuracy = fix->accuracy;
  s->rested = 0;
}

static void climb_to(TrackTotals *s, int16_t height) {
  if (height == NO_HEIGHT) return;
  if (s->height == NO_HEIGHT) s->height = height;
  int rise = height - s->height;
  if (abs(rise) < CLIMB_STEP) return;
  if (rise > 0) s->climb += rise;
  else s->descent -= rise;
  s->height = height;
}

static void begin_line(Track *t, const Fix *fix) {
  TrackTotals *s = &t->totals;
  if (!s->e) {
    s->e = fix->e;
    s->n = fix->n;
  }
  if (t->count) add(t, BREAK);
  stand_at(s, fix);
  add_spot(t, fix->e, fix->n);
  s->height = NO_HEIGHT;
  climb_to(s, fix->height);
  t->totals.broken = false;
  t->stranger = 0;
}

// Whether a fix is too far off to have walked to. A few in a row that agree with
// each other are believed, and start a new line.
static bool is_strange(Track *t, const Fix *fix) {
  const TrackTotals *s = &t->totals;
  uint32_t reach = FASTEST * (fix->time - s->heard) + fix->accuracy + s->accuracy + NEAREST;
  if (geo_length(fix->e - s->e - s->at_x / 16, fix->n - s->n - s->at_y / 16) <= reach) {
    t->stranger = 0;
    return false;
  }
  const Fix *last = &t->strange;
  reach = FASTEST * (fix->time - last->time) + fix->accuracy + last->accuracy;
  bool agrees = t->stranger && geo_length(fix->e - last->e, fix->n - last->n) <= reach;
  t->stranger = agrees ? t->stranger + 1 : 1;
  t->strange = *fix;
  if (t->stranger >= BELIEVED) t->totals.broken = true;
  return !t->totals.broken;
}

static void clear(Track *t, TrackSave save) {
  memset(t, 0, sizeof *t);
  t->save = save;
  t->totals.version = VERSION;
  t->totals.broken = true;
}

void track_start(Track *track, TrackSave save, uint32_t now) {
  clear(track, save);
  track->totals.started = track->saved = now;
  save(1, NULL, 0);
  save(0, &track->totals, sizeof track->totals);
}

bool track_resume(Track *track, TrackSave save, TrackLoad load) {
  clear(track, save);
  TrackTotals totals;
  if (load(0, &totals, sizeof totals) != sizeof totals || totals.version != VERSION || !totals.started
      || totals.chunks > TRACK_SLOTS - 2) return false;
  uint8_t chunk[TRACK_CHUNK];
  for (int slot = 1; slot < TRACK_SLOTS && slot <= totals.chunks + 1; slot++) {
    track->open = track->count;
    int length = load(slot, chunk, sizeof chunk);
    // A chunk that was lost is a gap, not a straight line.
    if (!length && slot <= totals.chunks) chunk[length++] = 0;
    unpack(track, chunk, length);
  }
  track->totals = totals;
  track->saved = totals.heard;
  return true;
}

void track_pause(Track *track) {
  track->totals.broken = true;
}

bool track_fix(Track *track, const Fix *fix) {
  TrackTotals *s = &track->totals;
  int32_t since = s->heard ? (int32_t)(fix->time - s->heard) : 1;
  if (fix->accuracy > POOR || (since <= 0 && since > -LATE_BY)) return false;
  if (since < 0 || since > LOST_AFTER) track->totals.broken = true;
  if (!track->totals.broken && is_strange(track, fix)) return false;
  if (track->totals.broken) {
    begin_line(track, fix);
    s->heard = fix->time;
    return true;
  }
  s->heard = fix->time;

  int32_t x = (fix->e - s->e) * 16, y = (fix->n - s->n) * 16;
  uint32_t waited = fix->time - s->at_time;
  bool still = waited >= STILL_AFTER;
  uint32_t noise = fix->accuracy * 3 / 2;
  if (noise < NEAREST) noise = NEAREST;
  if (still) noise = noise * 5 / 3;
  bool moved = geo_length(x - s->rest_x, y - s->rest_y) >= noise * 16;
  if (moved) {
    uint32_t gone = geo_length(x - s->at_x, y - s->at_y);
    s->sixteenths += gone;
    s->moving += geo_walking(gone / 16, waited);
    stand_at(s, fix);
    climb_to(s, fix->height);
    add_spot(track, fix->e, fix->n);
    if (save_line(track, false)) track_save(track);
  } else if (still && s->rested < SETTLES) {
    // The middle of the noise is a better thing to move away from than where it began.
    s->rested++;
    s->rest_x += (x - s->rest_x) / (int32_t)(s->rested + 1);
    s->rest_y += (y - s->rest_y) / (int32_t)(s->rested + 1);
  }
  if (fix->time - track->saved >= SAVE_EVERY) track_save(track);
  return moved;
}

uint32_t track_metres(const Track *track) {
  return track->totals.sixteenths / 16;
}

bool track_next(const Track *track, int *at, TrackSpot *spot) {
  spot->joined = *at > 0;
  while (*at < track->count && is_break(track->points[*at])) {
    spot->joined = false;
    ++*at;
  }
  if (*at >= track->count) return false;
  TrackPoint p = track->points[(*at)++];
  spot->e = track->totals.e + p.x * UNIT;
  spot->n = track->totals.n + p.y * UNIT;
  return true;
}
