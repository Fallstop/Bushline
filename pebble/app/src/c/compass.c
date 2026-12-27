#include "compass.h"
#include "app.h"
#include "common/steer.h"
#include "common/words.h"
#include "heading.h"
#include "map_words.h"
#include "ui.h"

#define DEGREE(d) ((int32_t)(d) * TRIG_MAX_ANGLE / 360)
#define TICKS 129      // from the middle to the outer end of a tick
#define LETTERS 107    // to the middle of a letter
#define FIGURES 104
#define INDEX 93       // to the point of the mark for where we face, inside the letters
#define EASE_MS 60     // between the steps of a turn
#define THERE 30       // metres
#define LEFT_AGAIN 60

// What says which way we face.
typedef enum { BY_NOTHING, BY_WALKING, BY_ROUGH, BY_COMPASS } Source;

typedef struct {
  Window *window;
  AppTimer *ease;
  char name[44];        // empty with no place to go to
  int32_t e, n;
  bool held, placed;    // a line to walk on, and whether it is known where it starts
  int32_t line, from_e, from_n;
  bool there, told;
  Source by;
  int32_t facing, ring;  // which way we face, and the bearing at the top of the ring now
} Compass;

static Compass *s;

static void redraw(void) { layer_mark_dirty(window_get_root_layer(s->window)); }
static bool aimed(void) { return s->name[0]; }
// Whether the position is good enough to say more of than how old or how poor it is.
static bool sure(void) { return here_known() && !here_stale() && !here_rough(); }
static uint32_t away(void) { return geo_length(s->e - g_here.fix.e, s->n - g_here.fix.n); }

// --- Turning

static Source facing(int32_t *to) {
  HeadingState state = heading_state();
  int32_t course = here_course();
  // A swinging arm is a poor compass, but the best there is to stand still with.
  if (state != HEADING_GOOD && course >= 0) {
    *to = course;
    return BY_WALKING;
  }
  if (state != HEADING_NONE) *to = heading();
  return state == HEADING_GOOD ? BY_COMPASS : state == HEADING_ROUGH ? BY_ROUGH : BY_NOTHING;
}

// The ring turns to where we face in steps, not to jump five times a second.
static void ease(void *context) {
  int32_t by = steer_turn(s->ring, s->facing);
  s->ring = (s->ring + (abs(by) < DEGREE(2) ? by : by * 2 / 5)) & (TRIG_MAX_ANGLE - 1);
  s->ease = s->ring == s->facing ? NULL : app_timer_register(EASE_MS, ease, NULL);
  redraw();
}

static void turned(void) {
  int32_t to = s->facing;
  Source by = facing(&to);
  bool same = by == s->by;
  // With nobody looking it need not be smooth, nor to the degree.
  if (same && abs(steer_turn(s->facing, to)) < DEGREE(app_awake() ? 1 : 2)) return;
  if (s->by == BY_NOTHING || !app_awake()) s->ring = to;
  s->by = by;
  s->facing = to;
  if (!s->ease) ease(NULL);
}

// --- The ring

static GPoint on_ring(int radius, int32_t angle) {
  return GPoint(MIDDLE + (radius * sin_lookup(angle) + TRIG_MAX_RATIO / 2) / TRIG_MAX_RATIO, MIDDLE - (radius * cos_lookup(angle) + TRIG_MAX_RATIO / 2) / TRIG_MAX_RATIO);
}

static void spoke(const Ink *ink, int32_t angle, int from, int to, int width, GColor colour) {
  GPoint a = on_ring(from, angle), b = on_ring(to, angle);
  ink_line(ink, a.x, a.y, b.x, b.y, width, colour);
}

static void letter(const Ink *ink, const Glyphs *g, const char *text, int radius, int32_t angle) {
  GPoint p = on_ring(radius, angle);
  ink_text(ink, g, text, p.x - glyphs_width(g, text) / 2, p.y + glyphs_height(g) / 2, GColorBlack, 0, GColorWhite);
}

// Points out at the rim, its tip `tip` from the middle and `half` its base.
static void marker(const Ink *ink, int32_t angle, int tip, int half, int high, GColor colour) {
  GPoint foot = on_ring(tip - high, angle);
  int dx = half * cos_lookup(angle) / TRIG_MAX_RATIO, dy = half * sin_lookup(angle) / TRIG_MAX_RATIO;
  ink_triangle(ink, on_ring(tip, angle), GPoint(foot.x - dx, foot.y - dy), GPoint(foot.x + dx, foot.y + dy), colour);
  spoke(ink, angle, TICKS - 13, TICKS + 2, 4, colour);
}

static void ring(const Ink *ink, bool known, int32_t goal) {
  int32_t up = s->ring;
  for (int d = 0; d < 360; d += 5) {
    int32_t angle = DEGREE(d) - (known ? up : 0);
    bool major = d % 15 == 0;
    spoke(ink, angle, TICKS, TICKS - (major ? 11 : 6), major ? 2 : 1, major ? GColorBlack : GColorDarkGray);
    if (!known || d % 30 || (goal >= 0 && abs(steer_turn(goal, DEGREE(d))) < DEGREE(14))) continue;
    static const char *const POINTS[] = { "N", "E", "S", "W" };
    char text[4];
    snprintf(text, sizeof text, "%d", d);
    if (d % 90) letter(ink, g_strong, text, FIGURES, angle);
    else letter(ink, g_clock, POINTS[d / 90], LETTERS, angle);
  }
  if (!known) return;
  GColor own = s->by == BY_WALKING ? COLOUR_HERE : COLOUR_MARK;
  if (goal >= 0) {
    // How far there is to turn, along the rim from the one mark to the other.
    int32_t turn = steer_turn(up, goal), step = turn < 0 ? -DEGREE(2) : DEGREE(2);
    for (int32_t a = 0; abs(a) < abs(turn); a += step) {
      GPoint p = on_ring(TICKS - 1, a);
      ink_disc(ink, p.x, p.y, 5, own);
    }
    marker(ink, turn, TICKS - 10, 12, 20, GColorBlack);
  }
  marker(ink, 0, INDEX, 9, 13, own);
  if (s->by == BY_ROUGH) {
    // Hollow while it is not to be trusted.
    const int y = MIDDLE - INDEX;
    ink_triangle(ink, GPoint(MIDDLE, y + 5), GPoint(MIDDLE - 5, y + 11), GPoint(MIDDLE + 5, y + 11), GColorWhite);
  }
}

// --- The words

static const char *north(void) {
  // Declination for the middle of the country, up to 6 degrees out.
  if (!g_here.fix.time) return "rough grid";
  if (!g_here.fix.e) return heading_declination() ? "true" : "magnetic";
  return "grid";
}

static void draw_turn(GContext *ctx, int32_t goal, int y) {
  int turn = steer_turn(s->facing, goal) * 360 / TRIG_MAX_ANGLE, by = (abs(turn) + 2) / 5 * 5;
  char text[24];
  snprintf(text, sizeof text, by <= 5 ? "Straight ahead" : by >= 165 ? "Behind you" : "Turn %s %d°", turn < 0 ? "left" : "right", by);
  ui_middle(ctx, g_bold, text, y, by <= 5 ? COLOUR_GOOD : GColorBlack);
}

// Off the line held, or NULL when that cannot be said.
static const char *aside_words(char *to, int room) {
  if (!s->placed || !sure()) return NULL;
  int32_t de = g_here.fix.e - s->from_e, dn = g_here.fix.n - s->from_n, aside = steer_aside(de, dn, s->line);
  char far[WORDS_ROOM];
  // The position is no better than this.
  if (abs(aside) < 10 || abs(aside) < g_here.fix.accuracy) return geo_length(de, dn) < THERE ? NULL : "On the line";
  snprintf(to, room, "%s %s of the line", words_distance_coarse(far, sizeof far, abs(aside)), aside < 0 ? "left" : "right");
  return to;
}

static void wrist(GContext *ctx, int y) {
  ui_middle(ctx, g_bold, "Roll your wrist", y, COLOUR_WARN);
  ui_middle(ctx, g_body, "to set the compass", y + 20, COLOUR_WARN);
}

static void draw_name(GContext *ctx) {
  int high = graphics_text_layout_get_content_size(s->name, g_bold, GRect(0, 0, 150, 60), GTextOverflowModeWordWrap, GTextAlignmentCenter).h;
  if (high > 40) high = 40;
  graphics_context_set_text_color(ctx, GColorBlack);
  graphics_draw_text(ctx, s->name, g_bold, GRect(55, 94 - high, 150, high + 4), GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
}

// `goal` is where to turn to, or below 0.
static void draw_words(GContext *ctx, int32_t goal) {
  char text[40], figure[WORDS_ROOM];
  bool known = s->by != BY_NOTHING;
  int y = aimed() ? 107 : s->held ? 103 : 111;
  if (aimed()) {
    draw_name(ctx);
    if (goal < 0) {
      const char *advice;
      ui_middle(ctx, g_head, no_place(&advice), 116, GColorBlack);
      return;
    }
    words_distance_coarse(figure, sizeof figure, away());
  } else {
    if (!known && !s->held) {
      wrist(ctx, 116);
      return;
    }
    snprintf(text, sizeof text, "%s%s bearing", s->held ? "hold " : "", north());
    ui_middle(ctx, g_mono, text, y - 17, GColorBlack);
    words_bearing(figure, sizeof figure, s->held ? s->line : s->facing);
  }
  ui_middle(ctx, g_big, figure, y, GColorBlack);
  y += 40;
  bool doubt = aimed() && here_doubt(figure, sizeof figure);
  if (s->there && !doubt) {
    ui_middle(ctx, g_bold, "You are there", y, COLOUR_GOOD);
    return;
  }
  if (goal >= 0 && known) {
    draw_turn(ctx, goal, y);
    y += 21;
  }
  const char *line = s->held ? aside_words(text, sizeof text) : NULL;
  if (doubt) {
    snprintf(text, sizeof text, "Position %s", figure);
    ui_middle(ctx, ui_fit(text, 160), text, y, COLOUR_WARN);
    y += 21;
  } else if (!known || s->by == BY_ROUGH) {
    wrist(ctx, y);
    return;
  } else if (line) {
    ui_middle(ctx, g_body, line, y, GColorBlack);
    y += 20;
  }
  if (s->by == BY_WALKING) strcpy(text, "As you walk");
  else if (aimed()) snprintf(text, sizeof text, "%s %s", words_bearing(figure, sizeof figure, goal), north());
  else if (s->held && line) return;
  else strcpy(text, s->held ? "Up or down to change" : "Select to hold it");
  ui_middle(ctx, g_body, text, y, GColorBlack);
}

static void draw(Layer *layer, GContext *ctx) {
  ui_paper(ctx);
  int32_t goal = s->held ? s->line : -1;
  if (aimed()) goal = here_known() ? geo_bearing(s->e - g_here.fix.e, s->n - g_here.fix.n) : -1;
  Ink ink = ink_begin(ctx, 0, SCREEN);
  ring(&ink, s->by != BY_NOTHING, s->there ? -1 : goal);
  ink_end(ctx, &ink);
  draw_words(ctx, goal);
}

// --- News

static void place_line(void) {
  s->placed = sure();
  s->from_e = g_here.fix.e;
  s->from_n = g_here.fix.n;
}

static void check_there(void) {
  if (!aimed() || !sure()) return;
  uint32_t metres = away();
  s->there = metres <= (s->there ? LEFT_AGAIN : THERE);
  if (!s->there || s->told) return;
  s->told = true;
  if (!g_settings.quiet) vibes_double_pulse();
}

static void on_event(void *context, const Event *event) {
  if (event->kind == EVENT_FIX) {
    if (s->held && !s->placed) place_line();
    check_there();
    turned();
  }
  redraw();
}

static void on_select(ClickRecognizerRef ref, void *context) {
  app_poke();
  if (s->held) {
    s->held = false;
  } else if (aimed() ? here_known() : s->by != BY_NOTHING) {
    s->held = true;
    // A line is held to the degree it is read to.
    s->line = aimed() ? geo_bearing(s->e - g_here.fix.e, s->n - g_here.fix.n) : DEGREE((s->facing * 360 + TRIG_MAX_ANGLE / 2) / TRIG_MAX_ANGLE % 360);
    place_line();
  }
  redraw();
}

// Sets the line to a bearing taken off a map.
static void change(int degrees) {
  app_poke();
  if (!s->held || aimed()) return;
  int now = (s->line * 360 + TRIG_MAX_ANGLE / 2) / TRIG_MAX_ANGLE;
  s->line = DEGREE((now + degrees + 360) % 360);
  place_line();
  redraw();
}
static void on_up(ClickRecognizerRef ref, void *context) { change(1); }
static void on_down(ClickRecognizerRef ref, void *context) { change(-1); }

static void clicks(void *context) {
  window_single_click_subscribe(BUTTON_ID_SELECT, on_select);
  window_single_repeating_click_subscribe(BUTTON_ID_UP, 60, on_up);
  window_single_repeating_click_subscribe(BUTTON_ID_DOWN, 60, on_down);
}

static void appear(Window *window) {
  s->window = window;
  app_listen(on_event, s);
  heading_watch(turned, DEGREE(1));
  check_there();
  turned();
}

static void disappear(Window *window) {
  app_unlisten(s);
  heading_watch(NULL, 0);
  if (s->ease) app_timer_cancel(s->ease);
  s->ease = NULL;
}

static void unload(Window *window) {
  window_destroy(window);
  free(s);
  s = NULL;
}

void compass_push(const char *name, int32_t e, int32_t n) {
  if (s || !(s = calloc(1, sizeof *s))) return;
  if (name) snprintf(s->name, sizeof s->name, "%s", name);
  s->e = e;
  s->n = n;
  s->window = ui_screen(draw, clicks, (WindowHandlers) { .appear = appear, .disappear = disappear, .unload = unload });
}
