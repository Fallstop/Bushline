#include "app.h"
#include "ask.h"
#include "bytes.h"
#include "fetch.h"
#include "map_screen.h"
#include "map_words.h"
#include "phone.h"
#include "places.h"
#include "profile.h"
#include "route_map.h"
#include "routes.h"
#include "trip.h"
#include "ui.h"
#include "walk.h"

#define TITLE 28
#define NAME_HIGH 49
#define EDGE 158         // the ruler under the map
#define BLOCKS 7         // of the map's picture, for the rows between the two
#define PAGE_STOPS 5
#define PART_WAY 300     // metres along it, and the time that is left is not all of it
#define FILL_MS 20
#define TEXT 64

typedef struct {
  Window *window;
  char name[48];
  const char *trouble;
  Route *route;
  uint8_t *blob;
  int length;
  uint32_t id;
  int32_t e, n;
  RouteMap map;
  AppTimer *fill;
  uint8_t from, page;
  uint8_t type;          // ASK_ROUTE, or that with BY_APP
  bool held, drawn;      // of the map: its memory, and whether all of it is there
  bool turns;            // the far end is the nearer one, so it can be turned round
  bool waits;            // for a position to go from
} Preview;

static Preview *s;

static void redraw(void) { layer_mark_dirty(window_get_root_layer(s->window)); }

// --- Drawing

static void middle(GContext *ctx, GFont font, const char *text, int y, GColor colour) {
  int left, width = ui_chord(y < MIDDLE ? y : y + (font == g_big ? 26 : 13), 3, &left);
  ui_line(ctx, font, text, left, y, width, GTextAlignmentCenter, colour);
}

static int text_width(GFont font, const char *text) {
  return graphics_text_layout_get_content_size(text, font, GRect(0, 0, 1000, 24), GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft).w;
}

// What a button does, beside it.
static void tag(GContext *ctx, const char *text, int y) {
  int left, end = ui_chord(y < MIDDLE ? y - 11 : y + 11, 0, &left) + left;
  int width = text_width(g_bold, text) + 16;
  graphics_context_set_fill_color(ctx, GColorBlack);
  graphics_fill_rect(ctx, GRect(end - width - 4, y - 12, width + 24, 24), 0, GCornerNone);
  ui_line(ctx, g_bold, text, end - width + 2, y - 6, width - 8, GTextAlignmentLeft, GColorWhite);
}

static bool warning(int skip, char to[TEXT]) {
  return trip_warning(s->route, s->from == ROUTE_BACK || s->from == ROUTE_RECORDED, skip, to, TEXT);
}

// "Track", "routes", "Walkway" or "Hut": a name is known without it.
static bool is_plain(const char *word) {
  static const char PLAIN[][8] = { "rack", "oute", "alk", "ut", "ampsite", "helt", "ircuit", "rossing", "rail", "oop", "ookout", "hort" };
  for (int i = 0; i < (int)ARRAY_LENGTH(PLAIN); i++) {
    if (!strncmp(word + 1, PLAIN[i], strlen(PLAIN[i]))) return true;
  }
  return false;
}

// A line that ends with a name, which is shortened before it is cut.
static void draw_name(GContext *ctx, char *text, int y, GColor colour) {
  int left, width = ui_chord(y < MIDDLE ? y : y + 13, 3, &left);
  for (bool cut = false;; cut = true) {
    char *last = text;
    for (char *at = text; *at; at++) {
      if (*at == ' ') last = at;
    }
    // Nor is it left as half a phrase: "Lake Kaniere short", "Mt Owen tracks and".
    bool half = cut && last[1] >= 'a' && last[1] <= 'z';
    if (last == text || !(half || (text_width(g_body, text) > width && is_plain(last + 1)))) break;
    *last = 0;
  }
  ui_line(ctx, ui_fit(text, width), text, left, y, width, GTextAlignmentCenter, colour);
}

// The guide puts what a walk belongs to first: "Kepler Track: Carpark to Luxmore Hut".
static void draw_title(GContext *ctx) {
  char title[sizeof s->name];
  const char *from = s->name;
  for (const char *at = from; *at; at++) {
    if (at[0] == ':' && at[1] == ' ') from = at + 2;
  }
  strcpy(title, from);
  draw_name(ctx, title, TITLE, GColorBlack);
}

static void draw_map(GContext *ctx) {
  const Route *route = s->route;
  Ink ink = ink_begin(ctx, NAME_HIGH, EDGE);
  route_map_draw(&ink, &s->map, route, s->drawn, s->turns ? GRect(148, NAME_HIGH, 112, 95) : GRect(190, MIDDLE - 14, 70, 28));
  ink_end(ctx, &ink);
  draw_title(ctx);
  ui_rule(ctx, 0, NAME_HIGH - 1, SCREEN, GColorBlack);

  char big[WORDS_ROOM], up[WORDS_ROOM], text[TEXT];
  int left, width = ui_chord(EDGE + 9, 4, &left);
  int32_t step = ruler_draw(ctx, left, EDGE, width, width * s->map.metres);
  if (step < 1000) snprintf(text, sizeof text, "%d m", (int)step);
  else snprintf(text, sizeof text, "%d km", (int)step / 1000);
  ui_line(ctx, g_mono, text, left, EDGE + 13, step / s->map.metres, GTextAlignmentCenter, GColorBlack);

  middle(ctx, g_big, words_walk(big, sizeof big, route->minutes), 172, GColorBlack);
  // A warning needs the wider line, and there is no arrival then.
  bool warned = warning(0, text);
  if (warned) draw_name(ctx, text, 203, COLOUR_WARN);
  words_distance(text, WORDS_ROOM, route->metres);
  if (route->height_count) snprintf(text + strlen(text), 40, ", %s up", words_climb(up, sizeof up, route->climb));
  else if (!warned) strcat(text, ", climb not known");
  middle(ctx, g_bold, text, warned ? 221 : 203, GColorBlack);
  if (warned) return;
  Trip now = trip_now(route);
  if (now.start[0]) snprintf(text, sizeof text, "Starts %s", now.start);
  else if (now.there[0]) snprintf(text, sizeof text, now.late ? "%s, after dark" : now.done > PART_WAY && !route->loop ? "%s from here" : "There at %s", now.there);
  else if (!(now.late = place_doubt(text, sizeof text))) return;
  else if (!here_stale()) strcpy(text, "Position is rough");
  middle(ctx, now.late ? g_bold : g_body, text, 221, now.late ? COLOUR_WARN : GColorBlack);
}

static void draw_heights(GContext *ctx) {
  const Route *route = s->route;
  char text[TEXT], up[WORDS_ROOM], down[WORDS_ROOM];
  // The first page has room for only one.
  if (warning(1, text)) draw_name(ctx, text, TITLE, COLOUR_WARN);
  else draw_title(ctx);
  Trip now = trip_now(route);
  profile_draw(ctx, GRect(34, 63, 192, 49), route, now.done);
  int y = 140;
  if (route->height_count) {
    words_climb(up, sizeof up, route->climb);
    words_climb(down, sizeof down, route->descent);
    ui_readouts(ctx, y, (Readout[]) { { "up", up }, { "down", down } }, 2, GColorBlack);
    y += READOUTS_HIGH;
  }
  char *half = strchr(now.there, ' ');
  if (half) *half = 0;  // no room for it
  if (now.there[0]) ui_readouts(ctx, y, (Readout[]) { { "there", now.there }, { "dark", now.dark } }, 2, now.late ? COLOUR_WARN : GColorBlack);
  else if (now.start[0]) ui_readouts(ctx, y, (Readout[]) { { "to its start", now.start } }, 1, GColorBlack);
}

static void draw_stops(GContext *ctx) {
  const Route *route = s->route;
  int from = (s->page - 2) * PAGE_STOPS, rows = route->stop_count - from;
  if (rows > PAGE_STOPS) rows = PAGE_STOPS;
  for (int i = 0; i < rows; i++) {
    const RouteStop *stop = &route->stops[from + i];
    int y = MIDDLE - rows * 19 + 8 + i * 38;
    char part[WORDS_ROOM], text[TEXT];
    RouteLeg leg = route_between(route, 0, stop->along);
    GColor ink = stop->flags ? COLOUR_WARN : GColorBlack;
    strcpy(text, stop->name);
    draw_name(ctx, text, y, ink);
    strcpy(text, place_flag(stop->flags));
    if (!(from + i) && leg.metres < 100) {
      place_join(text, sizeof text, "Start");
    } else {
      place_join(text, sizeof text, words_distance(part, sizeof part, leg.metres));
      place_join(text, sizeof text, words_walk(part, sizeof part, leg.seconds / 60));
    }
    middle(ctx, g_body, text, y + 17, ink);
  }
}

static int pages(void) {
  int stops = s->route->stop_count;
  return stops < 2 ? 2 : 2 + (stops + PAGE_STOPS - 1) / PAGE_STOPS;
}

static void draw(Layer *layer, GContext *ctx) {
  ui_paper(ctx);
  if (!s->route) {
    middle(ctx, text_width(g_head, s->name) < 210 ? g_head : g_bold, s->name, 64, GColorBlack);
    middle(ctx, g_body, s->trouble ? s->trouble : "Finding the way", 94, GColorBlack);
    if (s->trouble) tag(ctx, "Try again", MIDDLE);
    return;
  }
  if (!s->page) draw_map(ctx);
  else if (s->page == 1) draw_heights(ctx);
  else draw_stops(ctx);
  if (!s->page) tag(ctx, "Follow", MIDDLE);
  if (s->turns && !s->page) tag(ctx, "Turn round", 70);
  Ink ink = ink_begin(ctx, 0, SCREEN);
  if (s->page) ink_triangle(&ink, GPoint(122, 14), GPoint(138, 14), GPoint(130, 6), GColorBlack);
  if (s->page + 1 < pages()) ink_triangle(&ink, GPoint(122, 246), GPoint(138, 246), GPoint(130, 254), GColorBlack);
  ink_end(ctx, &ink);
}

// --- The map under it

static void fill(void *context) {
  s->fill = NULL;
  MapState state = map_fill(&s->map.view, 1, false);
  if (state == MAP_MORE) s->fill = app_timer_register(FILL_MS, fill, NULL);
  s->drawn = state == MAP_DONE;
  if (s->drawn) redraw();
}

static void refresh(void) {
  if (!s->route || s->map.view.level == NO_LEVEL || s->drawn) return;
  if (!s->held) s->held = map_open(RESOURCE_ID_PRIORS, BLOCKS);
  if (!s->held) return;
  TileKey keys[MAP_TILES];
  int missing = map_missing(&s->map.view, keys);
  if (missing) fetch_view(&s->map.view);
  // An old map will do, but half a map would only hide the line.
  while (missing && store_has(keys[missing - 1])) missing--;
  if (!missing && !s->fill) s->fill = app_timer_register(1, fill, NULL);
}

static void close_map(void) {
  if (s->fill) app_timer_cancel(s->fill);
  s->fill = NULL;
  if (s->held) map_close();
  s->held = s->drawn = false;
}

// --- Getting it

static void send(void);

static void came(void *context, const uint8_t *body, int length, const char *trouble) {
  s->trouble = trouble;
  Reader r = reader(body, length);
  if (!trouble) {
    // The answer to an earlier question can cross this one on its way.
    if (read_u8(&r) != s->from || read_u32(&r) != s->id) {
      send();
      return;
    }
    s->length = reader_left(&r);
    free(s->blob);
    // The larger of the two is first, for what is free is in pieces.
    s->route = route_load(r.at, s->length);
    s->blob = s->route ? malloc(s->length) : NULL;
    if (s->blob) {
      memcpy(s->blob, r.at, s->length);
    } else {
      free(s->route);
      s->route = NULL;
      s->trouble = "This route did not open";
    }
  }
  if (s->route) {
    if (!s->name[0]) snprintf(s->name, sizeof s->name, "%s", s->route->name);
    s->turns = trip_turns(s->route);
    // Clear of what is written beside the buttons.
    route_map_fit(&s->map, s->route, GRect(s->turns ? 20 : 30, NAME_HIGH + 7, s->turns ? 118 : 168, EDGE - NAME_HIGH - 14), NAME_HIGH, EDGE);
    refresh();
  }
  redraw();
}

static void send(void) {
  // As docs/formats.md has it.
  struct __attribute__((packed)) {
    uint8_t from;
    uint32_t id;
    int32_t e, n, to_e, to_n;
    uint8_t length;
    char name[sizeof s->name];
  } body = { s->from, s->id, g_here.fix.e, g_here.fix.n, s->e, s->n, strlen(s->name), "" };
  _Static_assert(sizeof body <= LINK_MOST, "one message");
  strcpy(body.name, s->name);
  const char *advice;
  s->trouble = NULL;
  s->waits = s->from == ROUTE_TRACKS && !here_known();
  if (s->waits) s->trouble = no_place(&advice);
  else ask(s->type, &body, sizeof body - sizeof body.name + body.length, came, s);
}

// --- Buttons

static void follow(void) {
  bool turned = s->route->reversed;
  close_map();
  free(s->route);
  s->route = NULL;
  if (walk_follow(s->blob, s->length)) {
    phone_left();
    if (turned) walk_turn_round();
    map_screen_here();
    return;
  }
  s->trouble = "There is no room to follow it";
  redraw();
}

static void on_select(ClickRecognizerRef ref, void *context) {
  app_poke();
  if (s->route) {
    follow();
  } else if (s->trouble) {
    send();
    redraw();
  }
}

static void turn_page(int by) {
  app_poke();
  if (!s->route) return;
  int to = s->page + by;
  if (to < 0 && s->turns) route_reverse(s->route);
  if (to >= 0 && to < pages()) s->page = to;
  redraw();
}

static void on_up(ClickRecognizerRef ref, void *context) { turn_page(-1); }
static void on_down(ClickRecognizerRef ref, void *context) { turn_page(1); }

static void clicks(void *context) {
  window_single_click_subscribe(BUTTON_ID_UP, on_up);
  window_single_click_subscribe(BUTTON_ID_DOWN, on_down);
  window_single_click_subscribe(BUTTON_ID_SELECT, on_select);
}

// --- Its life

static void on_event(void *context, const Event *event) {
  if (event->kind == EVENT_LINK) {
    fetch_reset();
    if (s->trouble) send();
  }
  if (event->kind == EVENT_FIX && s->waits) send();
  if (event->kind == EVENT_MESSAGE) return;
  // At a fix or a minute too, so that a map that did not come is asked for again.
  refresh();
  redraw();
}

static void appear(Window *window) {
  app_listen(on_event, s);
  refresh();
}

static void disappear(Window *window) {
  app_unlisten(s);
  close_map();
}

static void let_go(void) {
  close_map();
  ask_cancel(s);
  free(s->route);
  free(s->blob);
}

static void unload(Window *window) {
  let_go();
  free(s);
  s = NULL;
  window_destroy(window);
}

void route_preview(uint8_t from, uint32_t id, int32_t e, int32_t n, const char *name) {
  Window *window = s ? s->window : NULL;  // of another, whose place this takes
  if (s) let_go();
  else s = malloc(sizeof(Preview));
  if (!s) return;
  uint8_t by = from & BY_APP;
  from &= ~BY_APP;
  *s = (Preview) { .window = window, .type = ASK_ROUTE | by, .from = from, .id = from == ROUTE_TRACKS ? (uint32_t)time(NULL) : id, .e = e, .n = n };
  snprintf(s->name, sizeof s->name, "%s", name ? name : from == ROUTE_BACK ? "Way back" : "");
  if (!window) s->window = ui_screen(draw, clicks, (WindowHandlers) { .appear = appear, .disappear = disappear, .unload = unload });
  send();
  redraw();
}

void route_show(const uint8_t *body, int length) {
  char name[sizeof s->name];
  Reader r = reader(body, length);
  uint8_t from = read_u8(&r);
  uint32_t id = read_u32(&r);
  read_str(&r, name, sizeof name);
  if (r.bad) return;
  vibes_short_pulse();
  app_poke();
  // A walk of the guide is the script's to give.
  route_preview(from == ROUTE_WALK ? from : from | BY_APP, id, 0, 0, name);
}
