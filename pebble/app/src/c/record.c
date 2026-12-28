#include "record.h"
#include "app.h"
#include "ask.h"
#include "common/words.h"
#include "map_screen.h"
#include "phone.h"
#include "ui.h"
#include "walk.h"

#define TOLD_LATER 8  // walks that can wait for the phone
#define SHAPE_TOP 18
#define SHAPE_HIGH 50
#define SHAPE_WIDE 130
#define SHAPE_LEAST 200  // metres: a shorter walk is not drawn larger
#define FIGURES_TOP 114
#define CHOICES_TOP 204

// What ASK_WALK says.
typedef struct __attribute__((packed)) {
  uint8_t state;
  uint32_t started, metres, seconds;
  uint16_t climb, descent;
} Walk;

static uint16_t most16(uint32_t v) { return v < UINT16_MAX ? v : UINT16_MAX; }

static Walk describe(uint8_t state) {
  const TrackTotals *t = &walk_track()->totals;
  return (Walk) { state, t->started, track_metres(walk_track()), t->moving, most16(t->climb), most16(t->descent) };
}

// --- Telling the phone

static int read_ended(Walk *ended) {
  int n = persist_read_data(KEY_ENDED, ended, TOLD_LATER * sizeof(Walk));
  return n > 0 ? n / (int)sizeof(Walk) : 0;
}

static bool write_ended(const Walk *ended, int count) {
  int size = count * sizeof(Walk);
  return size ? persist_write_data(KEY_ENDED, ended, size) == size : persist_delete(KEY_ENDED) >= 0;
}

static void tell_now(void) {
  if (!walk_recording()) return;
  Walk walk = describe(walk_paused() ? WALK_PAUSED : WALK_ON);
  link_send(ASK_WALK, &walk, sizeof walk);
}

static void heard(void *context, const uint8_t *body, int length, const char *trouble) {
  if (trouble || length < 5) {
    tell_now();
    return;
  }
  Walk ended[TOLD_LATER];
  int n = read_ended(ended);
  // The answer may be to the one before, or to what was told of this one while it was recorded.
  if (n && !memcmp(body, ended, 5)) write_ended(ended + 1, n - 1);
  record_tell();
}

void record_tell(void) {
  if (link_state() == LINK_AWAY) return;
  Walk ended[TOLD_LATER];
  if (read_ended(ended)) ask(ASK_WALK, ended, sizeof *ended, heard, NULL);
  else tell_now();
}

static void end(uint8_t state, const char *word) {
  Walk ended[TOLD_LATER + 1];
  int n = read_ended(ended);
  if (n == TOLD_LATER) memmove(ended, ended + 1, --n * sizeof(Walk));
  ended[n] = describe(state);
  if (!write_ended(ended, n + 1)) link_send(ASK_WALK, ended + n, sizeof(Walk));
  walk_end_recording();
  map_screen_here();
  walk_say(word, false);
}

// --- The screen

enum { KEEP, CARRY_ON, THROW, CHOICES };

static Window *s_window;
static uint8_t s_choice, s_choices;
static bool s_asking;  // whether to throw it away after all

static void redraw(void) { layer_mark_dirty(window_get_root_layer(s_window)); }

static void draw_shape(GContext *ctx, const Track *track) {
  TrackSpot spot;
  int32_t west = INT32_MAX, south = INT32_MAX, east = INT32_MIN, north = INT32_MIN;
  for (int at = 0; track_next(track, &at, &spot);) {
    if (spot.e < west) west = spot.e;
    if (spot.e > east) east = spot.e;
    if (spot.n < south) south = spot.n;
    if (spot.n > north) north = spot.n;
  }
  if (west > east) return;
  // Sixteenths of a metre to the pixel.
  int32_t across = (east - west) * 16 / SHAPE_WIDE, down = (north - south) * 16 / SHAPE_HIGH, unit = SHAPE_LEAST * 16 / SHAPE_HIGH;
  if (across > unit) unit = across;
  if (down > unit) unit = down;
  int x = 0, y = 0;
  bool first = true;
  Ink ink = ink_begin(ctx, 0, FIGURES_TOP);
  for (int at = 0; track_next(track, &at, &spot); first = false) {
    int x1 = MIDDLE + (spot.e - (west + east) / 2) * 16 / unit, y1 = SHAPE_TOP + SHAPE_HIGH / 2 - (spot.n - (south + north) / 2) * 16 / unit;
    if (first) ink_disc(&ink, x1, y1, 9, COLOUR_HERE);
    if (first) ink_disc(&ink, x1, y1, 5, GColorWhite);
    if (spot.joined) ink_line(&ink, x, y, x1, y1, 2, COLOUR_HERE);
    x = x1;
    y = y1;
  }
  ink_disc(&ink, x, y, 7, COLOUR_HERE);
  ink_end(ctx, &ink);
}

static void draw_choice(GContext *ctx) {
  static const char *const WORDS[CHOICES] = { "End and keep", "Carry on", "Throw away" };
  const char *text = s_asking ? s_choice ? "Yes, throw away" : "No, go back" : WORDS[s_choice];
  graphics_context_set_fill_color(ctx, s_asking && s_choice ? COLOUR_MARK : GColorBlack);
  graphics_fill_rect(ctx, GRect(0, CHOICES_TOP, SCREEN, SCREEN - CHOICES_TOP), 0, GCornerNone);
  int left, width = ui_chord(CHOICES_TOP + 28, 0, &left);
  ui_line(ctx, g_head, text, left, CHOICES_TOP + 12, width, GTextAlignmentCenter, GColorWhite);
  Ink ink = ink_begin(ctx, CHOICES_TOP, SCREEN);
  // More the one way, and the other.
  int y = CHOICES_TOP + 44;
  ink_triangle(&ink, GPoint(MIDDLE - 18, y), GPoint(MIDDLE - 6, y), GPoint(MIDDLE - 12, y - 6), GColorWhite);
  ink_triangle(&ink, GPoint(MIDDLE + 6, y - 6), GPoint(MIDDLE + 18, y - 6), GPoint(MIDDLE + 12, y), GColorWhite);
  ink_end(ctx, &ink);
}

static void draw(Layer *layer, GContext *ctx) {
  const WalkShown *walk = walk_shown();
  if (!walk) return;
  char figure[4][WORDS_ROOM];
  ui_paper(ctx);
  ui_middle(ctx, g_big, words_distance(figure[0], WORDS_ROOM, walk->metres), 78, GColorBlack);
  draw_choice(ctx);
  // The phone has the line of its walk, and the rest of the figures.
  if (walk->by) {
    ui_readouts(ctx, FIGURES_TOP, (Readout[]) { { "in all", words_elapsed(figure[0], WORDS_ROOM, time(NULL) - walk->started) } }, 1, GColorBlack);
    return;
  }
  const Track *track = walk_track();
  const TrackTotals *t = &track->totals;
  draw_shape(ctx, track);
  // To the last position, for a walk may be ended long after it was over.
  int32_t all = t->heard - t->started;
  if (all < (int32_t)t->moving) all = t->moving;
  ui_readouts(ctx, FIGURES_TOP, (Readout[]) {
    { "walking", words_elapsed(figure[0], WORDS_ROOM, t->moving) },
    { "in all", words_elapsed(figure[1], WORDS_ROOM, all) },
  }, 2, GColorBlack);
  if (s_asking) {
    ui_middle(ctx, g_bold, "Throw this walk away?", 173, COLOUR_WARN);
    return;
  }
  ui_readouts(ctx, FIGURES_TOP + READOUTS_HIGH, (Readout[]) {
    { "up", words_climb(figure[2], WORDS_ROOM, t->climb) },
    { "down", words_climb(figure[3], WORDS_ROOM, t->descent) },
  }, 2, GColorBlack);
}

static void move(int by) {
  int count = s_asking ? 2 : s_choices;
  s_choice = (s_choice + count + by) % count;
  app_poke();
  redraw();
}

static void on_up(ClickRecognizerRef ref, void *context) { move(-1); }
static void on_down(ClickRecognizerRef ref, void *context) { move(1); }

static void on_select(ClickRecognizerRef ref, void *context) {
  if (s_asking && s_choice) end(WALK_DISCARDED, "Walk thrown away");
  else if (!walk_recording() && s_choice == KEEP) {
    map_screen_here();
    phone_do(PHONE_END);
  } else if (!s_asking && s_choice == KEEP) {
    if (track_metres(walk_track())) end(WALK_ENDED, "Walk kept");
    else end(WALK_DISCARDED, "Nothing to keep");
  } else if (!s_asking && s_choice == CARRY_ON) {
    map_screen_here();
    walk_shown_pause(false);
  } else {
    s_asking = !s_asking;
    s_choice = 0;
    redraw();
  }
}

static void clicks(void *context) {
  window_single_click_subscribe(BUTTON_ID_UP, on_up);
  window_single_click_subscribe(BUTTON_ID_DOWN, on_down);
  window_single_click_subscribe(BUTTON_ID_SELECT, on_select);
}

static void on_event(void *context, const Event *event) {
  const WalkShown *walk = walk_shown();
  // The phone's walk may have ended there, or the app may be gone. A route that the phone shows may lie over this.
  if (walk && !walk->old) redraw();
  else if (window_stack_get_top_window() == s_window) map_screen_here();
  else window_stack_remove(s_window, false);
}

static void load(Window *window) { app_listen(on_event, &s_window); }
static void unload(Window *window) {
  app_unlisten(&s_window);
  window_destroy(window);
}

void record_end(void) {
  const WalkShown *walk = walk_shown();
  if (!walk) return;
  s_choices = walk->by ? THROW : CHOICES;
  s_choice = 0;
  s_asking = false;
  s_window = ui_screen(draw, clicks, (WindowHandlers) { .load = load, .unload = unload });
}
