#include "keep.h"
#include "app.h"
#include "common/cover.h"
#include "common/words.h"
#include "map_screen.h"
#include "map_words.h"
#include "places.h"
#include "ui.h"
#include "walk.h"

#define BAR_Y 160
#define BAR_WIDE 200
#define SURE_MS 5000

static const uint8_t SIZES[] = { 2, 3, 5, 10 };

static Window *s_window;
static bool s_route;      // it is of the route, not of a place
static int32_t s_e, s_n;  // the place, if none is kept yet. 0 if it is not known
static bool s_guess;      // from an old or rough position, until there is a better
static uint8_t s_size;    // of SIZES
static uint8_t s_takes;   // hundredths of the room, in steep country
static AppTimer *s_sure;  // while a second press lets go

// A ruler of a hundred, filled as far as it goes.
static void bar(GContext *ctx, int part) {
  int left = MIDDLE - BAR_WIDE / 2;
  graphics_context_set_fill_color(ctx, GColorBlack);
  graphics_fill_rect(ctx, GRect(left, BAR_Y - 9, BAR_WIDE * part / 100, 9), 0, GCornerNone);
  ui_rule(ctx, left, BAR_Y, BAR_WIDE + 1, GColorBlack);
  for (int i = 0; i <= 20; i++) graphics_fill_rect(ctx, GRect(left + i * BAR_WIDE / 20, BAR_Y, 1, i % 10 ? i % 2 ? 4 : 6 : 10), 0, GCornerNone);
}

static void arrow(GContext *ctx, int y, int way) {
  for (int i = 0; i < 5; i++) graphics_fill_rect(ctx, GRect(MIDDLE - i, y + way * i, 2 * i + 1, 1), 0, GCornerNone);
}

// What one screen of it says, from the top down.
typedef struct {
  const char *over;
  char doubt[40];
  char big[WORDS_ROOM];
  const char *under;
  int part;  // of the bar
  char note[40];
  const char *action;
} Page;

static void fill_route(Page *p, const KeepState *k) {
  const Route *r = walk_state()->route;
  p->over = r->name;
  if (k->close && k->close < r->metres) {
    words_distance_coarse(p->big, sizeof p->big, k->close);
    p->under = "of it kept close up";
  } else {
    words_distance(p->big, sizeof p->big, r->metres);
    p->under = k->close == COVER_ALL ? "kept, all of it" : k->close ? "kept close up" : "no room for it";
  }
  p->part = k->route;
  p->action = "Select for this area";
}

static void fill_place(Page *p, const KeepState *k) {
  p->over = k->name;
  snprintf(p->big, sizeof p->big, "%d km", k->km);
  p->under = k->lacks == NO_LEVEL ? "kept around it" : k->lacks < 3 ? "kept, but not all close up" : "no room for it";
  p->part = k->place;
  p->action = "Select to let it go";
}

static void fill_choice(Page *p) {
  int km = SIZES[s_size];
  int32_t e, n;
  p->over = map_screen_moved(&e, &n) ? "Around this place" : s_guess && place_doubt(p->doubt, sizeof p->doubt) ? p->doubt : "Around here";
  snprintf(p->big, sizeof p->big, "%d km", km);
  p->under = km <= 3 ? "at every zoom" : km <= 5 ? "all but the closest zoom" : "all but the two closest";
  p->part = s_takes;
  if (walk_following() && s_takes > store_room() * 100 / store_keeps()) strcpy(p->note, "Leaves less for the route");
  else snprintf(p->note, sizeof p->note, "Up to %d%% of the room", s_takes);
  p->action = "Select to keep it";
}

static void draw(Layer *layer, GContext *ctx) {
  KeepState k = keep_state();
  bool choice = !s_route && !k.km, done = k.done || (!s_route && k.lacks == NO_LEVEL);
  ui_paper(ctx);
  if (s_route && !walk_following()) return;
  if (choice && !s_e) {
    no_place_draw(ctx);
    return;
  }
  Page p = { .part = 0 };
  if (s_route) fill_route(&p, &k);
  else if (k.km) fill_place(&p, &k);
  else fill_choice(&p);
  if (!choice && done) {
    p.part = 100 - store_room() * 100 / store_keeps();
    if (s_route && k.close && k.close < walk_state()->route->metres) strcpy(p.note, "No room for the rest");
    else snprintf(p.note, sizeof p.note, "%d%% of the room is taken", p.part);
  } else if (!choice) {
    snprintf(p.big, sizeof p.big, "%d%%", p.part);
    p.under = "of its map is here";
    if (k.waits) strcpy(p.note, k.waits);
  }
  if (s_sure) p.action = "Select again to let go";
  ui_middle(ctx, g_bold, p.over, 48, GColorBlack);
  ui_middle(ctx, g_big, p.big, 78, GColorBlack);
  ui_middle(ctx, g_body, p.under, 116, GColorBlack);
  bar(ctx, p.part);
  ui_middle(ctx, g_body, p.note, 178, k.waits && !choice && !done ? COLOUR_WARN : GColorBlack);
  ui_middle(ctx, g_bold, p.action, 206, s_sure ? COLOUR_WARN : GColorBlack);
  if (choice) {
    if (s_size < sizeof SIZES - 1) arrow(ctx, 12, 1);
    if (s_size) arrow(ctx, 247, -1);
  }
}

static void redraw(void) { layer_mark_dirty(window_get_root_layer(s_window)); }

static void reckon(void) {
  Cover c = { .keys = malloc(1024), .room = 256, .budget = store_keeps() };
  if (c.keys) cover_place(&c, s_e, s_n, SIZES[s_size]);
  // Where there is much on the map its tiles are larger than usual.
  int takes = c.bytes * 125 / store_keeps();
  s_takes = takes < 100 ? takes : 100;
  free(c.keys);
  redraw();
}

static void size(int by) {
  app_poke();
  if (s_route || keep_state().km || (by < 0 ? s_size == 0 : s_size == sizeof SIZES - 1)) return;
  s_size += by;
  reckon();
}
static void on_up(ClickRecognizerRef ref, void *context) { size(1); }
static void on_down(ClickRecognizerRef ref, void *context) { size(-1); }

static void unsure(void *context) {
  s_sure = NULL;
  redraw();
}

static void on_select(ClickRecognizerRef ref, void *context) {
  app_poke();
  if (s_route) {
    s_route = false;
    reckon();
  } else if (!keep_state().km) {
    if (s_e) keep_around(s_e, s_n, SIZES[s_size]);
  } else if (s_sure) {
    app_timer_cancel(s_sure);
    s_sure = NULL;
    keep_forget();
  } else {
    s_sure = app_timer_register(SURE_MS, unsure, NULL);
  }
  redraw();
}

static void clicks(void *context) {
  window_single_click_subscribe(BUTTON_ID_UP, on_up);
  window_single_click_subscribe(BUTTON_ID_DOWN, on_down);
  window_single_click_subscribe(BUTTON_ID_SELECT, on_select);
}

static void find_place_here(void) {
  char doubt[WORDS_ROOM];
  if ((s_e && !s_guess) || !here_known()) return;
  s_guess = here_doubt(doubt, sizeof doubt);
  s_e = g_here.fix.e;
  s_n = g_here.fix.n;
  reckon();
}

static void on_event(void *context, const Event *event) {
  if (event->kind == EVENT_FIX) find_place_here();
  if (event->kind == EVENT_WALK && !walk_following()) s_route = false;
  redraw();
}

static void appear(Window *window) {
  app_listen(on_event, s_window = window);
  keep_hurry();
}
static void disappear(Window *window) { app_unlisten(s_window); }

static void unload(Window *window) {
  if (s_sure) app_timer_cancel(s_sure);
  s_sure = NULL;
  window_destroy(window);
  s_window = NULL;
}

void keep_push(void) {
  if (s_window) return;
  s_size = 1;
  s_e = 0;
  s_guess = false;
  s_route = !map_screen_moved(&s_e, &s_n) && walk_following();
  s_window = ui_screen(draw, clicks, (WindowHandlers) { .appear = appear, .disappear = disappear, .unload = unload });
  if (s_e) reckon();
  else find_place_here();
}
