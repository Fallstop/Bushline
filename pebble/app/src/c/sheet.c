#include "sheet.h"
#include "app.h"
#include "common/words.h"
#include "compass.h"
#include "daylight.h"
#include "keep.h"
#include "map_screen.h"
#include "marks.h"
#include "phone.h"
#include "places.h"
#include "record.h"
#include "routes.h"
#include "ui.h"
#include "walk.h"
#include "where.h"

#define FAR_ENOUGH 200  // metres walked, for a way back to be worth asking for

// What is under way.
enum { ALWAYS = 1, FOLLOWING = 2, FREE = 4, RECORDING = 8, PAUSED = 16, IDLE = 32, GONE_FAR = 64, STRAYED = 128 };

typedef struct {
  const char *title;
  void (*note)(char *to, int room);  // may be NULL
  void (*go)(void);
  uint8_t when;                      // any of those
} Item;

static struct {
  List *list;
  uint8_t now;  // what was under way when the menu opened
  bool sure;    // to stop following at the next press
  const WalkShown *walk;
  const char *plan;  // the route that is not followed
} s;

// Back to the map, to see it done.
static void leave(void) { window_stack_pop(true); }

static uint8_t under_way(void);
static void record(void) {
  // The app may only now have told of a walk that the phone records.
  if (under_way() & IDLE) walk_record();
  leave();
}
// As the row says, whatever has become of the phone's walk since the menu opened.
static void pause_walk(void) {
  walk_shown_pause(!(s.now & PAUSED));
  leave();
}
static void follow_plan(void) {
  phone_follow();
  leave();
}
static void stop_following(void) {
  if (s.sure) {
    walk_stop_following();
    leave();
    return;
  }
  s.sure = true;
  list_reload(s.list);
}
static void turn_round(void) {
  walk_turn_round();
  map_screen_here();
}
static void go_back(void) {
  route_preview(ROUTE_BACK | s.walk->by, s.walk->started, 0, 0, NULL);
}
static void compass(void) { compass_push(NULL, 0, 0); }
static void heading_up(void) {
  g_settings.heading_up = !g_settings.heading_up;
  settings_save();
  leave();
}

// Where we are, and how high, or how far that is to be trusted.
static void here_note(char *to, int room) {
  if (!here_known()) return;
  char more[WORDS_ROOM];
  words_sheet(to, room, g_here.fix.e, g_here.fix.n);
  if (here_doubt(more, sizeof more)) place_join(to, room, more);
  else if (g_here.fix.height != NO_HEIGHT) place_join(to, room, words_height(more, sizeof more, g_here.fix.height));
}
static void up_note(char *to, int room) { snprintf(to, room, g_settings.heading_up ? "Your way is up" : "North is up"); }
static void recording_note(char *to, int room) { words_distance(to, room, s.walk->metres); }
static void plan_note(char *to, int room) { strcpy(to, s.plan); }
static void ahead_note(char *to, int room) {
  if (walk_following()) words_distance_coarse(to, room, walk_state()->left);
}
static void marks_note(char *to, int room) {
  if (marks_count()) snprintf(to, room, "%d", marks_count());
}
static void stop_note(char *to, int room) {
  if (s.sure) snprintf(to, room, "Select again to stop");
}

// What is asked for on the way comes first, then what is near, then what is set once.
// What ends a thing is last, but a walk is paused to be ended.
static const Item ITEMS[] = {
  { "Planned route", plan_note, follow_plan, STRAYED },
  { "Still to come", ahead_note, ahead_push, FOLLOWING },
  { "Pause", recording_note, pause_walk, RECORDING },
  { "Carry on", recording_note, pause_walk, PAUSED },
  { "End walk", recording_note, record_end, PAUSED },
  { "Way back", NULL, go_back, GONE_FAR },
  { "Where am I", here_note, where_push, ALWAYS },
  { "Huts near here", NULL, places_near, ALWAYS },
  { "Record a walk", NULL, record, IDLE },
  { "Daylight", NULL, daylight_push, ALWAYS },
  { "Compass", NULL, compass, ALWAYS },
  { "Marks", marks_note, marks_push, ALWAYS },
  { "Turn round", NULL, turn_round, FOLLOWING },
  { "Walks near here", NULL, walks_near, ALWAYS },
  { "Routes and walks", NULL, routes_push, ALWAYS },
  { "Find a place", NULL, find_place, ALWAYS },
  { "Offline map", keep_note, keep_push, ALWAYS },
  { "Look ahead", NULL, map_screen_look, FOLLOWING },
  { "Move the map", NULL, map_screen_look, FREE },
  { "Turn the map", up_note, heading_up, ALWAYS },
  { "Stop following", stop_note, stop_following, FOLLOWING },
  { "End walk", recording_note, record_end, RECORDING },
};

static uint8_t under_way(void) {
  uint8_t now = ALWAYS | (walk_following() ? FOLLOWING : FREE);
  if ((s.plan = phone_plan())) now |= STRAYED;
  s.walk = walk_shown();
  if (!s.walk || s.walk->old) return now | IDLE;
  if (s.walk->metres > FAR_ENOUGH) now |= GONE_FAR;
  return now | (s.walk->paused ? PAUSED : RECORDING);
}

// The row that is `i` from the top, which is left at how many more there are not.
static const Item *item(int *i) {
  const Item *it = ITEMS;
  for (; it < ITEMS + ARRAY_LENGTH(ITEMS); it++) {
    if (it->when & s.now && !(*i)--) break;
  }
  return it;
}

static int count(void *context) {
  int i = INT16_MAX;
  item(&i);
  return INT16_MAX - i;
}
static void row(void *context, int i, ListRow *row) {
  const Item *it = item(&i);
  strcpy(row->title, it->title);
  if (it->note) it->note(row->note, sizeof row->note);
  row->warn = s.sure && it->go == stop_following;
}
static void pick(void *context, int i) { item(&i)->go(); }
static void closed(void *context) { s.list = NULL; }

void sheet_push(void) {
  static const ListSource SOURCE = { .count = count, .row = row, .pick = pick, .closed = closed };
  if (s.list) return;
  s.now = under_way();
  s.sure = false;
  s.list = list_push(&SOURCE, NULL);
}
