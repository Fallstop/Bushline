// The app's phone.c beside Bushline on the phone (link/bushline.h): what the wrist shows, says, asks for and
// follows, whatever becomes of the walk, the route or the app.
#include "link/bushline.h"

// --- What can come

static void steered(void) {
  records(PHONE_RECORDS, 4321);
  start();
  const WalkShown *walk = walk_shown();
  CHECK(walk && walk->by == BY_APP && !walk->paused && !walk->old, "it is shown");
  SAME(walk->metres, 4321);
  SAME(walk->started, STARTED);
  SAID("");
  walk_shown_pause(true);
  run(1000);
  SAID("Paused");
  CHECK(walk_shown()->paused && s_walk.state == PHONE_PAUSED, "paused");
  s_walk.metres += 12;
  now();
  walk_shown_pause(false);
  run(1000);
  SAID("Recording");
  // A word of the walk crosses the question, and is no answer to it.
  walk_shown_pause(true);
  tell_walk(0);
  run(1);
  CHECK(!walk_shown()->paused, "not yet");
  run(1000);
  SAID("Paused");
  // Asked for what is so already, it says that it is so.
  walk_shown_pause(true);
  run(1000);
  SAID("Paused");
  records(PHONE_RECORDS, 4400);
  now();
  SAID("");
  records(PHONE_PAUSED, 4400);
  now();
  SAID("Paused on the phone");
  s_refuses = true;
  phone_do(PHONE_END);
  run(1000);
  SAID("Do that on the phone!");
  CHECK(walk_shown() && walk_shown()->paused, "it goes on");
  s_refuses = false;
  phone_do(PHONE_END);
  run(1000);
  SAID("Walk kept");
  CHECK(!walk_shown(), "it is over");
  CHECK(!g_script.asked[ASK_PHONE], "the script has nothing to do with it");
  // It ended on the phone, and another began there, as the walker pressed.
  records(PHONE_RECORDS, 0);
  now();
  s_walk.started += 100;
  walk_shown_pause(true);
  run(8000);
  SAID("");
  CHECK(walk_shown()->started == STARTED + 100 && !walk_shown()->paused, "nobody asked that of this walk");
  records(PHONE_STOPPED, 0);
  s_walk.started += 100;
  walk_shown_pause(true);
  run(8000);
  SAID("Phone stopped recording!");
}

// The menu is open with its "Pause", and there is no such walk any more. The app has answered all the same.
static void steers_nothing(void) {
  records(PHONE_RECORDS, 10);
  start();
  records(PHONE_IDLE, 0);
  now();
  walk_shown_pause(true);
  run(8000);
  SAID("");
  CHECK(link_app(), "it is there");
}

static void paused_before(void) {
  records(PHONE_PAUSED, 100);
  start();
  CHECK(walk_shown()->paused, "it is");
  SAID("");
}

static void own_walk_first(void) {
  start();
  walk_record();
  s_said[0] = 0;
  records(PHONE_RECORDS, 100);
  now();
  CHECK(!walk_shown()->by, "the watch's own");
  records(PHONE_PAUSED, 200);
  now();
  SAID("");
  walk_shown_pause(true);
  CHECK(walk_paused() && g_app.asked[ASK_PHONE] == 0, "its own is paused");
  walk_end_recording();
  CHECK(walk_shown()->by && walk_shown()->paused, "and then the phone's");
}

// --- Its route

static void plan_comes(void) {
  records(PHONE_RECORDS, 10);
  follows(7, "Rakiura Track");
  start();
  READS(followed(), "Rakiura Track");
  CHECK(!phone_plan() && s_spared == 1, "there is nothing to go back to");
  SAID("");
  follows(8, "Rakiura Track, turned round");
  now();
  READS(followed(), "Rakiura Track, turned round");
  int asked = g_app.asked[ASK_ROUTE];
  for (int i = 0; i < 5; i++) now();
  SAME(g_app.asked[ASK_ROUTE], asked);
}
static void plan_goes(void) {
  records(PHONE_RECORDS, 10);
  phone_open(SCRIPT, APP);
  init();
  READS(followed(), "Rakiura Track, turned round");
  CHECK(!walk_shown() && !phone_plan(), "nobody has spoken yet");
  run(2000);
  READS(followed(), "");
  SAME(g_app.asked[ASK_ROUTE], 0);
}
static void plan_comes_back(void) {
  follows(8, "Rakiura Track, turned round");
  start();
  READS(followed(), "Rakiura Track, turned round");
}
static void side_trip(void) {
  records(PHONE_RECORDS, 10);
  follows(7, "Rakiura Track");
  start();
  pick("To the hut");
  READS(phone_plan(), "Rakiura Track");
  now();
  READS(followed(), "To the hut");
  // Another on the phone is only named.
  follows(9, "Dusky Track");
  now();
  READS(followed(), "To the hut");
  READS(phone_plan(), "Dusky Track");
}
static void side_trip_goes_on(void) {
  records(PHONE_RECORDS, 10);
  follows(9, "Dusky Track");
  start();
  SAME(g_app.asked[ASK_ROUTE], 0);
  READS(followed(), "To the hut");
  READS(phone_plan(), "Dusky Track");
  phone_follow();
  run(1000);
  READS(followed(), "Dusky Track");
  CHECK(!phone_plan(), "it is back on it");
  // The walker stops, and may take it up again.
  walk_stop_following();
  now();
  READS(followed(), "");
  READS(phone_plan(), "Dusky Track");
  pick("To the hut");
  follows(0, NULL);
  now();
  READS(followed(), "To the hut");
  CHECK(!phone_plan(), "the phone has none");
  // There is no signal for this in the phone's app.
  follows(10, "Milford Track");
  s_walk.route = 11;
  now();
  s_walk.route = 10;
  phone_follow();
  run(1000);
  CHECK(!strcmp(followed(), "To the hut") && !strcmp(s_said, "Not found!"), "%s, %s", followed(), s_said);
}
// A route has the same number whenever it is followed. On another walk it is another matter.
static void same_route_again(void) {
  records(PHONE_RECORDS, 10);
  follows(7, "Rakiura Track");
  start();
  s_follow.memory.arrived = true;
  records(PHONE_IDLE, 0);
  follows(0, NULL);
  now();
  records(PHONE_RECORDS, 0);
  s_walk.started += 100;
  follows(7, "Rakiura Track");
  now();
  READS(followed(), "Rakiura Track");
  CHECK(!walk_state()->memory.arrived, "from its start");
  walk_stop_following();
}
static void same_route_next_day(void) {
  records(PHONE_RECORDS, 10);
  s_walk.started += 86400;
  follows(7, "Rakiura Track");
  start();
  READS(followed(), "Rakiura Track");
}
static void plan_changes_on_its_way(void) {
  follows(7, "Rakiura Track");
  g_app_hears = hears;
  start();
  follows(8, "Dusky Track");
  tell_walk(0);
  run(60);
  follows(9, "Milford Track");
  tell_walk(0);
  run(3000);
  READS(followed(), "Milford Track");
}
static void back_came(void *context, const uint8_t *body, int length, const char *trouble) { *(bool *)context = !trouble; }
static void other_answers(void) {
  follows(7, "Rakiura Track");
  start();
  // The answer to an older question.
  g_app.mute = true;
  uint8_t late[1000] = { ROUTE_PHONE, 7 };
  int length = 5 + route(late + 5, s_plan);
  follows(8, "Dusky Track");
  now();
  g_app.mute = false;
  phone_says(&g_app, 0, TELL_ROUTE, late, length);
  run(1000);
  READS(followed(), "Dusky Track");
  // The walker waits for a way back meanwhile.
  g_app.answers |= 1u << (ROUTE_BIT + ROUTE_BACK);
  phone_ready(&g_app, 0);
  run(1);
  bool came = false;
  ask(ASK_ROUTE | BY_APP, (uint8_t[5]) { ROUTE_BACK }, 5, back_came, &came);
  follows(9, "Milford Track");
  now();
  CHECK(came, "the way back");
  now();
  READS(followed(), "Milford Track");
  // It asks for that while the phone's is on its way, and then takes it, with the phone's asked for or not.
  for (int planned = 0; planned < 2; planned++) {
    if (planned) phone_follow();
    else follows(20, "Kepler Track"), tell_walk(0), run(1);
    ask(ASK_ROUTE | BY_APP, (uint8_t[5]) { ROUTE_BACK }, 5, back_came, &came);
    run(1000);
    if (planned) pick("Way back"), follows(21, "Hollyford Track");
    now();
    now();
    READS(followed(), planned ? "Way back" : "Kepler Track");
  }
  READS(phone_plan(), "Hollyford Track");
}
static void not_to_be_had(void) {
  follows(7, "Rakiura Track");
  s_lost = true;
  start();
  for (int i = 0; i < 5; i++) now();
  CHECK(g_app.asked[ASK_ROUTE] == 1 && !walk_following(), "asked for once, not %d times", g_app.asked[ASK_ROUTE]);
  SAID("");
  READS(phone_plan(), "");
  // It may be when the app has been away, and so may another.
  s_lost = false;
  phone_connect(false);
  phone_connect(true);
  run(4000);
  READS(followed(), "Rakiura Track");
  s_lost = true;
  follows(8, "Dusky Track");
  now();
  s_lost = false;
  follows(9, "Milford Track");
  now();
  READS(followed(), "Milford Track");
}
static void no_room(void) {
  follows(7, "Rakiura Track");
  s_spoilt = true;
  start();
  READS(followed(), "");
  SAID("No room to follow it!");
  READS(phone_plan(), "Rakiura Track");
}

// --- It stops, or goes

static void stops_by_itself(void) {
  records(PHONE_RECORDS, 500);
  follows(7, "Rakiura Track");
  start();
  records(PHONE_STOPPED, 500);
  follows(0, NULL);
  now();
  now();
  SAID("Phone stopped recording!");
  CHECK(!walk_shown(), "it is not under way");
  READS(followed(), "Rakiura Track");
}
static void stopped_before(void) {
  records(PHONE_STOPPED, 500);
  start();
  SAID("");
  READS(followed(), "Rakiura Track");
  // Its own screen has carried on, and it happens again.
  records(PHONE_RECORDS, 600);
  now();
  CHECK(walk_shown(), "it goes on");
  records(PHONE_STOPPED, 600);
  now();
  SAID("Phone stopped recording!");
  records(PHONE_IDLE, 0);
  now();
  READS(followed(), "");
}

static void app_goes(void) {
  records(PHONE_RECORDS, 500);
  start();
  int asked = g_app.asked[ASK_PHONE];
  minute();
  run(1000);
  SAME(g_app.asked[ASK_PHONE], asked);
  // Nobody says that it is dead. The watch asks when it has heard nothing for a while.
  run(40000);
  CHECK(!walk_shown()->old, "as far as anybody knows");
  phone_dies(&g_app);
  uint32_t last = time(NULL) - 41;
  minute();
  run(8000);
  NEAR(walk_shown()->old, last, 2);
  SAID("");
  walk_shown_pause(true);
  SAID("The phone did not answer!");
  // Android starts it again when it is asked something, and it says what became of the walk.
  records(PHONE_STOPPED, 500);
  phone_starts(&g_app);
  run(1000);
  CHECK(!walk_shown(), "it is told");
  SAID("Phone stopped recording!");
  records(PHONE_RECORDS, 0);
  s_walk.started += 5000;
  now();
  phone_connect(false);
  CHECK(walk_shown()->old, "no phone at all");
  run(100);
  walk_shown_pause(true);
  run(8000);
  SAID("This needs the phone!");
  phone_connect(true);
  run(4000);
  CHECK(!walk_shown()->old, "and back");
}

// It is slow once, and then has nothing new to say.
static void app_is_slow(void) {
  records(PHONE_PAUSED, 500);
  start();
  run(40000);
  g_app.mute = true;
  minute();
  run(8000);
  CHECK(walk_shown()->old, "it owes a word");
  g_app.mute = false;
  minute();
  run(1000);
  CHECK(!walk_shown()->old && walk_shown()->paused, "it is there");
}

// The bytes that the phone's app has in its tests too.
static void golden(void) {
  records(PHONE_RECORDS, 4321);
  s_walk.started = 1766900000;
  follows(0x12345678, "Rakiura Track");
  uint8_t bytes[14];
  SAME(phone_golden("the phone records and follows a route", TELL_PHONE | BY_APP, bytes), sizeof bytes);
  CHECK(!memcmp(&s_walk, bytes, sizeof bytes), "the phone's word");
  start();
  CHECK(walk_shown()->metres == 4321 && walk_shown()->started == 1766900000, "what it means");
  phone_do(PHONE_PAUSE);
  CHECK(phone_golden("pause the phone's walk", ASK_PHONE | BY_APP, bytes) == 5 && g_sent.type == (ASK_PHONE | BY_APP), "of 5 bytes");
  CHECK(g_sent.length == 5 && !memcmp(g_sent.body, bytes, 5), "the watch's");
  SAME(phone_golden("only on the phone", TELL_SORRY | BY_APP, bytes), 2);
  phone_says(&g_app, 0, TELL_SORRY, bytes, 2);
  run(1);
  SAID("Do that on the phone!");
}

int main(void) {
  static void (*const CASES[][3])(void) = {
    { steered }, { steers_nothing }, { paused_before }, { own_walk_first }, { plan_comes, plan_goes, plan_comes_back }, { side_trip, side_trip_goes_on },
    { same_route_again, same_route_next_day }, { plan_changes_on_its_way }, { other_answers }, { not_to_be_had }, { no_room },
    { stops_by_itself, stopped_before }, { app_goes }, { app_is_slow }, { golden },
  };
  g_free = 1 << 24;
  s_left = mmap(NULL, KEYS * sizeof *s_left, PROT_READ | PROT_WRITE, MAP_SHARED | MAP_ANONYMOUS, -1, 0);
  for (int i = 0; i < (int)ARRAY_LENGTH(CASES); i++) {
    memset(s_left, 0, KEYS * sizeof *s_left);
    for (int k = 0; k < 3; k++) if (CASES[i][k]) opens(CASES[i][k]);
  }
  return DONE();
}
