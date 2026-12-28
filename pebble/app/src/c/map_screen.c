#include "map_screen.h"
#include "app.h"
#include "common/labels.h"
#include "fetch.h"
#include "heading.h"
#include "map_look.h"
#include "map_words.h"
#include "marks.h"
#include "panel.h"
#include "places.h"
#include "routes.h"
#include "sheet.h"
#include "ui.h"
#include "walk.h"
#include "where.h"

#define START_LEVEL 1
#define HINT_MS 6000
#define FILL_MS 20         // between tiles, so that a finger is heard
#define PATIENCE_MS 4000   // then what is here of a new level is drawn, enlarged where it is not
#define DRAG 9
#define STEP 60            // pixels a press moves the map
#define COME_BACK 90       // seconds
#define LEAVE 8            // seconds, as long as the warning stays
#define TAUGHT 8           // times the map opens, and then what holding a button does is known

static struct {
  Window *window;
  Look look;
  bool held;       // the picture has its memory
  bool waited;     // long enough for the tiles of a new level
  bool met;        // the map has been seen
  time_t touched, warned;
  AppTimer *fill, *patience, *hint;
  struct { bool down, moved; int16_t x, y, from_x, from_y; } finger;
} s = { .look.ahead = -1 };

static void refresh(void);
static void touched(void);
static void redraw(void) { layer_mark_dirty(window_get_root_layer(s.window)); }

static bool placed(void) { return here_known() || s.look.away; }

bool map_screen_moving(void) { return s.finger.down || s.fill; }

bool map_screen_moved(int32_t *e, int32_t *n) {
  if (!s.look.away) return false;
  *e = s.look.focus_e;
  *n = s.look.focus_n;
  return true;
}

// Where the focus sits: in the middle of the map, or lower to see further ahead.
static int focus_y(void) {
  bool lower = g_settings.heading_up && !s.look.away;
  if (panel_shown()) return lower ? 120 : 98;
  return lower ? 168 : MIDDLE;
}

static int32_t up(void) {
  if (!g_settings.heading_up) return 0;
  int32_t course = here_course();
  int32_t turn = course >= 0 ? course : heading_state() != HEADING_NONE ? heading() : s.look.view.turn;
  // Small turns are the wrist's, not the walker's.
  int32_t by = (turn - s.look.view.turn) & (TRIG_MAX_ANGLE - 1);
  if (by > TRIG_MAX_ANGLE / 2) by = TRIG_MAX_ANGLE - by;
  return by < TRIG_MAX_ANGLE / 72 ? s.look.view.turn : turn;
}

static void place_view(void) {
  if (!s.look.away) {
    s.look.focus_e = g_here.fix.e;
    s.look.focus_n = g_here.fix.n;
  }
  MapView *view = &s.look.view;
  s.look.panel = panel_shown();
  s.look.focus_y = focus_y();
  view->turn = up();
  view->top = 0;
  view->bottom = s.look.panel ? PANEL_TOP : SCREEN;
  int32_t down = MIDDLE - s.look.focus_y, x = 0, y = down;
  if (view->turn) {
    x = -down * sin_lookup(view->turn) / TRIG_MAX_RATIO;
    y = down * cos_lookup(view->turn) / TRIG_MAX_RATIO;
  }
  view->x = map_x(view->level, s.look.focus_e) + x;
  view->y = map_y(view->level, s.look.focus_n) + y;
}

static void fill(void *context) {
  s.fill = NULL;
  MapState state = map_fill(&s.look.view, 1, s.waited);
  redraw();
  if (state == MAP_MORE) s.fill = app_timer_register(FILL_MS, fill, NULL);
}

static void waited(void *context) {
  s.patience = NULL;
  s.waited = true;
  refresh();
}

void map_screen_spare(void) {
  if (s.held) map_close();
  s.held = false;
}

// The picture takes a third of all memory, so it is held only while it shows, and
// is no larger than the map.
static void hold_picture(void) {
  static bool above;
  if (s.held && above == panel_shown()) return;
  above = panel_shown();
  map_screen_spare();
  s.held = map_open(RESOURCE_ID_PRIORS, above ? MAP_BLOCKS_ABOVE : MAP_BLOCKS);
}

// Has the walker in the middle again.
static void come_back(void) {
  s.look.away = s.look.looking = false;
  s.look.way = 0;
  s.look.pin = NULL;
  s.look.ahead = -1;
}

static void refresh(void) {
  hold_picture();
  if (s.look.ahead >= 0 && !walk_following()) come_back();
  if (!placed()) {
    redraw();
    return;
  }
  if (!s.met) {
    s.met = true;
    s.look.holds = g_settings.taught < TAUGHT;
    g_settings.taught += s.look.holds;
    touched();
  }
  place_view();
  fetch_view(&s.look.view);
  if (fetch_failing()) s.waited = true;
  if (!s.fill) s.fill = app_timer_register(1, fill, NULL);
}

static void hide_hints(void *context) {
  s.hint = NULL;
  s.look.hints = s.look.looking;
  s.look.holds = false;
  redraw();
}

static void touched(void) {
  s.touched = time(NULL);
  s.warned = 0;
  app_poke();
  s.look.hints = true;
  if (!s.hint || !app_timer_reschedule(s.hint, HINT_MS)) s.hint = app_timer_register(HINT_MS, hide_hints, NULL);
}

// --- Moving about

static void uncover(void) {
  while (window_stack_get_top_window() != s.window && window_stack_pop(false)) {}
}

void map_screen_here(void) {
  uncover();
  come_back();
  refresh();
}

void map_screen_show(int32_t e, int32_t n, const char *name) {
  static char text[LABEL_ROOM];
  map_screen_here();
  snprintf(text, sizeof text, "%s", name);
  s.look.pin = text;
  s.look.pin_e = s.look.focus_e = e;
  s.look.pin_n = s.look.focus_n = n;
  s.look.away = true;
  touched();
  refresh();
}

static void set_level(int level) {
  if (level < 0 || level >= LEVELS) return;
  s.look.view.level = level;
  g_settings.level = level + 1;
  s.waited = false;
  if (s.patience) app_timer_cancel(s.patience);
  s.patience = app_timer_register(PATIENCE_MS, waited, NULL);
  refresh();
}

static void move_by(int dx, int dy) {
  int32_t e, n;
  map_place(&s.look.view, MIDDLE + dx, s.look.focus_y + dy, &e, &n);
  if (!s.look.away) {
    // The focus goes to the middle of the map, so keep what is there.
    map_place(&s.look.view, MIDDLE + dx, (panel_shown() ? 98 : MIDDLE) + dy, &e, &n);
    s.look.away = true;
  }
  s.look.focus_e = e;
  s.look.focus_n = n;
  refresh();
}

static void look_along(int steps) {
  const Follow *f = walk_state();
  int32_t to = s.look.ahead + steps * STEP * map_metres(s.look.view.level), end = f->route->metres;
  s.look.ahead = to < 0 ? 0 : to > end ? end : to;
  RouteSpot spot = route_at(f->route, s.look.ahead);
  s.look.away = true;
  s.look.focus_e = spot.e;
  s.look.focus_n = spot.n;
  refresh();
}

static void press(int up_or_down) {
  touched();
  if (!s.look.looking || s.look.way == 2) set_level(s.look.view.level - up_or_down);
  else if (s.look.ahead >= 0) look_along(up_or_down);
  else if (s.look.way) move_by(-up_or_down * STEP, 0);
  else move_by(0, -up_or_down * STEP);
}

static void on_up(ClickRecognizerRef ref, void *context) { press(1); }
static void on_down(ClickRecognizerRef ref, void *context) { press(-1); }

void map_screen_look(void) {
  uncover();
  touched();
  if (s.look.looking || !placed()) return;
  s.look.looking = true;
  if (walk_following()) {
    s.look.ahead = walk_state()->done;
    look_along(0);
  } else {
    redraw();
  }
}

static void on_look(ClickRecognizerRef ref, void *context) { map_screen_look(); }
static void on_where(ClickRecognizerRef ref, void *context) { where_push(); }

static void on_select(ClickRecognizerRef ref, void *context) {
  touched();
  if (s.look.looking && s.look.ahead < 0) {
    s.look.way = (s.look.way + 1) % 3;
    redraw();
  } else {
    sheet_push();
  }
}

static void on_mark(ClickRecognizerRef ref, void *context) {
  touched();
  marks_add();
}

static void on_back(ClickRecognizerRef ref, void *context) {
  if (s.look.away || s.look.looking) {
    map_screen_here();
    touched();
  } else if (walk_recording() && !walk_paused() && time(NULL) - s.warned > LEAVE) {
    touched();
    walk_say("Leaving stops recording", false);
    s.warned = time(NULL);
  } else {
    window_stack_pop_all(true);
  }
}

static void clicks(void *context) {
  window_single_click_subscribe(BUTTON_ID_UP, on_up);
  window_single_click_subscribe(BUTTON_ID_DOWN, on_down);
  window_single_click_subscribe(BUTTON_ID_SELECT, on_select);
  window_single_click_subscribe(BUTTON_ID_BACK, on_back);
  window_long_click_subscribe(BUTTON_ID_UP, 500, on_look, NULL);
  window_long_click_subscribe(BUTTON_ID_SELECT, 600, on_mark, NULL);
  window_long_click_subscribe(BUTTON_ID_DOWN, 500, on_where, NULL);
}

static void tap(int x, int y) {
  bool hinted = s.look.hints;
  touched();
  if (hinted && x > 208) {
    if (y < 100) press(1);
    else if (y < 160) on_select(NULL, NULL);
    else press(-1);
    return;
  }
  Label label;
  if (y >= s.look.view.bottom) walk_following() ? ahead_push() : sheet_push();
  else if (labels_at(&s.look.view, x, y, &label)) card_label(&label, s.look.view.level);
  else redraw();
}

static void on_touch(const TouchEvent *event, void *context) {
  if (event->type == TouchEvent_Touchdown) {
    s.finger.down = true;
    s.finger.moved = false;
    s.finger.x = s.finger.from_x = event->x;
    s.finger.y = s.finger.from_y = event->y;
    return;
  }
  if (!s.finger.down) return;
  if (event->type == TouchEvent_PositionUpdate) {
    if (!s.finger.moved && abs(event->x - s.finger.from_x) < DRAG && abs(event->y - s.finger.from_y) < DRAG) return;
    if (!placed()) return;
    s.finger.moved = true;
    if (s.look.ahead >= 0) s.look.looking = false;
    s.look.ahead = -1;
    move_by(s.finger.x - event->x, s.finger.y - event->y);
    s.finger.x = event->x;
    s.finger.y = event->y;
    return;
  }
  s.finger.down = false;
  if (s.finger.moved) touched();
  else tap(event->x, event->y);
}

// --- Drawing

static void draw(Layer *layer, GContext *ctx) {
  if (!placed()) {
    no_place_draw(ctx);
    news_draw(ctx, false);
    return;
  }
  Ink ink = ink_begin(ctx, 0, s.look.view.bottom);
  look_draw(&ink, &s.look);
  ink_end(ctx, &ink);
  if (s.look.panel) panel_draw(ctx, &s.look);
  ink = ink_begin(ctx, 0, SCREEN);
  look_hints(&ink, &s.look);
  ink_end(ctx, &ink);
  news_draw(ctx, true);
}

// --- News

// The compass turns the map only while we stand: once we walk, our course does.
static void mind_compass(void) {
  heading_watch(g_settings.heading_up && here_course() < 0 ? refresh : NULL, TRIG_MAX_ANGLE / 72);
}

static void on_event(void *context, const Event *event) {
  mind_compass();
  switch (event->kind) {
    case EVENT_FIX:
      if (time(NULL) - s.touched > COME_BACK) come_back();
      refresh();
      break;
    case EVENT_TILES:
    case EVENT_WALK: refresh(); break;
    case EVENT_LINK:
      fetch_reset();
      refresh();
      break;
    case EVENT_MINUTE: redraw(); break;
    case EVENT_MESSAGE: break;
  }
}

static void appear(Window *window) {
  app_listen(on_event, s.window);
  touch_service_subscribe(on_touch, NULL);
  mind_compass();
  refresh();
  // All of it at once, not to be seen being drawn.
  map_fill(&s.look.view, MAP_TILES, s.waited);
}

static void disappear(Window *window) {
  app_unlisten(s.window);
  touch_service_unsubscribe();
  heading_watch(NULL, 0);
  // Its lift will not be heard.
  s.finger.down = false;
  if (s.fill) app_timer_cancel(s.fill);
  if (s.patience) app_timer_cancel(s.patience);
  s.fill = s.patience = NULL;
  s.waited = true;
  map_screen_spare();
}

void map_screen_open(void) {
  s.look.view.level = g_settings.level ? g_settings.level - 1 : START_LEVEL;
  s.waited = true;
  s.window = window_create();
  // The map covers the disc itself.
  window_set_background_color(s.window, GColorClear);
  window_set_click_config_provider(s.window, clicks);
  window_set_window_handlers(s.window, (WindowHandlers) { .appear = appear, .disappear = disappear });
  window_set_touch_bridge_disabled(s.window, true);
  layer_set_update_proc(window_get_root_layer(s.window), draw);
  window_stack_push(s.window, false);
  touched();
}

void map_screen_close(void) { window_destroy(s.window); }
