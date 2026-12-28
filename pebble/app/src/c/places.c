#include "places.h"
#include "app.h"
#include "ask.h"
#include "common/words.h"
#include "map_words.h"
#include "routes.h"
#include "ui.h"

#define MOST 30
#define FULL 24          // as many as the phone sends: there may be more
#define MOVED 1000       // metres, for the list to be asked for again
#define AT 20            // metres: any nearer and the way there means nothing
#define NEAR 50000       // metres: an old list with nothing nearer is of somewhere else
#define KEEP_MS 1500     // a write stops the watch, so it waits for the list to be read
#define WORDS 40
#define ROW_LEFT 14
#define ROW_WIDE (SCREEN - 2 * ROW_LEFT)

typedef struct {
  ListSource source;
  List *list;
  uint8_t *body;         // LIST, as the phone sent it
  uint16_t at[MOST];     // where each place is in it
  int length, count;
  uint8_t what, chosen;
  bool asking, kept;     // `kept`: from flash, and the phone has not answered yet
  bool spelled;
  const char *trouble;   // why there is no answer
  uint32_t kept_time;
  int32_t e, n;          // where it was asked for
  AppTimer *write, *later;
  char title[WORDS], words[WORDS];
} Near;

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

// --- The rows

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

static Place get(const Near *l, int i) {
  Place p;
  Reader r = reader(l->body + l->at[i], l->length - l->at[i]);
  read_place(&r, &p);
  return p;
}

static bool finding(const Near *l) { return l->what == LIST_SEARCH; }
static bool nearby(const Near *l) { return l->what <= LIST_WALKS; }
static bool goes_on(const Near *l) { return l->spelled && l->count >= FULL; }

// After what was found come the ways to try again.
static int count(void *context) {
  Near *l = context;
  return l->count + (finding(l) && !l->asking ? 2 : 0);
}

static const char *empty(void *context) {
  Near *l = context;
  if (l->trouble) return l->trouble;
  if (l->asking) return "Looking";
  return nearby(l) ? "None near here" : "Add a GPX file in Bushline's settings on the phone";
}

static int height(void *context, int i, bool on) {
  if (on) ((Near *)context)->chosen = i;
  return on ? PLACE_ON : PLACE_OFF;
}

static bool draw(void *context, int i, GContext *ctx, GRect box, bool on) {
  Near *l = context;
  if (i >= l->count) {
    const char *way = i == l->count ? "Say it" : goes_on(l) ? "Next letter" : "Spell it";
    ui_line(ctx, on ? g_head : g_bold, way, 34, on ? 49 : 24, box.size.w - 68, GTextAlignmentCenter, on ? GColorWhite : GColorBlack);
    return true;
  }
  Place p = get(l, i);
  bool closed = p.flags & PLACE_CLOSED;
  char away[AWAY_ROOM], line[96] = "";
  place_away(&p, away, sizeof away);
  if (p.flags & PLACE_LINE && away[0]) {
    // It is to there, however near the walk itself comes.
    const char *which = p.flags & PLACE_END ? "Ends " : "Starts ";
    int letters = strlen(which);
    memmove(away + letters, away, sizeof away - letters);
    memcpy(away, which, letters);
    away[letters] |= 0x20;  // "here"
  }
  // First, for the end of a line can be cut.
  if (on || closed) strcpy(line, place_flag(p.flags));
  if (!on) {
    place_join(line, sizeof line, away[0] ? away : p.note);
  } else if (!closed) {
    place_join(line, sizeof line, p.note);
    if (p.flags & PLACE_BOOKABLE) place_join(line, sizeof line, "book ahead");
  }
  place_row(ctx, i - l->chosen, PLACE_ON, p.name, away, line, closed);
  return true;
}

// What is found next takes the place of this list.
static void say_again(void *context) {
  Near *l = context;
  l->later = NULL;
  window_stack_remove(list_window(l->list), false);
  find_place();
}
static void spell_again(void *context) {
  Near *l = context;
  l->later = NULL;
  char words[WORDS];
  strcpy(words, goes_on(l) ? l->words : "");
  window_stack_remove(list_window(l->list), false);
  find_spell(words);
}

static void pick(void *context, int i) {
  Near *l = context;
  if (i >= l->count) {
    // Not now, for this list is what called us.
    if (!l->later) l->later = app_timer_register(1, i == l->count ? say_again : spell_again, l);
    return;
  }
  Place p = get(l, i);
  if (p.kind == KIND_ROUTE) route_preview(ROUTE_YOURS, p.id, 0, 0, p.name);
  else if (p.kind == KIND_RECORDED) route_preview(ROUTE_RECORDED, p.id, 0, 0, p.name);
  else card_show(&p);
}

// --- Getting them

static void show(Near *l) {
  char age[WORDS_ROOM];
  if (finding(l)) {
    if (l->trouble) snprintf(l->title, sizeof l->title, "%s", l->trouble);
    else if (l->words[0]) snprintf(l->title, sizeof l->title, l->count || l->asking ? "%s" : "No \"%s\"", l->words);
  } else if (nearby(l) && (!l->count || !place_doubt(l->title, sizeof l->title))) {
    if (l->kept && l->trouble) snprintf(l->title, sizeof l->title, "From %s", words_age(age, sizeof age, time(NULL) - l->kept_time));
    else strcpy(l->title, l->what == LIST_WALKS ? "Walks near here" : "Huts near here");
  }
  layer_mark_dirty(window_get_root_layer(list_window(l->list)));
}

static void index_places(Near *l) {
  Place p;
  Reader r = reader(l->body, l->length);
  read_u8(&r);
  for (l->count = 0; l->count < MOST && reader_left(&r); l->count++) {
    l->at[l->count] = r.at - l->body;
    if (!read_place(&r, &p)) return;
  }
}

static uint32_t away(const Near *l, int i) {
  Place p = get(l, i);
  return geo_length(p.e - g_here.fix.e, p.n - g_here.fix.n);
}

// The nearest first, or none if this is an old list of somewhere else.
static void sort_places(Near *l) {
  for (int i = 1; i < l->count; i++) {
    uint16_t at = l->at[i];
    uint32_t far = away(l, i);
    int j = i;
    for (; j && away(l, j - 1) > far; j--) l->at[j] = l->at[j - 1];
    l->at[j] = at;
  }
  if (l->count && away(l, 0) > NEAR) l->count = l->kept = 0;
}

static void write_kept(void *context) {
  Near *l = context;
  l->write = NULL;
  kept_write(l->body, l->length);
}

static bool take(Near *l, const uint8_t *body, int length) {
  uint8_t *own = malloc(length);
  if (!own) return false;
  memcpy(own, body, length);
  free(l->body);
  l->body = own;
  l->length = length;
  l->kept = false;
  index_places(l);
  if (l->what == LIST_STAYS && l->count) {
    if (l->write) app_timer_cancel(l->write);
    l->write = app_timer_register(KEEP_MS, write_kept, l);
  }
  return true;
}

static void look(Near *l);

static void answered(void *context, const uint8_t *body, int length, const char *trouble) {
  Near *l = context;
  l->asking = false;
  l->trouble = trouble;
  // The answer to an earlier question can cross this one on its way.
  if (!trouble && *body != l->what) look(l);
  else if (!trouble && !take(l, body, length)) l->trouble = "No room for the list";
  show(l);
  list_reload(l->list);
}

static void look(Near *l) {
  l->e = g_here.fix.e;
  l->n = g_here.fix.n;
  if (nearby(l) && !here_known()) {
    const char *advice;
    l->trouble = no_place(&advice);
    if (g_here.fix.time) l->count = l->kept = 0;
    return;
  }
  if (l->kept) sort_places(l);
  l->asking = true;
  l->trouble = NULL;
  uint8_t body[12 + WORDS];
  _Static_assert(sizeof body <= LINK_MOST, "one message");
  Writer w = writer(body, sizeof body);
  put_u8(&w, l->what);
  put_i32(&w, l->e);
  put_i32(&w, l->n);
  if (finding(l)) put_str(&w, l->words);
  ask(ASK_LIST, body, w.at - body, answered, l);
}

static bool moved(const Near *l) {
  return nearby(l) && (!here_known() || geo_length(g_here.fix.e - l->e, g_here.fix.n - l->n) > MOVED);
}

static void heard(void *context, const Event *event) {
  Near *l = context;
  if (event->kind == EVENT_MESSAGE && event->type == TELL_LIST && event->length && event->body[0] == l->what) {
    // The phone has fresher alerts than it answered with.
    if (take(l, event->body, event->length)) list_reload(l->list);
  } else if (!l->asking && (event->kind == EVENT_LINK ? l->trouble != NULL : event->kind == EVENT_FIX && moved(l))) {
    look(l);
    list_reload(l->list);
  }
  show(l);
}

static void closed(void *context) {
  Near *l = context;
  ask_cancel(l);
  app_unlisten(l);
  if (l->later) app_timer_cancel(l->later);
  if (l->write) {
    app_timer_cancel(l->write);
    write_kept(l);
  }
  free(l->body);
  free(l);
}

static void near_push(uint8_t what, const char *words, const char *title, bool spelled) {
  Near *l = calloc(1, sizeof(Near));
  if (!l) return;
  l->what = what;
  l->spelled = spelled;
  snprintf(l->words, sizeof l->words, "%s", words);
  snprintf(l->title, sizeof l->title, "%s", title);
  l->source = (ListSource) { .title = l->title, .count = count, .pick = pick, .closed = closed, .empty = empty, .height = height, .draw = draw };
  if (what == LIST_STAYS && (l->body = kept_read(&l->length, &l->kept_time))) {
    l->kept = true;
    index_places(l);
  }
  l->list = list_push(&l->source, l);
  if (!l->list) {
    free(l->body);
    free(l);
    return;
  }
  app_listen(heard, l);
  if (what != LIST_SEARCH || words[0]) look(l);
  show(l);
  list_reload(l->list);
}

void places_near(void) { near_push(LIST_STAYS, "", "", false); }
void walks_near(void) { near_push(LIST_WALKS, "", "", false); }
void routes_push(void) { near_push(LIST_YOURS, "", "Routes and walks", false); }
void found_push(const char *words, const char *title, bool spelled) { near_push(LIST_SEARCH, words, title, spelled); }
