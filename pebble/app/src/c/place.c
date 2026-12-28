#include "app.h"
#include "common/words.h"
#include "places.h"
#include "ui.h"

#define AT 20  // metres: any nearer and the way there means nothing
#define ROW_LEFT 14
#define ROW_WIDE (SCREEN - 2 * ROW_LEFT)

// --- Where a place is from here

bool place_away(const Place *p, char *to, int room) {
  to[0] = 0;
  if (!p->e || !here_known()) return false;
  int32_t e = p->e - g_here.fix.e, n = p->n - g_here.fix.n, far = geo_length(e, n);
  if (far < AT) return strcpy(to, "Here");
  words_distance_coarse(to, room, far);
  return strcat(strcat(to, " "), words_point(geo_bearing(e, n)));
}

bool place_doubt(char *to, int room) {
  to[0] = 0;
  char doubt[WORDS_ROOM];
  if (!here_known() || !here_doubt(doubt, sizeof doubt)) return false;
  snprintf(to, room, "Position %s", doubt);
  return true;
}

void place_join(char *to, int room, const char *more) {
  int at = strlen(to);
  snprintf(to + at, room - at, at && more[0] ? ", %s" : "%s", more);
}

const char *place_flag(uint8_t flags) { return flags & PLACE_CLOSED ? "Closed" : flags & PLACE_ALERT ? "Alert" : ""; }

// --- A row of a list

static int name_high(const char *name, GFont font) {
  return graphics_text_layout_get_content_size(name, font, GRect(0, 0, ROW_WIDE, 90), GTextOverflowModeWordWrap, GTextAlignmentCenter).h;
}

void place_row(GContext *ctx, int by, int high, const char *name, const char *first, const char *last, bool warn) {
  if (!by) {
    int lower = first[0] ? 0 : 10;
    if (name_high(name, g_head) < 40) {
      ui_line(ctx, g_head, name, ROW_LEFT, 22 + lower, ROW_WIDE, GTextAlignmentCenter, GColorWhite);
    } else {
      graphics_context_set_text_color(ctx, GColorWhite);
      graphics_draw_text(ctx, name, g_bold, GRect(ROW_LEFT, lower + (name_high(name, g_bold) > 24 ? 5 : 19), ROW_WIDE, 42), GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    }
    ui_line(ctx, g_bold, first, ROW_LEFT, 51, ROW_WIDE, GTextAlignmentCenter, GColorWhite);
    ui_line(ctx, warn ? g_bold : g_body, last, ROW_LEFT, 75 - lower, ROW_WIDE, GTextAlignmentCenter, GColorWhite);
    return;
  }
  if (abs(by) > 1) return;  // only its feet would show, or its head
  // The disc is narrow where a row over the chosen one starts, and where one under it ends.
  int top = by < 0 ? MIDDLE - high / 2 - PLACE_OFF : MIDDLE + high / 2;
  for (int i = 0; i < 2; i++) {
    int y = (by < 0 ? 24 : 6) + i * 20, left, wide = ui_chord(top + y + (by < 0 ? 0 : 13), 3, &left);
    ui_line(ctx, i ? g_body : ui_fit(name, wide), i ? last : name, left, y, wide, GTextAlignmentCenter, warn ? COLOUR_WARN : GColorBlack);
  }
}
