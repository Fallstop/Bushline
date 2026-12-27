#include "../common/c/track.h"
#include "check.h"
#include "sim.h"
#include "walks.h"
#include <math.h>
#include <stdlib.h>

#define COUNT(a) (int)(sizeof(a) / sizeof(a)[0])

static Line s_line;
static Walk s_walk;
static Track s_track;

static uint8_t s_slots[TRACK_SLOTS][TRACK_CHUNK];
static int s_lengths[TRACK_SLOTS];
static int s_saves;
static bool s_full;

static bool save(int slot, const void *data, int length) {
  CHECK(slot >= 0 && slot < TRACK_SLOTS && length <= TRACK_CHUNK, "slot %d, %d bytes", slot, length);
  if (length && s_full) return false;
  if (length) memcpy(s_slots[slot], data, length);
  s_lengths[slot] = length;
  s_saves++;
  return true;
}

static int load(int slot, void *data, int room) {
  int length = s_lengths[slot] < room ? s_lengths[slot] : room;
  memcpy(data, s_slots[slot], length);
  return length;
}

static void begin(void) {
  s_line.count = s_walk.count = 0;
  memset(s_lengths, 0, sizeof s_lengths);
  s_saves = 0;
  track_start(&s_track, save, 1000000);
}

static double whole(void) {
  return s_line.at[s_line.count - 1].along;
}

static void record(int every, int accuracy, uint32_t seed) {
  Noise noise = { .seed = seed };
  for (int t = 0; t < s_walk.count; t += every) {
    Fix fix = walk_fix(&s_walk, t, every, accuracy, &noise);
    track_fix(&s_track, &fix);
  }
}

// The furthest any part of the walk is from the line kept.
static double furthest(void) {
  double worst = 0;
  for (int t = 0; t < s_walk.count; t += 30) {
    double nearest = INFINITY;
    int at = 0;
    TrackSpot spot, last = { 0 };
    while (track_next(&s_track, &at, &spot)) {
      if (spot.joined) {
        Foot foot = geo_foot((last.e - s_walk.at[t].x) * 16, (last.n - s_walk.at[t].y) * 16,
            (spot.e - s_walk.at[t].x) * 16, (spot.n - s_walk.at[t].y) * 16);
        nearest = fmin(nearest, foot.away / 16.0);
      }
      last = spot;
    }
    worst = fmax(worst, nearest);
  }
  return worst;
}

// A long day: the crossing, an hour's rest, and back again.
static void measures(void) {
  for (int every = 5; every <= 45; every *= 3) {
    for (int accuracy = 5; accuracy <= 15; accuracy += 5) {
      begin();
      line_copy(&s_line, TONGARIRO, COUNT(TONGARIRO), 1823098, 5663983);
      walk_along(&s_walk, &s_line, 0, whole(), 1);
      walk_rest(&s_walk, 3600);
      walk_along(&s_walk, &s_line, whole(), 0, 1);
      record(every, accuracy, 1234567);
      double km = track_metres(&s_track) / 1000.0, hours = s_track.totals.moving / 3600.0, off = furthest();
      printf("  every %2d s, %2d m: %.1f of %.1f km, %.1f of %.1f h, climb %d, descent %d, %d points, line within %.0f m, %d saves\n",
          every, accuracy, km, whole() / 500, hours, whole() / 1800, (int)s_track.totals.climb, (int)s_track.totals.descent,
          s_track.count, off, s_saves);
      NEAR(km, whole() / 500, whole() / 500 * 0.06);
      NEAR(hours, whole() / 1800, 0.3);
      // At each top and hollow up to a step of it is not counted.
      NEAR(s_track.totals.climb, 2150, 60);
      NEAR(s_track.totals.climb, s_track.totals.descent, 8);
      CHECK(s_track.count > 400, "only %d points", s_track.count);
      CHECK(off < 15 + accuracy, "line %.0f m from the walk", off);
    }
  }
}

static void stands_still(void) {
  for (int every = 5; every <= 45; every *= 3) {
    for (int accuracy = 5; accuracy <= 15; accuracy += 5) {
      begin();
      s_walk.at[s_walk.count++] = (Second){ 1500000, 5400000, 300, 0 };
      walk_rest(&s_walk, 4 * 3600);
      record(every, accuracy, 4321);
      CHECK(track_metres(&s_track) < 200, "every %d s, %d m: %d m standing still", every, accuracy, (int)track_metres(&s_track));
    }
  }
}

// A steep, slow climb out of a rest is still walking.
static void creeps(void) {
  begin();
  s_walk.at[s_walk.count++] = (Second){ 1500000, 5400000, 300, 0 };
  walk_rest(&s_walk, 1200);
  walk_to(&s_walk, 1500000, 5401000, 0.25);
  record(5, 5, 77);
  NEAR(track_metres(&s_track), 1000, 60);
  NEAR(s_track.totals.moving, 4000, 400);
}

static bool feed(int e, int n, int time, int accuracy) {
  return track_fix(&s_track, &(Fix){ 1500000 + e, 5400000 + n, 1000000 + time, accuracy, 300 });
}

static void doubts(void) {
  begin();
  CHECK(feed(0, 0, 0, 5) && feed(20, 0, 20, 5) && feed(40, 0, 40, 5), "did not walk");
  SAME(track_metres(&s_track), 40);
  CHECK(!feed(80, 0, 60, 51), "took a poor fix");
  CHECK(!feed(80, 0, 40, 5), "took a late fix");
  CHECK(!feed(900, 900, 65, 5), "believed a jump");
  CHECK(feed(70, 0, 70, 5), "did not walk on");
  SAME(track_metres(&s_track), 70);
  // A ride: no fix is believed until it is over, and then it is a new line.
  for (int i = 1; i <= 60; i++) CHECK(!feed(70 + i * 100, 0, 70 + i * 5, 5), "walked at 20 m a second");
  int believed = 0;
  for (int i = 1; i <= 4 && !believed; i++) if (feed(6070, 0, 370 + i * 5, 5)) believed = i;
  CHECK(believed == 2, "believed where we got out after %d fixes", believed);
  SAME(track_metres(&s_track), 70);
  feed(6090, 0, 400, 5);
  SAME(track_metres(&s_track), 90);
  track_pause(&s_track);
  feed(6190, 0, 460, 5);
  feed(6210, 0, 480, 5);
  SAME(track_metres(&s_track), 110);
  feed(6400, 0, 480 + 601, 5);
  feed(6420, 0, 480 + 620, 5);
  SAME(track_metres(&s_track), 130);

  static const struct { int e, joined; } line[] = {
    { 0, 0 }, { 20, 1 }, { 40, 1 }, { 70, 1 }, { 6070, 0 }, { 6090, 1 }, { 6190, 0 }, { 6210, 1 }, { 6400, 0 }, { 6420, 1 },
  };
  int at = 0, i = 0;
  TrackSpot spot;
  for (; track_next(&s_track, &at, &spot); i++) {
    CHECK(i < COUNT(line) && spot.e == 1500000 + line[i].e && spot.joined == line[i].joined,
        "point %d is at %d, joined %d", i, (int)spot.e - 1500000, spot.joined);
  }
  SAME(i, COUNT(line));
}

// Stopping and starting the app at any time loses nothing but the pause.
static void carries_on(void) {
  static Track before;
  begin();
  memset(s_lengths, 0, sizeof s_lengths);
  CHECK(!track_resume(&s_track, save, load), "resumed from nothing");
  begin();
  line_copy(&s_line, TONGARIRO, COUNT(TONGARIRO), 1823098, 5663983);
  walk_along(&s_walk, &s_line, 0, whole(), 1);
  walk_along(&s_walk, &s_line, whole(), 0, 1);
  Noise noise = { .seed = 31 };
  for (int t = 0; t < s_walk.count; t += 10) {
    Fix fix = walk_fix(&s_walk, t, 10, 8, &noise);
    track_fix(&s_track, &fix);
    if (t % 1230) continue;
    if (t % 3690 == 0) track_pause(&s_track);
    track_save(&s_track);
    before = s_track;
    memset(&s_track, 0xee, sizeof s_track);
    CHECK(track_resume(&s_track, save, load), "did not resume at %d", t);
    SAME(s_track.count, before.count);
    SAME(track_metres(&s_track), track_metres(&before));
    SAME(s_track.totals.climb, before.totals.climb);
    SAME(s_track.totals.broken, t % 3690 == 0);
    CHECK(!memcmp(s_track.points, before.points, before.count * sizeof *before.points), "the line changed at %d", t);
  }
  CHECK(furthest() < 25, "line %.0f m from the walk", furthest());
  int bytes = 0;
  for (int i = 0; i < TRACK_SLOTS; i++) bytes += s_lengths[i];
  printf("  %d points in %d bytes of storage, %d in memory\n", s_track.count, bytes, (int)sizeof(Track));
  // A new recording goes over the old one's slots, and does not take up its tail.
  track_start(&s_track, save, 1000000);
  for (int i = 0; i < 10; i++) feed(i * 20, 0, i * 20, 5);
  track_save(&s_track);
  CHECK(track_resume(&s_track, save, load), "did not resume the second");
  SAME(s_track.count, 10);
  SAME(track_metres(&s_track), 180);
  // Cut short before its first save, a recording does not bring back the one before.
  track_start(&s_track, save, 1000000);
  feed(0, 0, 1000, 5);
  CHECK(track_resume(&s_track, save, load), "did not resume the third");
  SAME(s_track.count, 0);
  SAME(track_metres(&s_track), 0);
  SAME(s_track.totals.started, 1000000);
}

static int breaks(void) {
  int n = 0, at = 0;
  TrackSpot spot;
  while (track_next(&s_track, &at, &spot)) n += !spot.joined;
  return n;
}

// From dawn to dark, the app closed for a while every hour, as walk.c takes it up again.
static void long_day(void) {
  begin();
  line_copy(&s_line, TONGARIRO, COUNT(TONGARIRO), 1823098, 5663983);
  walk_along(&s_walk, &s_line, 0, whole(), 1);
  walk_rest(&s_walk, 1800);
  walk_along(&s_walk, &s_line, whole(), 0, 1);
  walk_rest(&s_walk, 14 * 3600 - s_walk.count);
  Noise noise = { .seed = 99 };
  int away = 0;
  for (int t = 0; t < s_walk.count; t += 12) {
    if (t % 3600 >= 3000) {
      if (t % 3600 == 3000) {
        track_save(&s_track);
        memset(&s_track, 0xee, sizeof s_track);
        away++;
      }
      continue;
    }
    if (t && t % 3600 == 0) {
      CHECK(track_resume(&s_track, save, load), "did not resume at %d", t);
      track_pause(&s_track);
    }
    Fix fix = walk_fix(&s_walk, t, 12, 8, &noise);
    track_fix(&s_track, &fix);
  }
  track_resume(&s_track, save, load);
  printf("  14 h with %d times away: %.1f km, %.1f h walking, %d points, %d lines, %d chunks\n", away,
      track_metres(&s_track) / 1000.0, s_track.totals.moving / 3600.0, s_track.count, breaks(), s_track.totals.chunks);
  SAME(breaks(), away);
  CHECK(s_track.totals.moving < 14 * 3000, "time away counted as walking");
  CHECK(track_metres(&s_track) < 14 * 3000 * 1.06, "ground covered while away counted");
}

// The phone's clock is put right while walking: a little back, a lot back, and on.
static void clock_changes(void) {
  begin();
  int time = 0;
  static const int turns[] = { -300, -3600, 7200 };
  for (int i = 0; i < 4; i++) {
    for (int k = 0; k < 20; k++) feed((i * 20 + k) * 20, 0, time += 20, 5);
    if (i < 3) time += turns[i];
  }
  // A step is lost at each.
  NEAR(track_metres(&s_track), 79 * 20, 65);
  NEAR(s_track.totals.moving, 79 * 20, 65);
}

// Flash takes nothing for a while: the walk goes on in memory, and all of it is saved in the end.
static void flash_fails(void) {
  static Track before;
  begin();
  for (int i = 0; i < 900; i++) {
    s_full = i >= 100 && i < 800;
    feed(i * 20, i % 7 * 15, i * 20, 5);
  }
  s_full = false;
  track_save(&s_track);
  before = s_track;
  CHECK(track_resume(&s_track, save, load), "did not resume");
  SAME(s_track.count, before.count);
  CHECK(!memcmp(s_track.points, before.points, before.count * sizeof *before.points), "the line changed");
  SAME(breaks(), 1);
  // A chunk that flash lost is a gap in the line.
  s_lengths[2] = 0;
  track_resume(&s_track, save, load);
  SAME(breaks(), 2);
}

int main(void) {
  printf("recording\n");
  measures();
  stands_still();
  creeps();
  doubts();
  carries_on();
  long_day();
  clock_changes();
  flash_fails();
  return DONE();
}
