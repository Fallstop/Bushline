#include "app.h"
#include "ask.h"
#include "common/words.h"
#include "compass.h"
#include "map_screen.h"
#include "places.h"
#include "routes.h"
#include "ui.h"

// The card of a place: what is known of it at once, and the rest when the phone answers.

#define ROWS 28
#define FIGURES 2
#define LEFT 28
#define WIDE (SCREEN - 2 * LEFT)
#define KIND (WIDE + 20)  // the same for the line under the name, where the disc is wider

typedef enum { ROW_TOP, ROW_TROUBLE, ROW_GRAVE, ROW_ALERT, ROW_FACT, ROW_TRACKS, ROW_WALK, ROW_MAP, ROW_POINT } RowKind;

typedef struct {
  RowKind kind;
  const char *title, *text;
} Row;

typedef struct {
  List *list;
  Place place;
  uint8_t *body;        // CARD, its text ended in place
  const char *kindly;   // "Serviced hut"
  const char *trouble;
  Readout figures[FIGURES];
  int figure_count, count, chosen;
  uint8_t alerts;
  char room[8], height[WORDS_ROOM];
  Row rows[ROWS];
} Card;

// --- What it says

static void add(Card *c, RowKind kind, const char *title, const char *text) {
  if (c->count < ROWS) c->rows[c->count++] = (Row) { kind, title, text };
}

static void add_ways(Card *c) {
  if (!c->place.e) return;
  if (c->place.kind != KIND_WALK) add(c, ROW_TRACKS, "Walk there", NULL);
  else if (c->place.flags & PLACE_LINE) add(c, ROW_WALK, "Follow", NULL);
  add(c, ROW_MAP, "On the map", NULL);
  add(c, ROW_POINT, "Point the way", NULL);
}

static void add_figure(Card *c, const char *label, const char *figure) {
  if (c->figure_count < FIGURES) c->figures[c->figure_count++] = (Readout) { label, figure };
}

// From what a list knew.
static void guess(Card *c) {
  static const char *const names[] = { [LABEL_HUT] = "Hut", [LABEL_CAMPSITE] = "Campsite", [LABEL_SHELTER] = "Shelter", [KIND_WALK] = "Walk" };
  Place *p = &c->place;
  c->kindly = p->e && p->kind < ARRAY_LENGTH(names) && names[p->kind] ? names[p->kind] : "";
  c->figure_count = c->count = 0;
  c->alerts = p->flags & PLACE_ALERT ? 1 : 0;
  int digits = 0;
  while (p->note[digits] >= '0' && p->note[digits] <= '9') digits++;
  if (p->kind == KIND_WALK) {
    if (p->note[0]) add_figure(c, "", p->note);
  } else if (digits && digits < (int)sizeof c->room) {
    memcpy(c->room, p->note, digits);
    add_figure(c, p->kind == LABEL_CAMPSITE ? "sites" : "bunks", c->room);
  }
  if (p->e && p->height != NO_HEIGHT) add_figure(c, "height", words_height(c->height, sizeof c->height, p->height));
  add(c, ROW_TOP, NULL, NULL);
  if (c->trouble) add(c, ROW_TROUBLE, p->e ? "Alerts not checked" : c->trouble, NULL);
  add_ways(c);
}

// Text of `n` bytes moves over its own length, to leave room for an end.
static const char *end_text(Reader *r, int n) {
  if (r->bad || reader_left(r) < n) {
    r->bad = true;
    return "";
  }
  char *text = (char *)r->at - 1;
  memmove(text, r->at, n);
  text[n] = 0;
  r->at += n;
  return text;
}

static void take(Card *c, const uint8_t *body, int length) {
  uint8_t *own = malloc(length);
  if (!own) return;
  memcpy(own, body, length);
  Reader r = reader(own, length);
  Place p;
  if (!read_place(&r, &p)) {
    free(own);
    return;
  }
  // A walk is at the end it was listed by.
  if (p.kind == KIND_WALK && c->place.e) p.e = c->place.e, p.n = c->place.n, p.flags |= c->place.flags & PLACE_END;
  free(c->body);
  c->body = own;
  c->place = p;
  c->kindly = c->place.note;
  c->trouble = NULL;
  c->figure_count = c->count = 0;
  for (int n = read_u8(&r); n > 0 && !r.bad; n--) {
    const char *label = end_text(&r, read_u8(&r));
    add_figure(c, label, end_text(&r, read_u8(&r)));
  }
  add(c, ROW_TOP, NULL, NULL);
  int notices = read_u8(&r), grave = read_u8(&r), notes = grave + read_u8(&r);
  c->alerts = notices - notes + grave;
  if (!grave) add_ways(c);
  for (int i = 0; i < notices && !r.bad; i++) {
    const char *heading = end_text(&r, read_u8(&r));
    const char *text = end_text(&r, read_u16(&r));
    // Between the two are DOC's words on rivers and tides.
    add(c, i < grave ? ROW_GRAVE : i < notes ? ROW_FACT : ROW_ALERT, heading, text);
    if (i == notices - 1 && !text[0]) c->alerts--;  // only a word on how old they are
    if (i == grave - 1) add_ways(c);
  }
  for (int n = read_u8(&r); n > 0 && !r.bad; n--) add(c, ROW_FACT, end_text(&r, read_u8(&r)), NULL);
}

// --- How it looks

static GSize size(GFont font, const char *text, int width) {
  return graphics_text_layout_get_content_size(text, font, GRect(0, 0, width, 300), GTextOverflowModeWordWrap, GTextAlignmentCenter);
}

static int width(GFont font, const char *text) { return size(font, text, 1000).w; }

static void paragraph(GContext *ctx, GFont font, const char *text, int y, int height, GColor colour) {
  graphics_context_set_text_color(ctx, colour);
  graphics_draw_text(ctx, text, font, GRect(LEFT, y, WIDE, height), GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
}

// The figures side by side, each as wide as it needs, or in lines if that is too much.
static void draw_figures(const Card *c, GContext *ctx, int y) {
  int wide[FIGURES], all = 0, n = c->figure_count;
  for (int i = 0; i < n; i++) {
    int label = width(g_mono, c->figures[i].label), figure = width(g_head, c->figures[i].figure);
    all += wide[i] = (label > figure ? label : figure) + 10;
  }
  ui_rule(ctx, LEFT, y, WIDE, GColorBlack);
  ui_rule(ctx, LEFT, y + READOUTS_HIGH, WIDE, GColorBlack);
  bool labels = n && c->figures[0].label[0] && all <= WIDE;
  for (int i = 0, x = LEFT; i < n; i++) {
    const Readout *f = &c->figures[i];
    if (!labels) {
      ui_line(ctx, g_bold, f->figure, LEFT, y + (n > 1 ? 5 + 18 * i : 15), WIDE, GTextAlignmentCenter, GColorBlack);
      continue;
    }
    int w = wide[i] + (WIDE - all) / n;
    if (i) graphics_fill_rect(ctx, GRect(x, y, 1, READOUTS_HIGH), 0, GCornerNone);
    ui_line(ctx, g_mono, f->label, x, y + 5, w, GTextAlignmentCenter, GColorBlack);
    ui_line(ctx, g_head, f->figure, x, y + 20, w, GTextAlignmentCenter, GColorBlack);
    x += w;
  }
}

static void draw_distance(GContext *ctx, char *away, int y) {
  char *point = away + strlen(away);
  while (point > away && *point != ' ') point--;
  if (point == away) {
    ui_line(ctx, g_head, away, LEFT, y + 8, WIDE, GTextAlignmentCenter, GColorBlack);
    return;
  }
  *point++ = 0;
  int figure = width(g_big, away), x = (SCREEN - figure - 6 - width(g_head, point)) / 2;
  ui_line(ctx, g_big, away, x, y, figure + 4, GTextAlignmentLeft, GColorBlack);
  ui_line(ctx, g_head, point, x + figure + 6, y + 10, 60, GTextAlignmentLeft, GColorBlack);
}

// Its alerts, what it is and whether to book. Nothing here is cut: what does not fit is left
// out, and what it is goes first, for its name mostly says that.
static void draw_kind(const Card *c, GContext *ctx, int y) {
  bool book = (c->place.flags & (PLACE_BOOKABLE | PLACE_CLOSED)) == PLACE_BOOKABLE;
  char line[80] = "";
  if (c->alerts > 1) snprintf(line, sizeof line, "%d alerts", c->alerts);
  else if (c->alerts) strcpy(line, "Alert");
  int at = strlen(line), alerts = width(g_bold, line);
  place_join(line, sizeof line, c->kindly);
  if (book) place_join(line, sizeof line, "book ahead");
  if (alerts + width(g_body, line + at) > KIND) {
    line[at] = 0;
    if (book) place_join(line, sizeof line, at ? "book ahead" : "Book ahead");
  }
  if (at && c->kindly[0] != 'G') line[at + 2] |= 0x20;  // "Alert, standard hut", but "Great Walk hut"
  int x = (SCREEN - alerts - width(g_body, line + at)) / 2;
  ui_line(ctx, g_body, line + at, x + alerts, y, KIND, GTextAlignmentLeft, GColorBlack);
  line[at] = 0;
  ui_line(ctx, g_bold, line, x, y, KIND, GTextAlignmentLeft, COLOUR_WARN);
}

// Draws the top of the card, or with no `ctx` only says how high it is.
static int top(const Card *c, GContext *ctx) {
  const Place *p = &c->place;
  char away[AWAY_ROOM], doubt[AWAY_ROOM];
  int y = 6;
  if (width(g_head, p->name) <= WIDE) {
    if (ctx) ui_line(ctx, g_head, p->name, LEFT, y + 2, WIDE, GTextAlignmentCenter, GColorBlack);
    y += 29;
  } else {
    int high = size(g_bold, p->name, WIDE).h;
    if (high > 44) high = 44;
    if (ctx) paragraph(ctx, g_bold, p->name, y - 5, high + 4, GColorBlack);
    y += high + 3;
  }
  if (p->flags & PLACE_CLOSED) {
    if (ctx) ui_line(ctx, g_head, "Closed", LEFT, y, WIDE, GTextAlignmentCenter, COLOUR_WARN);
    y += 27;
  }
  if (c->kindly[0]) {
    if (ctx) draw_kind(c, ctx, y);
    y += 24;
  }
  if (place_away(p, away, sizeof away)) {
    if (ctx) draw_distance(ctx, away, y + 4);
    y += 42;
    bool start = p->flags & PLACE_LINE && away[0] != 'H';
    if (place_doubt(doubt, sizeof doubt) || start) {
      if (!doubt[0]) strcpy(doubt, p->flags & PLACE_END ? "to its end" : "to its start");
      if (ctx) ui_line(ctx, g_mono, doubt, LEFT, y, WIDE, GTextAlignmentCenter, GColorBlack);
      y += 18;
    }
  }
  if (c->figure_count) {
    if (ctx) draw_figures(c, ctx, y);
    y += READOUTS_HIGH + 8;
  }
  return y;
}

static int count(void *context) { return ((Card *)context)->count; }

static bool lit(const Row *row) { return row->kind > ROW_FACT || (row->text && row->text[0]); }
static GFont font(const Row *row) { return row->kind == ROW_FACT || row->kind == ROW_ALERT ? g_body : g_bold; }

static int high(const Card *c, int i, bool on) {
  const Row *row = &c->rows[i];
  return row->kind == ROW_TOP ? top(c, NULL) : !on ? 40 : row->kind > ROW_FACT ? 58 : size(g_bold, row->title, WIDE).h + 24;
}

static int height(void *context, int i, bool on) {
  Card *c = context;
  if (on) c->chosen = i;
  return high(c, i, on);
}

// Where a row is on the screen: the chosen one is in the middle.
static int row_y(const Card *c, int i) {
  int y = MIDDLE - high(c, c->chosen, true) / 2;
  for (int j = i; j < c->chosen; j++) y -= high(c, j, false);
  for (int j = c->chosen; j < i; j++) y += high(c, j, j == c->chosen);
  return y;
}

static bool draw(void *context, int i, GContext *ctx, GRect box, bool on) {
  Card *c = context;
  const Row *row = &c->rows[i];
  if (on && !lit(row)) {
    // Nothing happens at these.
    graphics_context_set_fill_color(ctx, GColorWhite);
    graphics_fill_rect(ctx, box, 0, GCornerNone);
  }
  GColor ink = on && lit(row) ? GColorWhite : row->kind == ROW_GRAVE || row->kind == ROW_TROUBLE ? COLOUR_WARN : GColorBlack;
  if (row->kind == ROW_TOP) {
    top(c, ctx);
  } else if (!on) {
    int y = row_y(c, i) + (i < c->chosen ? 12 : 30), left, wide = ui_chord(y, 6, &left);
    bool brief = wide < 150 && (row->kind == ROW_GRAVE || row->kind == ROW_ALERT);
    if (wide > 60) ui_line(ctx, font(row), brief ? "Alert" : row->title, left, 14, wide, GTextAlignmentCenter, ink);
  } else if (row->kind > ROW_FACT) {
    ui_line(ctx, g_head, row->title, LEFT, 20, WIDE, GTextAlignmentCenter, ink);
  } else {
    paragraph(ctx, row->kind == ROW_FACT ? g_body : g_bold, row->title, 7, box.size.h - 8, ink);
  }
  return true;
}

// --- What it does

static void go(Card *c, RowKind kind) {
  // The way to the map closes this card.
  Place p = c->place;
  switch (kind) {
    case ROW_TRACKS: route_preview(ROUTE_TRACKS, 0, p.e, p.n, p.name); break;
    case ROW_WALK: route_preview(ROUTE_WALK, p.id, 0, 0, p.name); break;
    case ROW_MAP: map_screen_show(p.e, p.n, p.name); break;
    case ROW_POINT: compass_push(p.name, p.e, p.n); break;
    default: break;
  }
}

static void pick(void *context, int i) {
  Card *c = context;
  // At the top it is the first thing one can do.
  if (!i) while (!lit(&c->rows[i]) && i + 1 < c->count) i++;
  const Row *row = &c->rows[i];
  if (row->text && row->text[0]) text_push(row->title, row->text);
  else go(c, row->kind);
}

static void answered(void *context, const uint8_t *body, int length, const char *trouble) {
  Card *c = context;
  if (!trouble && (length < 4 || memcmp(body, &c->place.id, 4))) {
    // The answer to an earlier question can cross this one on its way.
    ask(ASK_CARD, &c->place.id, 4, answered, c);
    return;
  }
  c->trouble = trouble;
  if (trouble) guess(c);
  else take(c, body, length);
  list_reload(c->list);
}

static void heard(void *context, const Event *event) {
  Card *c = context;
  if (event->kind == EVENT_MESSAGE && event->type == TELL_CARD) answered(c, event->body, event->length, NULL);
  else if (event->kind == EVENT_LINK && c->trouble) ask(ASK_CARD, &c->place.id, 4, answered, c);
  else layer_mark_dirty(window_get_root_layer(list_window(c->list)));
}

static void closed(void *context) {
  Card *c = context;
  ask_cancel(c);
  app_unlisten(c);
  free(c->body);
  free(c);
}

static void look_up(Place *p) {
  int length;
  uint32_t time;
  uint8_t *kept = kept_read(&length, &time);
  if (!kept) return;
  Reader r = reader(kept + 1, length - 1);
  for (Place q; reader_left(&r) && read_place(&r, &q);) {
    if (q.id != p->id) continue;
    q.flags |= p->flags;
    *p = q;
  }
  free(kept);
}

void card_show(const Place *place) {
  static const ListSource SOURCE = { .count = count, .pick = pick, .closed = closed, .height = height, .draw = draw };
  Card *c = calloc(1, sizeof(Card));
  if (!c) return;
  c->place = *place;
  if (!place->note[0]) look_up(&c->place);
  guess(c);
  c->list = list_push(&SOURCE, c);
  if (!c->list) {
    free(c);
    return;
  }
  app_listen(heard, c);
  ask(ASK_CARD, &c->place.id, 4, answered, c);
}

void card_label(const Label *label, int level) {
  Place p = { .id = label->id, .kind = label->kind, .height = label->height, .e = map_east(level, label->x), .n = map_north(level, label->y) };
  Reader r = reader((const uint8_t *)label->name, strlen(label->name));
  read_text(&r, reader_left(&r), p.name, sizeof p.name);
  card_show(&p);
}
