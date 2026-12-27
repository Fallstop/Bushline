#include "app.h"
#include "common/words.h"
#include "compass.h"
#include "map_screen.h"
#include "marks.h"
#include "record.h"
#include "routes.h"
#include "ui.h"
#include "walk.h"

// The marks, what can be done with one, and names to choose from.

#define NEAR_ENOUGH 20  // metres, to be standing on one
#define SPOKEN 64
#define TITLE (MARK_NAME + 2)

static List *s_marks_list, *s_one_list, *s_names_list;
static int s_mark;
static char s_title[TITLE];
static bool s_sure;    // to be removed at the next press
static bool s_no_voice;
static DictationSession *s_session;

static void where_is(const Mark *mark, char *to, int room) {
  if (!here_known() || here_stale()) {
    words_age(to, room, time(NULL) - mark->time);
    return;
  }
  int32_t de = mark->e - g_here.fix.e, dn = mark->n - g_here.fix.n;
  uint32_t away = geo_length(de, dn), rough = g_here.fix.accuracy;
  char far[WORDS_ROOM], rise[WORDS_ROOM];
  if (away <= NEAR_ENOUGH || away <= rough) {
    snprintf(to, room, rough > WALK_ROUGH ? "Within %s" : "You are here", words_distance_coarse(far, sizeof far, away + rough));
    return;
  }
  int n = snprintf(to, room, "%s %s", words_distance(far, sizeof far, away), words_point(geo_bearing(de, dn)));
  if (here_doubt(far, sizeof far)) {
    snprintf(to + n, room - n, ", %s", far);
    return;
  }
  int up = mark->height - g_here.fix.height;
  if (mark->height == NO_HEIGHT || g_here.fix.height == NO_HEIGHT || abs(up) < 10) return;
  snprintf(to + n, room - n, ", %s %s", words_height(rise, sizeof rise, abs(up)), up > 0 ? "up" : "down");
}

static void set_title(void) { marks_name(marks_get(s_mark), s_title, sizeof s_title); }

// --- Names

static const char *const READY[] = { "Camp", "Car", "Junction", "River crossing", "Water", "View" };

static int spoken_row(void) { return !s_no_voice && link_state() == LINK_THERE; }

static void name_it(const char *name) {
  marks_rename(s_mark, name);
  set_title();
  // What listens may still be on top.
  if (s_names_list) window_stack_remove(list_window(s_names_list), true);
}

static void spoken(DictationSession *session, DictationSessionStatus status, char *text, void *context) {
  if (status != DictationSessionStatusSuccess || !text) return;
  int n = strlen(text);
  if (n && text[n - 1] == '.') text[n - 1] = 0;
  if (text[0]) name_it(text);
}

static int names_count(void *context) { return ARRAY_LENGTH(READY) + spoken_row(); }
static void names_row(void *context, int i, ListRow *row) {
  i -= spoken_row();
  strcpy(row->title, i < 0 ? "Say a name" : READY[i]);
}
static void names_pick(void *context, int i) {
  i -= spoken_row();
  if (i >= 0) {
    name_it(READY[i]);
    return;
  }
  if (!s_session) s_session = dictation_session_create(SPOKEN, spoken, NULL);
  if (s_session && dictation_session_start(s_session) == DictationSessionStatusSuccess) return;
  s_no_voice = true;
  list_reload(s_names_list);
}
static void names_closed(void *context) {
  s_names_list = NULL;
  dictation_session_destroy(s_session);
  s_session = NULL;
}

static void names_push(void) {
  static const ListSource SOURCE = { .title = "Name it", .count = names_count, .row = names_row, .pick = names_pick, .closed = names_closed };
  s_no_voice = false;
  s_names_list = list_push(&SOURCE, NULL);
}

// --- One mark

enum { WALK_THERE, POINT, ON_MAP, NAME, REMOVE, ACTIONS };

static int one_count(void *context) { return ACTIONS; }
static void one_row(void *context, int i, ListRow *row) {
  static const char *const WORDS[ACTIONS] = { "Walk there", "Point the way", "On the map", "Name it", "Remove" };
  strcpy(row->title, WORDS[i]);
  if (i <= ON_MAP) where_is(marks_get(s_mark), row->note, sizeof row->note);
  if (i == NAME) strcpy(row->note, marks_get(s_mark)->name);
  if (i == REMOVE && s_sure) {
    strcpy(row->note, "Press again to remove it");
    row->warn = true;
  }
}
static void one_pick(void *context, int i) {
  const Mark *mark = marks_get(s_mark);
  bool sure = s_sure;
  s_sure = false;
  switch (i) {
    case WALK_THERE: route_preview(ROUTE_TRACKS, 0, mark->e, mark->n, s_title); break;
    case POINT: compass_push(s_title, mark->e, mark->n); break;
    case ON_MAP: map_screen_show(mark->e, mark->n, s_title); break;
    case NAME: names_push(); break;
    case REMOVE:
      if (sure) {
        marks_remove(s_mark);
        if (s_marks_list) list_reload(s_marks_list);
        window_stack_pop(true);
        return;
      }
      s_sure = true;
      list_reload(s_one_list);
  }
}
static void one_closed(void *context) { s_one_list = NULL; }

static void one_push(int i) {
  static const ListSource SOURCE = { .title = s_title, .count = one_count, .row = one_row, .pick = one_pick, .closed = one_closed };
  s_mark = i;
  s_sure = false;
  set_title();
  s_one_list = list_push(&SOURCE, NULL);
}

// --- All of them

static int all_count(void *context) { return marks_count(); }
static void all_row(void *context, int i, ListRow *row) {
  marks_name(marks_get(i), row->title, sizeof row->title);
  where_is(marks_get(i), row->note, sizeof row->note);
}
static void all_pick(void *context, int i) { one_push(i); }
static const char *all_empty(void *context) { return "Hold the middle button on the map to add one"; }

static void on_event(void *context, const Event *event) {
  if (event->kind != EVENT_FIX) return;
  list_reload(s_marks_list);
  if (s_one_list) list_reload(s_one_list);
}
static void all_closed(void *context) {
  app_unlisten(&s_marks_list);
  s_marks_list = NULL;
}

void marks_push(void) {
  static const ListSource SOURCE = { .title = "Marks", .count = all_count, .row = all_row, .pick = all_pick, .closed = all_closed, .empty = all_empty };
  s_marks_list = list_push(&SOURCE, NULL);
  if (s_marks_list) app_listen(on_event, &s_marks_list);
}
