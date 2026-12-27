#include "where.h"
#include "app.h"
#include "common/labels.h"
#include "common/sky.h"
#include "common/words.h"
#include "map_words.h"
#include "ui.h"

#define GOOD_ENOUGH 25     // metres: the phone looks no further either
#define PATIENCE_MS 45000

static struct {
  Window *window;
  AppTimer *looking;
  bool more;  // the second page
} s;

static void redraw(void) { layer_mark_dirty(window_get_root_layer(s.window)); }

// --- The nearest thing with a name

typedef struct {
  int level;
  uint32_t metres;
  int32_t bearing;  // from it to us
  char name[LABEL_ROOM];
} Near;

static bool nearer(void *context, const Label *l) {
  Near *near = context;
  // A lake, a stream or a range is not at its name.
  if (!l->name[0] || l->kind == LABEL_LAKE || l->kind == LABEL_STREAM || l->kind == LABEL_GROUND || l->kind == LABEL_SPOT) return true;
  int32_t de = g_here.fix.e - map_east(near->level, l->x), dn = g_here.fix.n - map_north(near->level, l->y);
  uint32_t metres = geo_length(de, dn);
  if (metres >= near->metres) return true;
  near->metres = metres;
  near->bearing = geo_bearing(de, dn);
  strcpy(near->name, l->name);
  return true;
}

// From the closest map that has anything on it. False with none in store.
static bool find_near(Near *near) {
  near->metres = UINT32_MAX;
  for (near->level = 1; near->level < LEVELS; near->level++) {
    MapView view = { .level = near->level, .x = map_x(near->level, g_here.fix.e), .y = map_y(near->level, g_here.fix.n), .bottom = SCREEN };
    labels_each(&view, nearer, near);
    if (near->metres < (uint32_t)MIDDLE * map_metres(near->level)) return true;
  }
  return near->metres != UINT32_MAX;
}

// --- Drawing

static void draw_state(GContext *ctx) {
  char text[40];
  if (here_stale()) {
    ui_middle(ctx, g_bold, words_age(text, sizeof text, here_age()), 26, COLOUR_WARN);
    return;
  }
  snprintf(text, sizeof text, s.looking ? "±%d m, looking" : "±%d m", g_here.fix.accuracy);
  ui_middle(ctx, g_bold, text, 26, here_rough() ? COLOUR_WARN : GColorBlack);
}

static void draw_figures(GContext *ctx) {
  char a[WORDS_ROOM], b[WORDS_ROOM];
  draw_state(ctx);
  words_sheet(a, sizeof a, g_here.fix.e, g_here.fix.n);
  bool sheet = here_known() && a[0];
  words_latitude(sheet ? b : a, WORDS_ROOM, g_here.lat_e5);
  if (!sheet) {
    ui_middle(ctx, g_mono, "latitude, longitude", 66, GColorBlack);
    ui_middle(ctx, g_big, a, 88, GColorBlack);
    ui_middle(ctx, g_big, words_longitude(b, sizeof b, g_here.lon_e5), 128, GColorBlack);
    return;
  }
  // The sheet, then the figures: they are said apart.
  a[4] = 0;
  ui_middle(ctx, g_mono, "Topo50 sheet", 50, GColorBlack);
  ui_middle(ctx, g_big, a, 67, GColorBlack);
  ui_middle(ctx, g_big, a + 5, 103, GColorBlack);
  ui_middle(ctx, g_body, b, 194, GColorBlack);
  ui_middle(ctx, g_body, words_longitude(b, sizeof b, g_here.lon_e5), 213, GColorBlack);
  Readout grid[] = { { "NZTM east", a }, { "NZTM north", b } };
  snprintf(a, sizeof a, "%d", (int)g_here.fix.e);
  snprintf(b, sizeof b, "%d", (int)g_here.fix.n);
  ui_readouts(ctx, 142, grid, 2, GColorBlack);
}

static void draw_more(GContext *ctx) {
  char text[40];
  Near near;
  int y = g_here.fix.time ? 158 : 92;
  // For who reads this out to be found by.
  if (g_here.fix.time && here_doubt(text, sizeof text)) ui_middle(ctx, g_bold, text, 19, COLOUR_WARN);
  if (g_here.fix.time && g_here.fix.height != NO_HEIGHT) {
    ui_middle(ctx, g_mono, "height", 36, GColorBlack);
    ui_middle(ctx, g_big, words_height(text, sizeof text, g_here.fix.height), 51, GColorBlack);
  }
  if (here_known() && find_near(&near)) {
    char far[WORDS_ROOM];
    snprintf(text, sizeof text, near.metres < 50 ? "At" : "%s %s of", words_distance_coarse(far, sizeof far, near.metres), words_point(near.bearing));
    ui_rule(ctx, 10, 92, SCREEN - 20, GColorBlack);
    ui_middle(ctx, g_body, text, 104, GColorBlack);
    ui_middle(ctx, g_head, near.name, 126, GColorBlack);
  }
  ui_rule(ctx, 10, y, SCREEN - 20, GColorBlack);
  ui_middle(ctx, g_bold, "In trouble", y + 12, COLOUR_WARN);
  // Only New Zealand has a declination here, and 111.
  bool home = !g_here.fix.time || sky_grid_north(2027, 1, g_here.lat_e5, g_here.lon_e5);
  ui_middle(ctx, g_body, home ? "Set off your beacon," : "Set off your beacon", y + 32, GColorBlack);
  if (home) ui_middle(ctx, g_body, "or call 111", y + 51, GColorBlack);
}

static void draw(Layer *layer, GContext *ctx) {
  ui_paper(ctx);
  if (s.more) draw_more(ctx);
  else if (!g_here.fix.time) no_place_draw(ctx);
  else draw_figures(ctx);
  // The way to the other half.
  graphics_context_set_fill_color(ctx, GColorBlack);
  for (int i = 0; i < 5; i++) graphics_fill_rect(ctx, GRect(MIDDLE - i, s.more ? 10 + i : 248 - i, 2 * i + 1, 1), 0, GCornerNone);
}

// --- News

static void enough(void *context) {
  if (s.looking && !context) app_timer_cancel(s.looking);
  s.looking = NULL;
  app_look_hard(false);
  redraw();
}

static void on_event(void *context, const Event *event) {
  if (event->kind == EVENT_FIX && s.looking && !g_trouble && !here_stale() && g_here.fix.accuracy <= GOOD_ENOUGH) enough(NULL);
  redraw();
}

static void turn_over(ClickRecognizerRef ref, void *context) {
  app_poke();
  s.more = !s.more;
  redraw();
}

static void clicks(void *context) {
  window_single_click_subscribe(BUTTON_ID_UP, turn_over);
  window_single_click_subscribe(BUTTON_ID_DOWN, turn_over);
  window_single_click_subscribe(BUTTON_ID_SELECT, turn_over);
}

static void appear(Window *window) {
  app_listen(on_event, s.window = window);
  s.looking = app_timer_register(PATIENCE_MS, enough, s.window);
  app_look_hard(true);
}

static void disappear(Window *window) {
  app_unlisten(s.window);
  if (s.looking) enough(NULL);
}

static void unload(Window *window) {
  window_destroy(window);
  s.window = NULL;
}

void where_push(void) {
  if (s.window) return;
  s.more = false;
  s.window = ui_screen(draw, clicks, (WindowHandlers) { .appear = appear, .disappear = disappear, .unload = unload });
}
