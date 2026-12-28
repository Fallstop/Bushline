// The rows of the app's menu, sheet.c, by what is under way on the wrist and on the phone.
#include "check.h"
#include "pebble.h"
#pragma GCC diagnostic ignored "-Wunused-parameter"

typedef struct { void *load; } WindowHandlers;
typedef void *GFont, *LayerUpdateProc, *ClickConfigProvider;
typedef struct Window Window;
typedef int GTextAlignment;
void window_stack_pop(bool animated);
#include "../app/src/c/sheet.c"

Here g_here;
Settings g_settings;
static const ListSource *s_menu;
static WalkShown s_walk;
static bool s_under_way, s_follows;
static const char *s_plan;
static char s_did[100];  // what a press led to
static void did(const char *what) { strcat(s_did, what); }

List *list_push(const ListSource *source, void *context) {
  s_menu = source;
  return NULL;
}
void list_reload(List *list) {}
void window_stack_pop(bool animated) { did(" and back"); }
const WalkShown *walk_shown(void) { return s_under_way ? &s_walk : NULL; }
const char *phone_plan(void) { return s_plan; }
void phone_follow(void) { did("the plan"); }
void walk_shown_pause(bool pause) { did(pause ? "pause" : "carry on"); }
void walk_record(void) { did("record"); }
void walk_stop_following(void) { did("stop"); }
void walk_turn_round(void) {}
bool walk_following(void) { return s_follows; }
const Follow *walk_state(void) {
  static const Follow FOLLOW = { .left = 1200 };
  return &FOLLOW;
}
void route_preview(uint8_t from, uint32_t id, int32_t e, int32_t n, const char *name) {
  snprintf(s_did, sizeof s_did, "route %x of %u", from, (unsigned)id);
}
void record_end(void) { did("end"); }
bool here_known(void) { return false; }
bool here_doubt(char *to, int room) { return false; }
char *here_to(char *to, int room, int32_t e, int32_t n) { return to; }
void place_join(char *to, int room, const char *more) {}
void settings_save(void) {}
void map_screen_here(void) {}
void map_screen_look(void) {}
void ahead_push(void) {}
void where_push(void) {}
void places_near(void) {}
void walks_near(void) {}
void routes_push(void) {}
void find_place(void) {}
void daylight_push(void) {}
void marks_push(void) {}
void keep_push(void) {}
int marks_count(void) { return 0; }
void keep_note(char *to, int room) {}
void compass_push(const char *name, int32_t e, int32_t n) {}

// Opens the menu. Its rows, less those that are always there.
static const char *menu(void) {
  static const char *const SAME_ALWAYS[] = { "Where am I", "Huts near here", "Daylight", "Compass", "Marks", "Walks near here",
    "Routes and walks", "Find a place", "Offline map", "Turn the map" };
  static char rows[600];
  rows[0] = 0;
  unsigned always = 0;
  sheet_push();
  for (int i = 0; i < s_menu->count(NULL); i++) {
    ListRow row = { 0 };
    s_menu->row(NULL, i, &row);
    bool usual = false;
    for (unsigned k = 0; k < ARRAY_LENGTH(SAME_ALWAYS); k++) usual |= !strcmp(row.title, SAME_ALWAYS[k]);
    always += usual;
    if (usual) continue;
    strcat(strcat(rows, rows[0] ? "; " : ""), row.title);
    if (row.note[0]) strcat(strcat(rows, ", "), row.note);
  }
  SAME(always, ARRAY_LENGTH(SAME_ALWAYS));
  return rows;
}

// What comes of the row with this title.
static const char *press(const char *title) {
  s_did[0] = 0;
  for (int i = 0; i < s_menu->count(NULL); i++) {
    ListRow row = { 0 };
    s_menu->row(NULL, i, &row);
    if (strcmp(row.title, title)) continue;
    s_menu->pick(NULL, i);
    return s_did;
  }
  return "no such row";
}

int main(void) {
  READS(menu(), "Record a walk; Move the map");
  READS(press("Record a walk"), "record and back");

  // The same rows for a walk of the watch's own and one of the phone's.
  for (int by = 0; by <= BY_APP; by += BY_APP) {
    s_under_way = true;
    s_walk = (WalkShown) { .by = by, .started = 77, .metres = 150 };
    READS(menu(), "Pause, 150 m; Move the map; End walk, 150 m");
    READS(press("Pause"), "pause and back");
    READS(press("Record a walk"), "no such row");
    s_walk.metres = 4300;
    READS(menu(), "Pause, 4.30 km; Way back; Move the map; End walk, 4.30 km");
    READS(press("Way back"), by ? "route 43 of 77" : "route 3 of 77");
    s_walk.paused = true;
    READS(menu(), "Carry on, 4.30 km; End walk, 4.30 km; Way back; Move the map");
    // It goes on by the phone's doing, and then the walker presses.
    s_walk.paused = false;
    READS(press("Carry on"), "carry on and back");
    READS(press("End walk"), "end");
  }

  // The app has gone: what it said last is no walk to steer.
  s_walk.old = 1700000000;
  READS(menu(), "Record a walk; Move the map");
  READS(press("Record a walk"), "record and back");
  // Or it comes only now, with a walk.
  s_under_way = false;
  menu();
  s_walk.old = 0;
  s_under_way = true;
  READS(press("Record a walk"), " and back");

  // The phone's route comes first when another or none is followed here.
  s_plan = "Rakiura Track";
  READS(menu(), "Planned route, Rakiura Track; Pause, 4.30 km; Way back; Move the map; End walk, 4.30 km");
  READS(press("Planned route"), "the plan and back");
  s_follows = true;
  READS(menu(), "Planned route, Rakiura Track; Still to come, 1.20 km; Pause, 4.30 km; Way back; Turn round; Look ahead; Stop following; End walk, 4.30 km");
  s_plan = NULL;
  s_under_way = false;
  READS(menu(), "Still to come, 1.20 km; Record a walk; Turn round; Look ahead; Stop following");
  // Its name is not known yet.
  s_plan = "";
  s_follows = false;
  READS(menu(), "Planned route; Record a walk; Move the map");
  READS(press("Stop following"), "no such row");
  return DONE();
}
