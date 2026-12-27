#include "check.h"
#include "walker.h"

typedef struct {
  int fixes;
  int vague;    // placed further out than the noise explains, for a moment
  int off;      // called off the route while on it
  int strays;   // fixes well off it, after the first two
  int missed;   // of those, called on it
  int arrived;  // the second it said so, or -1
  int turned;   // and this, that the route is the wrong way round
  double worst;
} Report;

typedef struct {
  int every, accuracy, gap_from, gap_to;
  uint32_t seed;
  bool reverse;
} How;

static double from_line(double x, double y) {
  double nearest = INFINITY;
  for (int i = 1; i < s_line.count; i++) {
    Vertex a = s_line.at[i - 1], b = s_line.at[i];
    Foot foot = geo_foot(lround(a.x - x), lround(a.y - y), lround(b.x - x), lround(b.y - y));
    nearest = fmin(nearest, foot.away);
  }
  return nearest;
}

// Walks s_walk with s_line for the route, and compares where it says we are with where we are.
static Report go(How how) {
  Route *route = load();
  Report report = { .arrived = -1, .turned = -1 };
  if (how.reverse) route_reverse(route);
  Follow follow;
  follow_start(&follow, route, NULL);
  Noise noise = { .seed = how.seed };
  int settled = 60, far = 0;
  for (int t = 0; t < s_walk.count; t += how.every) {
    if (t >= how.gap_from && t < how.gap_to) continue;
    Fix fix = walk_fix(&s_walk, t, how.every, how.accuracy, &noise);
    follow_fix(&follow, &fix);
    double truth = s_walk.at[t].done;
    if (follow.arrived && report.arrived < 0) report.arrived = t;
    if (follow.wrong_way && report.turned < 0) report.turned = t;
    if (truth < 0) settled = t + 60;
    far = truth < 0 && from_line(s_walk.at[t].x, s_walk.at[t].y) > 50 + 3 * how.accuracy ? far + 1 : 0;
    report.strays += far > 2;
    report.missed += far > 2 && follow.state != FOLLOW_OFF;
    if (t < settled) continue;
    if (how.reverse) truth = s_line.at[s_line.count - 1].along - truth;
    double miss = fabs(follow.done - truth);
    report.fixes++;
    report.off += follow.state != FOLLOW_ON;
    report.vague += miss > 40 + 2 * how.accuracy + 1.5 * how.every;
    if (miss > report.worst) report.worst = miss;
  }
  free(route);
  return report;
}

// The next leg of a zigzag is within 200 m along the line and may be 15 m away, so noise
// can take one for the other for a fix or two. Any other mistake is further than that.
// `arrives` false is a walk that goes against the route from the start.
static void sweep(const char *name, void (*setting)(void), How how, bool arrives) {
  static const int every[] = { 5, 15, 40 };
  begin();
  setting();
  walk_rest(&s_walk, 240);
  Report all = { 0 };
  for (int i = 0; i < COUNT(every); i++) {
    for (int accuracy = 5; accuracy <= 15; accuracy += 5) {
      for (uint32_t seed = 1; seed <= 2; seed++) {
        how.every = every[i];
        how.accuracy = accuracy;
        how.seed = seed * 7919;
        Report r = go(how);
        CHECK(r.worst < 200, "%s, every %d s, %d m, seed %u: %.0f m out", name, every[i], accuracy, seed, r.worst);
        CHECK(r.off == 0, "%s, every %d s, %d m, seed %u: %d fixes called off the route", name, every[i], accuracy, seed, r.off);
        CHECK(r.missed == 0, "%s, every %d s, %d m, seed %u: %d of %d fixes off the route missed",
            name, every[i], accuracy, seed, r.missed, r.strays);
        all.strays += r.strays;
        CHECK((r.arrived >= 0) == arrives, "%s, every %d s, %d m, seed %u: arrived %d", name, every[i], accuracy, seed, r.arrived);
        CHECK(arrives ? r.turned < 0 : r.turned >= 0 && r.turned < 300,
            "%s, every %d s, %d m, seed %u: wrong way round at %d s", name, every[i], accuracy, seed, r.turned);
        all.fixes += r.fixes;
        all.vague += r.vague;
        if (r.worst > all.worst) all.worst = r.worst;
      }
    }
  }
  CHECK(all.vague * 100 < all.fixes, "%s: %d of %d fixes vague", name, all.vague, all.fixes);
  printf("  %-22s %6d fixes, %3d vague, worst %3.0f m", name, all.fixes, all.vague, all.worst);
  if (all.strays) printf(", %d off the route", all.strays);
  printf("\n");
}

static void tongariro(void) {
  line_copy(&s_line, TONGARIRO, COUNT(TONGARIRO), 1823098, 5663983);
  walk_along(&s_walk, &s_line, 0, whole(), 1.1);
}

static void kepler(void) {
  line_copy(&s_line, KEPLER, COUNT(KEPLER), 1171811, 4958696);
  walk_along(&s_walk, &s_line, 0, whole(), 0.8);
}

static void kepler_back(void) {
  line_copy(&s_line, KEPLER, COUNT(KEPLER), 1171811, 4958696);
  walk_along(&s_walk, &s_line, whole(), 0, 0.8);
}

static void out_and_back(void) {
  line_copy(&s_line, KEPLER, COUNT(KEPLER), 1171811, 4958696);
  for (int i = s_line.count - 2; i >= 0; i--) line_add(&s_line, s_line.at[i].x, s_line.at[i].y, s_line.at[i].h);
  walk_along(&s_walk, &s_line, 0, whole() / 2, 1);
  walk_rest(&s_walk, 1200);
  walk_along(&s_walk, &s_line, whole() / 2, whole(), 1);
}

// Goes back 150 m for something, on a line where that is also the way home.
static void lost_glove(void) {
  out_and_back();
  s_walk.count = 0;
  walk_along(&s_walk, &s_line, 0, 3000, 1);
  walk_along(&s_walk, &s_line, 3000, 2850, 1);
  walk_rest(&s_walk, 300);
  walk_along(&s_walk, &s_line, 2850, whole(), 1);
}

static void wrong_turn(void) {
  line_copy(&s_line, TONGARIRO, COUNT(TONGARIRO), 1823098, 5663983);
  walk_along(&s_walk, &s_line, 0, 15300, 1.1);
  Second here = s_walk.at[s_walk.count - 1];
  walk_to(&s_walk, here.x + 300, here.y + 200, 1);
  walk_to(&s_walk, here.x, here.y, 1);
  walk_along(&s_walk, &s_line, 15300, whole(), 1.1);
}

// Two circles that touch at a crossing, 2.5 km each way round.
static void figure_of_eight(void) {
  for (int i = 0; i <= 120; i++) {
    double a = 6.283185307 * i / 60, side = i < 60 ? 1 : -1;
    line_add(&s_line, 1500000 + side * 400 * (1 - cos(a)), 5400000 + 400 * sin(a) * (side), 500 + 100 * sin(a / 2));
  }
  walk_along(&s_walk, &s_line, 0, whole(), 1.2);
}

static void loop(void) {
  for (int i = 0; i <= 90; i++) {
    double a = 6.283185307 * i / 90;
    line_add(&s_line, 1500000 + 900 * cos(a), 5400000 + 700 * sin(a) + 90 * sin(5 * a), 300 + 80 * sin(3 * a));
  }
  walk_along(&s_walk, &s_line, 0, whole(), 1.2);
}

// Turning for home early on an out and back is a jump to the leg home, and soon seen as one.
static void turns_early(void) {
  begin();
  out_and_back();
  double half = whole() / 2;
  s_walk.count = 0;
  walk_along(&s_walk, &s_line, 0, half - 600, 1);
  walk_along(&s_walk, &s_line, half + 600, whole(), 1);
  Follow follow;
  Route *route = load();
  follow_start(&follow, route, NULL);
  Noise noise = { .seed = 99 };
  int late = 0;
  for (int t = 0; t < s_walk.count; t += 10) {
    Fix fix = walk_fix(&s_walk, t, 10, 10, &noise);
    follow_fix(&follow, &fix);
    if (t > half - 600 && fabs(follow.done - s_walk.at[t].done) > 200) late = t - (half - 600);
  }
  CHECK(late > 100 && late < 330, "early turn seen after %d m", late);
  CHECK(!follow.wrong_way && follow.arrived, "early turn: wrong way %d, arrived %d", follow.wrong_way, follow.arrived);
  free(route);
}

// Giving up on a route shows as the wrong way within 600 m, zigzags or not: the next leg
// taken for this one now and then does not hide it.
static void turns_back(void) {
  for (int turn = 1000; turn <= 6500; turn += 500) {
    for (int accuracy = 5; accuracy <= 15; accuracy += 5) {
      begin();
      line_copy(&s_line, KEPLER, COUNT(KEPLER), 1171811, 4958696);
      walk_along(&s_walk, &s_line, 0, turn, 1);
      walk_along(&s_walk, &s_line, turn, turn - 600, 1);
      Route *route = load();
      Follow follow;
      follow_start(&follow, route, NULL);
      Noise noise = { .seed = turn + accuracy };
      int told = -1;
      for (int t = 0; t < s_walk.count; t += 10) {
        Fix fix = walk_fix(&s_walk, t, 10, accuracy, &noise);
        follow_fix(&follow, &fix);
        if (follow.wrong_way && told < 0) told = t - turn;
      }
      CHECK(told > 0, "turned back at %d m, %d m accuracy: wrong way after %d m", turn, accuracy, told);
      free(route);
    }
  }
}

static void reads_ahead(void) {
  begin();
  tongariro();
  static const Stop stops[] = { { 0, 1, "Camp" }, { 6000, 0, "Hut" }, { 14000, 3, "Saddle" } };
  static const RouteMark marks[] = { { 8000, 9000, MARK_CLOSED }, { 8500, 12000, MARK_NO_TRACK } };
  Route *route = route_load(s_blob, route_encode(&s_line, stops, 3, marks, 2, s_blob));
  Follow follow;
  follow_start(&follow, route, NULL);
  SAME(follow.left, route->metres);
  SAME(follow.climb_left, route->climb);
  SAME(follow.descent_left, route->descent);
  SAME(follow.minutes_left, route->minutes);
  SAME(follow.next_stop, 1);
  SAME(follow.closed_ahead, 8000);

  uint32_t t = 0;
  static const struct { int at, stop, mark, closed; } steps[] = {
    { 100, 1, MARK_NONE, 7900 }, { 6000, 1, MARK_NONE, 2000 }, { 6120, 2, MARK_NONE, 1880 }, { 8200, 2, MARK_CLOSED, 0 },
    { 8900, 2, MARK_CLOSED, 0 }, { 10000, 2, MARK_NO_TRACK, -1 }, { 15000, 3, MARK_NONE, -1 },
  };
  int minutes = follow.minutes_left, climb = follow.climb_left;
  for (int i = 0; i < COUNT(steps); i++) {
    Fix fix = fix_at(steps[i].at, 0, t += 1200);
    follow_fix(&follow, &fix);
    NEAR(follow.done, steps[i].at, 40);
    SAME(follow.left, route->metres - follow.done);
    SAME(follow.next_stop, steps[i].stop);
    SAME(follow.mark, steps[i].mark);
    CHECK(steps[i].closed <= 0 ? follow.closed_ahead == steps[i].closed : abs(follow.closed_ahead - steps[i].closed) < 40,
        "closed stretch %d m ahead at %d", (int)follow.closed_ahead, steps[i].at);
    if (follow.next_stop == 2) NEAR(follow.next_metres, 14000 - steps[i].at, 40);
    CHECK(follow.minutes_left < minutes && follow.climb_left <= climb, "more left at %d m than before it", steps[i].at);
    minutes = follow.minutes_left;
    climb = follow.climb_left;
  }
  SAME(route->stops[3].kind, ROUTE_FINISH);

  // What it remembers is enough to carry on from, and turning round keeps the place.
  FollowMemory memory = follow.memory;
  Follow again;
  follow_start(&again, route, &memory);
  SAME(again.done, follow.done);
  SAME(again.minutes_left, follow.minutes_left);
  int done = follow.done;
  follow_reverse(&again);
  SAME(again.left, done);
  SAME(again.next_stop, 0);
  CHECK(!strcmp(route->stops[0].name, "Saddle") && !strcmp(route->stops[route->stop_count - 1].name, "Camp"), "stops did not turn round");
  Fix fix = fix_at(14900, 0, t + 100);
  follow_fix(&again, &fix);
  NEAR(again.left, 14900, 40);
  free(route);
}

// The start of a loop is its finish too. Turned round there, all of it is still to come, and further on only what was walked.
static void turns_loop(void) {
  begin();
  loop();
  for (int at = 0; at <= 1200; at += 600) {
    Route *route = load();
    route->loop = true;
    Follow follow;
    follow_start(&follow, route, NULL);
    stroll(&follow, 0, at, 0, 0);
    follow_reverse(&follow);
    int left = at ? at : whole();
    NEAR(follow.left, left, 40);
    stroll(&follow, left - 60, left - 60, 0, at + 60);
    NEAR(follow.left, left - 60, 40);
    free(route);
  }
}

static void loop_back(void) {
  loop();
  s_walk.count = 0;
  walk_along(&s_walk, &s_line, whole(), 0, 1.2);
}

int main(void) {
  printf("following\n");
  sweep("Tongariro", tongariro, (How){ 0 }, true);
  sweep("Zigzags", kepler, (How){ 0 }, true);
  sweep("Zigzags in reverse", kepler_back, (How){ .reverse = true }, true);
  sweep("Zigzags, 2 min gap", kepler, (How){ .gap_from = 2900, .gap_to = 3020 }, true);
  sweep("Wrong turn", wrong_turn, (How){ 0 }, true);
  sweep("Out and back", out_and_back, (How){ 0 }, true);
  sweep("Lost glove", lost_glove, (How){ 0 }, true);
  sweep("Figure of eight", figure_of_eight, (How){ 0 }, true);
  sweep("Figure of eight, gap", figure_of_eight, (How){ .gap_from = 2000, .gap_to = 2120 }, true);
  sweep("Loop", loop, (How){ 0 }, true);
  sweep("Loop, wrong way", loop_back, (How){ 0 }, false);
  sweep("Zigzags, wrong way", kepler_back, (How){ 0 }, false);
  turns_early();
  turns_back();
  reads_ahead();
  turns_loop();
  return DONE();
}
