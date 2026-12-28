#include "face.h"
#include "common/labels.h"
#include "common/scratch.h"
#include "common/sky.h"
#include "common/tile.h"
#include "common/words.h"
#include "large.h"
#include "relief.h"

#define EDGE 136       // where the ground takes over from the time
#define DATE_LINE 35
#define TIME_LINE 102
#define LINE_LINE 122
// With no map the time is larger, and in the middle.
#define DATE_ALONE 72
#define TIME_ALONE 165
#define LINE_ALONE 199
#define UNDER 22       // from the line to the one under it
#define FADE 16        // rows over which the ground comes up to its full colours

#define WIDEST 240     // of the line under the time
#define REACH 3000     // metres to a place whose name it is, and twice that to a hut or a town

#define RING 14        // the minutes, round the rim
#define LINE_OVER 64   // the words, when the long hand is under the middle
#define LINE_UNDER 209
#define WIDEST_ROUND 162
#define WIDEST_SMALL 178  // of a name there, in the small type
#define HOUR_LONG 52
#define HOUR_WIDE 19
#define MINUTE_LONG 107
#define MINUTE_WIDE 9

#define LOW_BATTERY 20

static Glyphs *s_time, *s_text, *s_plain, *s_strong;
static uint32_t s_time_is;       // the resource s_time is made of
static char s_name[LABEL_ROOM];  // of where we are
static bool s_blank;             // nothing of the map has come yet
static char s_clock[8];          // the time that a large look has on the screen, if that is the last there was

void face_open(void) {
  map_open(RESOURCE_ID_PRIORS, MAP_BLOCKS);
}

// The large looks have no words, and leave the memory to others.
static void fonts(bool wanted) {
  if (wanted) {
    if (!s_text) s_text = glyphs_load(RESOURCE_ID_TEXT);
    if (!s_plain) s_plain = glyphs_load(RESOURCE_ID_PLAIN);
    if (!s_strong) s_strong = glyphs_load(RESOURCE_ID_STRONG);
    return;
  }
  free(s_time);
  free(s_text);
  free(s_plain);
  free(s_strong);
  s_time = s_text = s_plain = s_strong = NULL;
}

void face_close(void) {
  fonts(false);
  relief_close();
  map_close();
}

// Quick View would hide the large figures, and where the hands point. Then the time is in smaller figures.
static int layout_of(const Face *face) {
  int layout = face->settings.layout;
  return layout != LAYOUT_RULED && face->visible < SCREEN ? LAYOUT_FADED : layout;
}

static bool is_large(int layout) { return layout >= LAYOUT_TOPO_STACKED; }

static Large large_of(int layout) {
  return (Large) { .stacked = layout == LAYOUT_TOPO_STACKED || layout == LAYOUT_WHITE_STACKED, .white = layout >= LAYOUT_WHITE_STACKED };
}

// The faded ground stays pale until under the line, where there is room for that.
static int edge_of(const Face *face) {
  return face->settings.layout == LAYOUT_RULED || face->visible < SCREEN ? EDGE : EDGE + 8;
}

bool face_view(const Face *face, const Place *place, MapView *view) {
  if (!place->fix.time || !place->fix.e) return false;
  int level = face->settings.level, layout = layout_of(face);
  int me = layout == LAYOUT_HANDS || is_large(layout) ? MIDDLE : (EDGE + face->visible) / 2 - 3;
  *view = (MapView) {
    .level = level,
    .x = map_x(level, place->fix.e),
    .y = map_y(level, place->fix.n) - (me - MIDDLE),
    .top = layout == LAYOUT_RULED ? EDGE : 0,
    .bottom = face->visible,
  };
  return true;
}

// The looks that do not draw the relief leave its memory to others.
static void relief(bool wanted) {
  if (wanted) relief_open();
  else relief_close();
}

int face_contours(const Face *face, const MapView *view) {
  Large large = large_of(layout_of(face));
  relief(large.white);
  int apart = large_apart(&large);
  return large.white && !relief_has(view, apart) ? apart : 0;
}

// Whether the store has no tile to draw any of a view from, however coarse.
static bool blank(const MapView *view) {
  TileKey keys[MAP_TILES];
  for (int i = map_tiles(view, keys) - 1; i >= 0; i--) {
    for (int up = 0; up <= 3 && view->level + up < LEVELS; up++) {
      if (store_has(tile_key(view->level + up, tile_x(keys[i]) >> up, tile_y(keys[i]) >> up))) return false;
    }
  }
  return true;
}

static void centred(const Ink *ink, const Glyphs *g, const char *text, int x, int y, GColor colour, int reach) {
  ink_text(ink, g, text, x - glyphs_width(g, text) / 2, y, colour, reach, GColorWhite);
}

// The day, and beside it what is left of the battery when that is little.
static void draw_date(const Ink *ink, const struct tm *t, int y, int reach) {
  char date[24], left[8] = "";
  // %e puts a space before a single figure.
  strftime(date, sizeof date, t->tm_mday < 10 ? "%a%e %b" : "%a %e %b", t);
  BatteryChargeState battery = battery_state_service_peek();
  if (battery.charge_percent <= LOW_BATTERY && !battery.is_charging) snprintf(left, sizeof left, "  %d%%", battery.charge_percent);
  int wide = glyphs_width(s_text, date), x = MIDDLE - (wide + glyphs_width(s_text, left)) / 2;
  ink_text(ink, s_text, date, x, y, GColorBlack, reach, GColorWhite);
  ink_text(ink, s_text, left, x + wide, y, GColorDarkCandyAppleRed, reach, GColorWhite);
}

typedef struct {
  int32_t x, y, away;
  int widest;
} Nearest;

static bool nearer(void *context, const Label *l) {
  Nearest *n = context;
  if (l->kind == LABEL_SPOT || l->kind == LABEL_STREAM || !l->name[0]) return true;
  int32_t dx = l->x - n->x, dy = l->y - n->y, away = dx * dx + dy * dy;
  // Where people stay says more than what the land is called.
  if (l->kind == LABEL_HUT || l->kind == LABEL_TOWN) away /= 4;
  if (away >= n->away) return true;
  n->away = away;
  // Where there is no room for it, the name of another place would be wrong.
  strcpy(s_name, glyphs_width(s_strong, l->name) > n->widest ? "" : l->name);
  return true;
}

static void find_name(const Fix *fix, const MapView *view, int widest) {
  int reach = REACH / map_metres(view->level);
  if (reach > 200) reach = 200;
  Nearest n = { .x = map_x(view->level, fix->e), .y = map_y(view->level, fix->n), .away = reach * reach, .widest = widest };
  s_name[0] = 0;
  labels_each(view, nearer, &n);
}

static void line_text(const Face *face, bool map, const struct tm *t, int widest, char *to, int room) {
  const Fix *fix = &face->place.fix;
  int line = face->settings.line;
  bool of_place = line <= LINE_GRID;
  to[0] = 0;
  int steps = face->steps;
  if (line == LINE_STEPS && steps >= 0) {
    snprintf(to, room, steps < 1000 ? "%d steps" : "%d,%03d steps", steps < 1000 ? steps : steps / 1000, steps % 1000);
  }
  if (!fix->time) return;
  if (line == LINE_SUN) {
    SkyTimes sky = sky_times(t->tm_year + 1900, t->tm_mon + 1, t->tm_mday, face->place.lat_e5, face->place.lon_e5, t->tm_gmtoff / 60);
    int minute = t->tm_hour * 60 + t->tm_min;
    bool rise = minute < sky.sunrise || minute >= sky.sunset;
    if (sky.sunset != SKY_NEVER) {
      strcpy(to, rise ? "Sunrise " : "Sunset ");
      // The clocks may change before it.
      time_t then = time(NULL) + ((rise ? sky.sunrise : sky.sunset) - minute + 1440) % 1440 * 60;
      const struct tm *at = localtime(&then);
      words_clock(to + strlen(to), room - strlen(to), at->tm_hour * 60 + at->tm_min, clock_is_24h_style());
    }
  }
  if (line == LINE_PLACE && map) strcpy(to, s_name);
  if (line == LINE_GRID) words_sheet(to, room, fix->e, fix->n);
  // Where nothing has a name, the height says the most.
  if ((line == LINE_HEIGHT || (line == LINE_PLACE && !to[0])) && fix->height > 0) words_height(to, room, fix->height);
  // What the wearer chose stands where the place makes no odds to it. The mark on the map is hollow then.
  if (!of_place && to[0]) return;
  // A hollow mark on the map says why it is.
  if (face_rough(fix) && (map || of_place)) snprintf(to, room, "Within %d km", (fix->accuracy + 999) / 1000);
  int used = strlen(to);
  if (!face->old || !(map || (of_place && used))) return;
  char age[WORDS_ROOM];
  words_age(age, sizeof age, time(NULL) - fix->time);
  if (of_place && used) snprintf(to + used, room - used, " · %s", age);
  if (!of_place || !used || glyphs_width(s_text, to) > widest) snprintf(to, room, "Here %s", age);
}

// The edge between the time and the ground is a ruler of the ground.
static void ruler(const Ink *ink, int level) {
  const int from = 6, step = 250 << level;
  ink_line(ink, 0, EDGE - 1, SCREEN, EDGE - 1, 2, GColorBlack);
  for (int i = 0;; i++) {
    int x = from + i * step / 5 / map_metres(level);
    if (x > SCREEN - from) break;
    ink_line(ink, x, EDGE - 1, x, EDGE - (i % 5 ? 4 : 7), i % 5 ? 1 : 2, GColorBlack);
  }
}

static void rows(Ink *ink, int top, int bottom) {
  ink->top = top;
  ink->bottom = bottom;
}

static void me(const Ink *ink, const Face *face, const MapView *view) {
  int32_t x, y;
  bool unsure = face->old || face_rough(&face->place.fix);
  map_point(view, face->place.fix.e, face->place.fix.n, &x, &y);
  ink_disc(ink, x, y, 19, GColorWhite);
  ink_disc(ink, x, y, 15, unsure ? GColorBlack : GColorBlue);
  // In sunlight a hollow mark tells more than another colour.
  if (unsure) ink_disc(ink, x, y, 9, GColorWhite);
}

static void ground(Ink *ink, const Face *face, const MapView *view, int edge) {
  // Quick View does not reach the bottom of the disc.
  ink_fill(ink->pixels + view->bottom * SCREEN, (SCREEN - view->bottom) * SCREEN, GColorWhite);
  rows(ink, edge, view->bottom);
  map_draw(ink, view, THEME_DAY);
  int32_t x, y;
  map_point(view, face->place.fix.e, face->place.fix.n, &x, &y);
  GRect keep = GRect(x - 10, y - 10, 20, 20);
  labels_draw(ink, view, s_plain, s_strong, &keep, 1);
  me(ink, face, view);
}

// Pale under the time, and up to its full colours where the time ends.
static void pale_ground(Ink *ink, const MapView *view, int edge) {
  static const uint8_t ORDER[4][4] = { { 0, 8, 2, 10 }, { 12, 4, 14, 6 }, { 3, 11, 1, 9 }, { 15, 7, 13, 5 } };
  rows(ink, 0, edge);
  map_draw(ink, view, THEME_FAINT);
  enum { AT_ONCE = 8 };
  uint8_t (*pale)[SCREEN] = (uint8_t (*)[SCREEN])g_scratch;
  _Static_assert(AT_ONCE * SCREEN <= sizeof g_scratch, "room for the rows");
  for (int y = edge - FADE; y < edge; y++) {
    uint8_t *row = ink->pixels + y * SCREEN, *was = pale[(y - edge + FADE) % AT_ONCE];
    if (was == pale[0]) {
      memcpy(pale, row, AT_ONCE * SCREEN);
      rows(ink, y, y + AT_ONCE);
      map_draw(ink, view, THEME_DAY);
    }
    int full = (y - edge + FADE) * 16 / FADE;
    for (int x = 0; x < SCREEN; x++) {
      if (ORDER[y & 3][x & 3] >= full) row[x] = was[x];
    }
  }
}

static GPoint out(int length, int32_t angle) {
  return GPoint(MIDDLE + sin_lookup(angle) * length / TRIG_MAX_RATIO, MIDDLE - cos_lookup(angle) * length / TRIG_MAX_RATIO);
}

static void hands(const Ink *ink, const struct tm *t) {
  GPoint hour = out(HOUR_LONG, TRIG_MAX_ANGLE * (t->tm_hour % 12 * 60 + t->tm_min) / 720);
  GPoint minute = out(MINUTE_LONG, TRIG_MAX_ANGLE * t->tm_min / 60);
  // Clear of the map first. Where one lies on the other there is only a thin line between them.
  ink_line(ink, MIDDLE, MIDDLE, minute.x, minute.y, MINUTE_WIDE + 6, GColorWhite);
  ink_line(ink, MIDDLE, MIDDLE, hour.x, hour.y, HOUR_WIDE + 6, GColorWhite);
  ink_line(ink, MIDDLE, MIDDLE, hour.x, hour.y, HOUR_WIDE, GColorBlack);
  ink_line(ink, MIDDLE, MIDDLE, minute.x, minute.y, MINUTE_WIDE + 2, GColorWhite);
  ink_line(ink, MIDDLE, MIDDLE, minute.x, minute.y, MINUTE_WIDE, GColorBlack);
}

static void ring(const Ink *ink) {
  for (int y = 0; y < SCREEN; y++) {
    int from, to, dy = y - MIDDLE, in = MIDDLE - RING;
    ink_span(y, &from, &to);
    int half = dy * dy < in * in ? geo_root(in * in - dy * dy) : 0;
    ink_fill(ink->pixels + y * SCREEN + from, MIDDLE - half - from, GColorWhite);
    ink_fill(ink->pixels + y * SCREEN + MIDDLE + half, to - MIDDLE - half, GColorWhite);
  }
  for (int i = 0; i < 60; i++) {
    int32_t angle = TRIG_MAX_ANGLE * i / 60;
    GPoint a = out(MIDDLE - 3, angle), b = out(MIDDLE - (i % 5 ? 7 : 12), angle);
    ink_line(ink, a.x, a.y, b.x, b.y, i % 5 ? 1 : i % 15 ? 3 : 5, GColorBlack);
  }
}

static void draw_hands(Ink *ink, const Face *face, const MapView *view, const struct tm *t, const char *line) {
  rows(ink, 0, SCREEN);
  if (view) {
    // Black is for the hands, which would be lost among the streets of a town.
    Theme quiet;
    memcpy(quiet, THEME_DAY, sizeof quiet);
    memcpy(quiet[CLASS_INK], THEME_FAINT[CLASS_INK], 2 * sizeof quiet[0]);
    memcpy(quiet[CLASS_URBAN], THEME_FAINT[CLASS_URBAN], sizeof quiet[0]);
    map_draw(ink, view, quiet);
  } else {
    ink_fill(ink->pixels, SCREEN * SCREEN, GColorWhite);
  }
  ring(ink);
  hands(ink, t);
  // On the side the long hand is not. The short one does not reach them.
  bool over = t->tm_min >= 15 && t->tm_min < 45;
  int y = over ? LINE_OVER : LINE_UNDER;
  centred(ink, glyphs_width(s_text, line) > WIDEST_ROUND ? s_strong : s_text, line, MIDDLE, y, GColorBlack, 2);
  draw_date(ink, t, !line[0] ? y : over ? y - 20 : y + 20, 2);
  if (view) {
    me(ink, face, view);
    return;
  }
  ink_disc(ink, MIDDLE, MIDDLE, 19, GColorWhite);
  ink_disc(ink, MIDDLE, MIDDLE, 15, GColorBlack);
}

static const Glyphs *figures(uint32_t resource) {
  if (s_time_is != resource || !s_time) {
    free(s_time);
    s_time = glyphs_load(resource);
    s_time_is = resource;
  }
  return s_time;
}

// A day has 24 hours or twice 12, as the wearer set it. Twelve stand with no 0 before them.
static void clock_text(char *to, int room, const struct tm *t) {
  if (clock_is_24h_style()) words_clock(to, room, t->tm_hour * 60 + t->tm_min, true);
  else snprintf(to, room, "%d:%02d", (t->tm_hour + 11) % 12 + 1, t->tm_min);
}

static void draw_figures(Ink *ink, const Face *face, const MapView *view, const struct tm *t, const char *line, const char *under, bool all) {
  char clock[8];
  bool ruled = face->settings.layout == LAYOUT_RULED;
  bool alone = !view && face->visible == SCREEN;
  int reach = view && !ruled ? 3 : 0, edge = view ? edge_of(face) : SCREEN;
  if (view && all) ground(ink, face, view, edge);
  if (reach) pale_ground(ink, view, edge);
  else ink_fill(ink->pixels, edge * SCREEN, GColorWhite);
  rows(ink, 0, edge);
  if (view && ruled) ruler(ink, view->level);
  clock_text(clock, sizeof clock, t);
  centred(ink, figures(alone ? RESOURCE_ID_BIG : RESOURCE_ID_TIME), clock, MIDDLE, alone ? TIME_ALONE : TIME_LINE, GColorBlack, reach);
  draw_date(ink, t, alone ? DATE_ALONE : DATE_LINE, reach ? 2 : 0);
  int y = alone ? LINE_ALONE : LINE_LINE;
  centred(ink, glyphs_width(s_text, line) > WIDEST ? s_strong : s_text, line, MIDDLE, y, GColorBlack, reach ? 2 : 0);
  centred(ink, s_text, under, MIDDLE, y + UNDER, GColorBlack, 0);
}

void face_draw(GContext *ctx, const Face *face, bool all) {
  static const char NO_MAP[] = "No map yet";
  time_t now = time(NULL);
  struct tm today = *localtime(&now), *t = &today;
  char line[LABEL_ROOM + WORDS_ROOM];
  const char *under = "";

  Ink ink = ink_begin(ctx, 0, SCREEN);
  MapView held, *view = face_view(face, &face->place, &held) ? &held : NULL;
  int layout = layout_of(face);
  bool hands = layout == LAYOUT_HANDS;
  if (view && all) {
    while (map_fill(view, MAP_TILES, true) == MAP_MORE) {}
    map_spare();
    s_blank = blank(view);
  }
  bool no_map = view && s_blank, large = view && !no_map && is_large(layout);
  fonts(!large);
  if (all) relief(large_of(layout).white);
  if (view && all && !large) find_name(&face->place.fix, view, hands ? WIDEST_SMALL : WIDEST);
  if (no_map) view = NULL;
  if (large) {
    char clock[sizeof s_clock];
    Large look = large_of(layout);
    clock_text(clock, sizeof clock, t);
    large_draw(&ink, view, &look, clock, !all && s_clock[0] ? s_clock : NULL);
    strcpy(s_clock, clock);
    ink_end(ctx, &ink);
    return;
  }
  s_clock[0] = 0;
  line_text(face, view, t, hands ? WIDEST_ROUND : WIDEST, line, sizeof line);
  // With hands there is room for one, and what the wearer chose stands.
  if (no_map && (!line[0] || (hands && face->settings.line == LINE_PLACE))) strcpy(line, NO_MAP);
  else if (no_map) under = NO_MAP;
  if (face->trouble && (face->old || !face->place.fix.time)) strcpy(line, face->trouble);
  if (hands) draw_hands(&ink, face, view, t, line);
  else draw_figures(&ink, face, view, t, line, under, all);
  ink_end(ctx, &ink);
}
