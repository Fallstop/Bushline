#pragma once
// The watch's screens, as far as a list and the look at a route need them: a stack of windows, the topmost last,
// whose lists have rows and one that is chosen. What is drawn is kept as words.
#include "bushline.h"
#include "../../app/src/c/places.h"
#include "../../app/src/c/route_map.h"
#include "../../app/src/c/trip.h"
#include "../../app/src/c/ui.h"

struct Window { WindowHandlers does; LayerUpdateProc draw; ClickHandler clicks[4]; const ListSource *list; void *context; int chosen, rows; bool open; };
struct List { Window window; };
static Window *s_stack[10], *s_clicked;
static int s_windows;
static char s_drawn[4000];

static Window *top(void) { return s_windows ? s_stack[s_windows - 1] : NULL; }

static void push(Window *w) {
  if (top() && top()->does.disappear) top()->does.disappear(top());
  s_stack[s_windows++] = w;
  if (w->does.load) w->does.load(w);
  if (w->does.appear) w->does.appear(w);
}

bool window_stack_remove(Window *w, bool animated) {
  int at = 0;
  while (at < s_windows && s_stack[at] != w) at++;
  if (at == s_windows) return false;
  bool shown = w == top();
  s_windows--;
  for (int i = at; i < s_windows; i++) s_stack[i] = s_stack[i + 1];
  if (shown && w->does.disappear) w->does.disappear(w);
  if (w->list) w->list->closed(w->context);
  if (w->does.unload) w->does.unload(w);
  if (shown && top() && top()->does.appear) top()->does.appear(top());
  return true;
}
static void back(void) { window_stack_remove(top(), true); }
void map_screen_here(void) { while (s_windows) back(); }

Window *ui_screen(LayerUpdateProc draw, ClickConfigProvider clicks, WindowHandlers does) {
  Window *w = calloc(1, sizeof *w);
  *w = (Window) { .does = does, .draw = draw };
  s_clicked = w;
  clicks(NULL);
  push(w);
  return w;
}
void window_destroy(Window *w) { free(w); }
void window_single_click_subscribe(int button, ClickHandler f) { s_clicked->clicks[button] = f; }

// As the system's menu does it: a new look at the rows asks for the height of each.
void list_reload(List *list) {
  Window *w = &list->window;
  w->rows = w->list->count(w->context);
  if (w->chosen >= w->rows) w->chosen = w->rows ? w->rows - 1 : 0;
  for (int i = 0; i < w->rows; i++) w->list->height(w->context, i, i == w->chosen);
}
void list_choose(List *list, int row) {
  list->window.chosen = row < list->window.rows ? row : list->window.rows ? list->window.rows - 1 : 0;
  if (list->window.rows) list->window.list->height(list->window.context, list->window.chosen, true);
}
List *list_push(const ListSource *source, void *context) {
  static List lists[4];
  static int next;
  List *list = &lists[next++ % 4];
  list->window = (Window) { .list = source, .context = context };
  push(&list->window);
  return list;
}
Window *list_window(List *list) { return &list->window; }

static void press(int button) {
  Window *w = top();
  if (!w->list) return w->clicks[button](NULL, NULL);
  if (button == BUTTON_ID_SELECT) w->list->pick(w->context, w->chosen);
  else list_choose((List *)w, w->chosen + (button == BUTTON_ID_DOWN ? 1 : -1));
}

static void draws(const char *text) { if (text[0]) strcat(strcat(s_drawn, s_drawn[0] ? "; " : ""), text); }

// What the topmost screen says. A list its rows, with > before the one that is chosen.
static const char *seen(void) {
  Window *w = top();
  s_drawn[0] = 0;
  if (!w) return "the map";
  if (!w->list) w->draw(NULL, NULL);
  else if (!w->rows) draws(w->list->empty(w->context));
  for (int i = 0; w->list && i < w->rows; i++) w->list->draw(w->context, i, NULL, GRect(0, 0, 260, 60), i == w->chosen);
  return s_drawn;
}
void place_row(GContext *ctx, int by, int high, const char *name, const char *first, const char *last, bool warn) {
  draws(by ? name : ">");
  if (!by) strcat(s_drawn, name);
}
void ui_line(GContext *ctx, GFont font, const char *text, int x, int y, int width, GTextAlignment align, GColor colour) { draws(text); }

// --- What else those two name

GFont g_fonts[5];
void ui_paper(GContext *ctx) {}
void ui_rule(GContext *ctx, int x, int y, int width, GColor colour) {}
void ui_readouts(GContext *ctx, int y, const Readout *readouts, int count, GColor ink) {}
int ui_chord(int y, int inset, int *left) { *left = 0; return 260; }
GFont ui_fit(const char *text, int width) { return NULL; }
Layer *window_get_root_layer(const Window *w) { return NULL; }
void layer_mark_dirty(Layer *layer) {}
void graphics_context_set_fill_color(GContext *ctx, GColor colour) {}
void graphics_fill_rect(GContext *ctx, GRect box, int radius, int corners) {}
GSize graphics_text_layout_get_content_size(const char *text, GFont font, GRect box, GTextOverflowMode how, GTextAlignment align) { return (GSize) { strlen(text) * 8, 20 }; }
bool place_away(const Place *p, char *to, int room) { to[0] = 0; return false; }
bool place_doubt(char *to, int room) { to[0] = 0; return false; }
void place_join(char *to, int room, const char *more) {}
const char *place_flag(uint8_t flags) { return ""; }
const char *no_place(const char **advice) { return "No position yet"; }
void card_show(const Place *p) { draws("a card"); }
void find_place(void) {}
void find_spell(const char *begun) {}
uint8_t *kept_read(int *length, uint32_t *time) { return NULL; }
void kept_write(const uint8_t *body, int length) {}
Trip trip_now(const Route *route) { return (Trip) { .done = -1 }; }
bool trip_turns(const Route *route) { return false; }
bool trip_warning(const Route *route, bool walked, int skip, char *to, int room) { return false; }
void profile_draw(GContext *ctx, GRect box, const Route *route, int32_t done) {}
int32_t ruler_draw(GContext *ctx, int x, int y, int width, int32_t metres) { return 1000; }
void route_map_fit(RouteMap *map, const Route *route, GRect box, int top, int bottom) { map->view.level = NO_LEVEL; }
void route_map_draw(const Ink *ink, const RouteMap *map, const Route *route, bool on_map, GRect keep) {}
