// Off the route, and beside it.
#include "check.h"
#include "sim.h"
#include "walks.h"
#include <math.h>
#include <stdlib.h>

#define COUNT(a) (int)(sizeof(a) / sizeof(a)[0])

static Line s_line;
static uint8_t s_blob[8192];

static Fix fix_at(double along, double aside, uint32_t time) {
  Vertex at = line_at(&s_line, along), on = line_at(&s_line, along + 5);
  double step = hypot(on.x - at.x, on.y - at.y);
  return (Fix){ .e = lround(at.x - aside * (on.y - at.y) / step), .n = lround(at.y + aside * (on.x - at.x) / step),
                .time = 1000000 + time, .accuracy = 5, .height = lround(at.h) };
}

static void leaves_and_returns(void) {
  Route *route = route_load(s_blob, route_encode(&s_line, NULL, 0, NULL, 0, s_blob));
  Follow follow;
  follow_start(&follow, route, NULL);
  SAME(follow.state, FOLLOW_AWAY);
  Fix fix = fix_at(3000, 900, 10);
  CHECK(follow_fix(&follow, &fix), "fix refused");
  SAME(follow.state, FOLLOW_AWAY);
  CHECK(follow.away > 500 && follow.away <= 901, "%d m away", (int)follow.away);

  static const struct { int aside, state; } steps[] = {
    { 0, FOLLOW_ON }, { 40, FOLLOW_ON }, { 60, FOLLOW_ON }, { 60, FOLLOW_ON }, { 20, FOLLOW_ON },
    { 60, FOLLOW_ON }, { 70, FOLLOW_ON }, { 80, FOLLOW_OFF }, { 40, FOLLOW_OFF }, { 25, FOLLOW_ON },
  };
  for (int i = 0; i < COUNT(steps); i++) {
    fix = fix_at(9500, steps[i].aside, 100 + i * 10);
    follow_fix(&follow, &fix);
    CHECK((int)follow.state == steps[i].state, "step %d: %d m aside is state %d", i, steps[i].aside, follow.state);
    NEAR(follow.away, steps[i].aside, 8);
    NEAR(follow.done, 9500, 60);
  }
  fix = fix_at(9500, 90, 300);
  follow_fix(&follow, &fix);
  SAME(follow.state, FOLLOW_ON);
  fix.time += 20;
  follow_fix(&follow, &fix);
  SAME(follow.state, FOLLOW_OFF);
  fix.accuracy = 51;
  fix.time++;
  CHECK(!follow_fix(&follow, &fix), "took a poor fix");
  fix.accuracy = 5;
  fix.time -= 5;
  CHECK(!follow_fix(&follow, &fix), "took a late fix");
  free(route);
}

// A straight line over ground with no track is a guess at where one walks.
static void open_ground(void) {
  static const RouteMark marks[] = { { 8000, 11000, MARK_NO_TRACK }, { 19000, 30000, MARK_NO_TRACK } };
  Route *route = route_load(s_blob, route_encode(&s_line, NULL, 0, marks, 2, s_blob));
  Follow follow;
  follow_start(&follow, route, NULL);
  uint32_t t = 0;
  for (int at = 7000; at <= 10000; at += 20) {
    Fix fix = fix_at(at, at < 8100 ? 0 : 150, t += 20);
    follow_fix(&follow, &fix);
    CHECK(follow.state == FOLLOW_ON, "off the route at %d m", at);
  }
  NEAR(follow.done, 10000, 200);
  for (int i = 0; i < 3; i++) {
    Fix fix = fix_at(10000, -400, t += 20);
    follow_fix(&follow, &fix);
  }
  SAME(follow.state, FOLLOW_OFF);
  // But beside the end is not there yet.
  for (int at = 18000; at <= (int)s_line.at[s_line.count - 1].along; at += 20) {
    Fix fix = fix_at(at, at < 19100 ? 0 : 150, t += 20);
    follow_fix(&follow, &fix);
  }
  CHECK(follow.state == FOLLOW_ON && !follow.arrived, "state %d, arrived %d beside the end", follow.state, follow.arrived);
  Fix fix = fix_at(s_line.at[s_line.count - 1].along - 6, 0, t += 20);
  follow_fix(&follow, &fix);
  CHECK(follow.arrived, "never there");
  free(route);
}

static void before_it_begins(void) {
  Route *route = route_load(s_blob, route_encode(&s_line, NULL, 0, NULL, 0, s_blob));
  Follow follow;
  follow_start(&follow, route, NULL);
  Fix fix = fix_at(3000, 400, 10);
  follow_look(&follow, &fix);
  NEAR(follow.away, 400, 60);
  follow_reverse(&follow);
  SAME(follow.done, 0);
  SAME(follow.left, route->metres);
  free(route);
}

int main(void) {
  printf("off the route\n");
  line_copy(&s_line, TONGARIRO, COUNT(TONGARIRO), 1823098, 5663983);
  leaves_and_returns();
  open_ground();
  before_it_begins();
  return DONE();
}
