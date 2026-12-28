// Days made at random for the app's phone.c beside Bushline on the phone (link/bushline.h). Whatever happens in
// whatever order, in the end the wrist has what the phone has.
#include "link/bushline.h"

static void back_came(void *context, const uint8_t *body, int length, const char *trouble) {}

static int s_day;
static void any_day(void) {
  static const char *const NAMES[] = { "Rakiura Track", "Dusky Track", "Milford Track", "Kepler Track" };
  int day = s_day;
  srand(day);
  start();
  g_app.answers |= 1u << (ROUTE_BIT + ROUTE_BACK);
  // On some days the app is well from morning to night, and nothing but its words of the walk can put things right.
  bool well = rand() % 2;
  for (int i = 0; i < 60; i++) {
    int at = rand() % 4, what = rand() % 14;
    switch (well && what > 10 ? 5 : what) {
      case 0: records(1 + rand() % 2, rand() % 9000); s_walk.started += at; tell_walk(0); break;
      case 1: records(PHONE_IDLE, 0); tell_walk(0); break;
      case 2: follows(20 + at, NAMES[at]); tell_walk(0); break;
      case 3: follows(0, NULL); tell_walk(0); break;
      case 4: ask(ASK_ROUTE | BY_APP, (uint8_t[5]) { ROUTE_BACK }, 5, back_came, &s_day); break;
      case 6: pick("To the hut"); break;
      case 7: if (phone_plan()) phone_follow(); break;
      case 8: if (walk_shown()) walk_shown_pause(rand() % 2); break;
      case 9: if (walk_shown()) phone_do(PHONE_END); break;
      case 11: if (g_app.dead) { if (s_walk.state) records(PHONE_STOPPED, s_walk.metres); phone_starts(&g_app); } else phone_dies(&g_app); break;
      case 12: phone_connect(false); run(rand() % 9000); phone_connect(true); break;
      case 13: g_app.mute = !g_app.mute; break;
      default: minute(); break;
    }
    s_said[0] = 0;
    run(rand() % 3 ? rand() % 300 : rand() % 20000);
  }
  g_app.mute = false;
  if (g_app.dead) phone_starts(&g_app);
  if (!well) {
    // The phone comes near again, which ends all doubts of the app.
    phone_connect(false);
    phone_connect(true);
    run(9000);
    phone_ready(&g_app, 0);
    run(5000);
  }
  now();
  now();
  bool under_way = s_walk.state == PHONE_RECORDS || s_walk.state == PHONE_PAUSED;
  CHECK(!!walk_shown() == under_way, "day %d: state %d", day, s_walk.state);
  if (walk_shown()) CHECK(walk_shown()->paused == (s_walk.state == PHONE_PAUSED) && !walk_shown()->old, "day %d: %d", day, s_walk.state);
  CHECK(!phone_plan() || !strcmp(followed(), "To the hut"), "day %d: follows %s, and not %s", day, followed(), s_plan);
  if (phone_plan()) phone_follow();
  run(3000);
  if (s_walk.route) READS(followed(), s_plan);
  else CHECK(!walk_following() || !strcmp(followed(), "To the hut") || s_walk.state == PHONE_STOPPED, "day %d follows %s", day, followed());
  CHECK(!phone_plan(), "day %d", day);
}

int main(void) {
  g_free = 1 << 24;
  s_left = mmap(NULL, KEYS * sizeof *s_left, PROT_READ | PROT_WRITE, MAP_SHARED | MAP_ANONYMOUS, -1, 0);
  // Each finds in flash what the day before has left.
  for (s_day = 0; s_day < 400; s_day++) opens(any_day);
  return DONE();
}
