// The app's places.c and preview.c beside a phone whose Bushline has a Library, and whose script has what that
// lacks (link/library.h): the two lists as one, whose route is whose, and a route that the phone shows.
#include "link/library.h"

static void shelves(void) {
  add(&s_library, KIND_ROUTE, 900, "Kepler 1");
  add(&s_library, KIND_RECORDED, 500, "Friday");
  add(&s_library, KIND_ROUTE, 901, "Dusky");
  add(&s_library, KIND_RECORDED, 300, "Wednesday");
}

// --- The list

static void the_script_alone(void) {
  begin(false);
  routes_push();
  run(500);
  READS(seen(), "Add a GPX file in Bushline's settings on the phone");
  back();
  add(&s_script, KIND_ROUTE, 7, "A file");
  add(&s_script, KIND_RECORDED, 600, "Saturday");
  add(&s_script, KIND_RECORDED, 400, "Thursday");
  s_script.has[2].given = true;
  routes_push();
  READS(seen(), "Looking");
  run(500);
  READS(seen(), ">A file; Saturday; Thursday");
  SAME(s_beside, 0);
  press(BUTTON_ID_DOWN);
  press(BUTTON_ID_SELECT);
  READS(seen(), "Saturday; Finding the way");
  run(500);
  press(BUTTON_ID_SELECT);
  READS(followed(), "Saturday");
  SAME(s_told, 600);
}

static void both(void) {
  shelves();
  add(&s_script, KIND_ROUTE, 7, "A file");
  add(&s_script, KIND_ROUTE, 8, "Another");
  add(&s_script, KIND_RECORDED, 600, "Saturday");
  add(&s_script, KIND_RECORDED, 500, "Friday, by the script");
  add(&s_script, KIND_RECORDED, 400, "Thursday");
  add(&s_script, KIND_RECORDED, 300, "Wednesday, by the script");
  add(&s_script, KIND_RECORDED, 200, "Tuesday");
  s_script.has[5].given = true;
  begin(true);
  g_script.answer = 400;
  routes_push();
  run(250);
  READS(seen(), ">Kepler 1; Friday; Dusky; Wednesday");
  press(BUTTON_ID_DOWN);
  press(BUTTON_ID_SELECT);
  // What comes meanwhile takes its place in the list, and the row that was chosen is still that.
  run(1000);
  SAME(s_gave, 500);
  back();
  READS(seen(), "A file; Another; Saturday; Kepler 1; >Friday; Thursday; Dusky; Wednesday; Tuesday");
  SAME(s_beside, 1);
  press(BUTTON_ID_DOWN);
  press(BUTTON_ID_SELECT);
  run(1000);
  SAME(s_told, 400);
  press(BUTTON_ID_SELECT);
  READS(followed(), "Thursday");

  // The script is the first to answer.
  g_script.answer = 40;
  g_app.answer = 700;
  routes_push();
  run(500);
  READS(seen(), ">A file; Another; Saturday; Friday, by the script; Thursday; Tuesday");
  press(BUTTON_ID_DOWN), press(BUTTON_ID_DOWN), press(BUTTON_ID_DOWN);
  run(1000);
  READS(seen(), "A file; Another; Saturday; Kepler 1; >Friday; Thursday; Dusky; Wednesday; Tuesday");
}

static void nothing_yet(void) {
  begin(true);
  g_script.answer = 400;
  routes_push();
  run(300);
  READS(seen(), "Looking");
  run(500);
  READS(seen(), "Save a route in Bushline on the phone");
}

static void bushline_goes(void) {
  shelves();
  add(&s_script, KIND_RECORDED, 600, "Saturday");
  add(&s_script, KIND_RECORDED, 500, "Friday, by the script");
  s_script.has[1].given = true;
  begin(true);
  g_app.mute = true;
  routes_push();
  run(1000);
  READS(seen(), ">Saturday");
  run(6500);
  READS(seen(), ">Saturday; Friday, by the script");
  // It was only slow, and says something else.
  g_app.mute = false;
  tell_walk(0);
  run(1000);
  READS(seen(), ">Saturday; Kepler 1; Friday; Dusky; Wednesday");
  // It dies, and one of its routes is asked for. The list is then the script's.
  press(BUTTON_ID_DOWN);
  phone_dies(&g_app);
  press(BUTTON_ID_SELECT);
  run(9000);
  READS(seen(), "Kepler 1; The phone did not answer; Try again");
  back();
  READS(seen(), "Saturday; >Friday, by the script");
  back();

  phone_starts(&g_app);
  run(1000);
  s_shut = true;
  g_script.asked[ASK_LIST] = 0;
  routes_push();
  run(1000);
  READS(seen(), ">Saturday; Friday, by the script");
  for (int i = 0; i < 5; i++) minute(), run(1000);
  CHECK(g_script.asked[ASK_LIST] == 2 && g_app.asked[ASK_LIST] >= 1, "asked %d times", g_script.asked[ASK_LIST]);
}

static void no_room(void) {
  static char names[31][8];
  for (int i = 0; i < 30; i++) {
    sprintf(names[i], "%d", 1000 - i);
    add(&s_library, KIND_RECORDED, 1000 - i, names[i]);
  }
  add(&s_script, KIND_RECORDED, 2000, "New");
  begin(true);
  routes_push();
  run(1000);
  // Thirty at the most, so the oldest is not shown.
  CHECK(!strncmp(seen(), "New; >1000; 999; ", 17) && !strcmp(s_drawn + strlen(s_drawn) - 5, "; 972"), "%s", s_drawn);
  back();
  // There is memory for the first list, and none for the two together.
  s_wide = 59;
  g_script.answer = 300;
  routes_push();
  run(250);
  CHECK(!strncmp(seen(), ">1000; 999; ", 12), "%s", s_drawn);
  long was = g_free;
  g_free = 30 * (16 + 4 + 1 + 59 + 1) + 20;
  run(1000);
  CHECK(!strncmp(seen(), ">1000; 999; ", 12) && !strcmp(s_drawn + strlen(s_drawn) - 5, "; 971"), "%s", s_drawn);
  g_free = 100;
  back();
  g_free = 500;
  routes_push();
  run(1000);
  READS(seen(), ">New");
  back();
  s_script.count = 0;
  routes_push();
  run(1000);
  READS(seen(), "No room for the list");
  g_free = was;
}

// --- The bytes that the app makes of a Library, in its own tests

static void its_own(uint8_t type, const uint8_t *body, int length) {
  uint8_t golden[400];
  if (type == ASK_LIST) phone_says(&g_app, 20, TELL_LIST, golden, phone_golden("the list of a Library", TELL_LIST | BY_APP, golden));
  else if (type == ASK_ROUTE) phone_says(&g_app, 20, TELL_ROUTE, golden, phone_golden("that route", TELL_ROUTE | BY_APP, golden));
  else hears(type, body, length);
}

static void as_the_app_writes_them(void) {
  begin(true);
  g_app_hears = its_own;
  routes_push();
  run(500);
  READS(seen(), ">Kepler 1; Āwhina Hut");
  uint8_t golden[400];
  Reader r = reader(golden, phone_golden("the list of a Library", TELL_LIST | BY_APP, golden));
  Place first, second;
  SAME(read_u8(&r), LIST_YOURS);
  CHECK(read_place(&r, &first) && read_place(&r, &second) && !reader_left(&r), "two places");
  CHECK(first.kind == KIND_ROUTE && second.kind == KIND_RECORDED && first.flags == (PLACE_LINE | BY_APP) && second.flags == first.flags, "of the app");
  CHECK(first.e == 1600000 && first.n == 5461243 && second.id == 1766900000, "%d %d %u", (int)first.e, (int)first.n, (unsigned)second.id);
  READS(first.note, "1.38 km, 20 min");
  READS(second.note, "Sun 28 Dec, 988 m, 3 min");
  press(BUTTON_ID_SELECT);
  run(500);
  press(BUTTON_ID_SELECT);
  READS(followed(), "Kepler 1");
  const Route *route = walk_state()->route;
  RouteSpot from = route_at(route, 0), to = route_at(route, route->metres);
  CHECK(from.e == first.e && from.n == first.n && to.e == 1601580, "from %d %d to %d", (int)from.e, (int)from.n, (int)to.e);
  CHECK(route->metres == 1375 && route->stop_count == 2 && route->mark_count == 1, "%d m, %d stops, %d marks", (int)route->metres, route->stop_count, route->mark_count);
}

// --- A route that the phone shows

static void shows(uint8_t from, uint32_t id, const char *name) {
  uint8_t body[60];
  Writer w = writer(body, sizeof body);
  put_u8(&w, from), put_i32(&w, id), put_str(&w, name);
  phone_says(&g_app, 0, TELL_SHOW, body, w.at - body);
  run(1);
}

static void shown(void) {
  shelves();
  add(&s_script, KIND_WALK, 77, "Hooker Valley Track");
  begin(true);
  uint8_t golden[64];
  phone_says(&g_app, 0, TELL_SHOW, golden, phone_golden("show a saved route", TELL_SHOW | BY_APP, golden));
  run(1);
  READS(seen(), "Kepler 1; Finding the way");
  SAID("a pulse");
  run(500);
  READS(seen(), "Kepler 1; Not found; Try again");
  SAME(s_windows, 1);
  shows(ROUTE_YOURS, 901, "Dusky");
  READS(seen(), "Dusky; Finding the way");
  run(20);
  // Twice, before the first is here.
  shows(ROUTE_YOURS, 901, "Dusky");
  shows(ROUTE_RECORDED, 500, "Friday");
  run(500);
  SAME(s_windows, 1);
  SAME(s_gave, 500);
  // A walk of the guide is the script's to give.
  shows(ROUTE_WALK, 77, "Hooker Valley Track");
  READS(seen(), "Hooker Valley Track; Finding the way");
  run(500);
  SAME(s_told, 77);
  press(BUTTON_ID_SELECT);
  READS(followed(), "Hooker Valley Track");
  SAME(s_windows, 0);

  // Over a list, which is there when it closes.
  routes_push();
  run(500);
  shows(ROUTE_YOURS, 900, "Kepler 1");
  run(500);
  back();
  READS(seen(), ">Kepler 1; Friday; Dusky; Wednesday");
  // While the watch records a walk, that goes on.
  walk_record();
  shows(ROUTE_YOURS, 900, "Kepler 1");
  run(500);
  press(BUTTON_ID_SELECT);
  CHECK(walk_recording() && !walk_paused(), "it records on");
  READS(followed(), "Kepler 1");
  // Cut short on its way.
  phone_says(&g_app, 0, TELL_SHOW, "\1\2\3\4\5\6", 7);
  run(100);
  SAME(s_windows, 0);
}

// The way that the phone follows is on its way when the phone shows another, and comes all the same.
static void shown_and_planned(void) {
  shelves();
  begin(true);
  records(PHONE_RECORDS, 100);
  follows(20, "Rakiura Track");
  tell_walk(0);
  run(50);
  shows(ROUTE_YOURS, 901, "Dusky");
  run(1000);
  SAME(s_gave, 901);
  now();
  READS(followed(), "Rakiura Track");
  press(BUTTON_ID_SELECT);
  READS(followed(), "Dusky");
  READS(phone_plan(), "Rakiura Track");
  // It is followed from flash when the app is opened anew, with nobody on the phone.
}
static void again_from_flash(void) {
  g_app_hears = NULL;
  phone_open(NONE, NONE);
  init();
  READS(followed(), "Dusky");
  records(PHONE_RECORDS, 100);
  follows(20, "Rakiura Track");
  g_app_hears = app_hears;
  g_app = APP;
  phone_starts(&g_app);
  run(3000);
  READS(followed(), "Dusky");
  READS(phone_plan(), "Rakiura Track");
  phone_follow();
  run(1000);
  READS(followed(), "Rakiura Track");
}

// Bushline was there last time, and now there is no phone.
static void no_phone(void) {
  g_app_hears = NULL;
  persist_write_int(98, 1 << ASK_LINE | 1 << (16 + LIST_YOURS));
  phone_open(NONE, NONE);
  init();
  routes_push();
  run(1000);
  READS(seen(), "Looking");
  run(8000);
  READS(seen(), "This needs the phone");
}

int main(void) {
  g_free = 1 << 24;
  s_left = mmap(NULL, KEYS * sizeof *s_left, PROT_READ | PROT_WRITE, MAP_SHARED | MAP_ANONYMOUS, -1, 0);
  void (*const CASES[])(void) = { the_script_alone, both, nothing_yet, bushline_goes, no_room, as_the_app_writes_them, shown, shown_and_planned, again_from_flash, no_phone };
  for (unsigned i = 0; i < ARRAY_LENGTH(CASES); i++) {
    if (CASES[i] != again_from_flash) memset(s_left, 0, KEYS * sizeof *s_left);
    opens(CASES[i]);
  }
  return DONE();
}
