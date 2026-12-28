#include "map_words.h"
#include "app.h"
#include "fetch.h"
#include "phone.h"
#include "ui.h"
#include "walk.h"

#define SETTLED 5      // seconds after the app opens: until then the phone may yet speak
#define FIRST_TAKES 180  // and then the first position is late

static int since_opened(void) {
  static time_t s_opened;
  if (!s_opened) s_opened = time(NULL);
  return time(NULL) - s_opened;
}

const char *here_why(void) {
  if (link_state() == LINK_AWAY) return since_opened() < SETTLED ? NULL : "No phone";
  return g_trouble == SORRY_NO_PERMISSION ? "Location is off" : NULL;
}

const char *no_place(const char **advice) {
  if (g_here.fix.time && !g_here.fix.e) {
    *advice = "It has New Zealand's main islands only.";
    return "Off the map";
  }
  const char *why = here_why();
  if (why) {
    *advice = link_state() == LINK_AWAY ? "The position comes from the phone." : "Turn it on for the phone and the Pebble app.";
    return why;
  }
  if (g_trouble || since_opened() > FIRST_TAKES) {
    *advice = "The phone needs a view of the sky.";
    return "No position yet";
  }
  *advice = "The first position can take a minute outside.";
  return "Finding you";
}

void no_place_draw(GContext *ctx) {
  const char *advice;
  ui_paper(ctx);
  ui_middle(ctx, g_head, no_place(&advice), 92, GColorBlack);
  graphics_context_set_text_color(ctx, GColorBlack);
  graphics_draw_text(ctx, advice, g_body, GRect(38, 120, 184, 80), GTextOverflowModeWordWrap, GTextAlignmentCenter, NULL);
}

static void band(GContext *ctx, const char *text, GColor colour) {
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, GRect(0, 34, SCREEN, 30), 0, GCornerNone);
  ui_rule(ctx, 0, 34, SCREEN, GColorBlack);
  ui_rule(ctx, 0, 63, SCREEN, GColorBlack);
  // "The phone did not answer" needs all of it.
  int left, width = ui_chord(43, 2, &left);
  ui_line(ctx, ui_fit(text, width), text, left, 43, width, GTextAlignmentCenter, colour);
}

void news_draw(GContext *ctx, bool placed) {
  const char *news = walk_notice();
  const WalkShown *walk = walk_shown();
  // The map would show it at the clock. The phone may have a position for its own walk.
  if (!placed && walk && !walk->old) ui_middle(ctx, g_bold, walk->paused ? "Paused" : walk->by ? "Recording" : g_here.fix.time ? "Not recording here" : "Recording waits", 196, COLOUR_MARK);
  if (news) band(ctx, news, GColorBlack);
  else if (placed && g_no_tiles) band(ctx, link_state() == LINK_AWAY ? "No map without a phone" : "No map without signal", COLOUR_WARN);
}
