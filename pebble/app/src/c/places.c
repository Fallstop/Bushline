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
#define NEAR 50000       // metres: an old list with nothing nearer is of somewhere else
#define KEEP_MS 1500     // a write stops the watch, so it waits for the list to be read
#define WORDS 40
#define BY_SCRIPT 1
#define LIBRARY (LIST_BIT + LIST_YOURS)  // what Bushline answers if it has your routes and walks

typedef struct {
  ListSource source;
  List *list;
  uint8_t *body;         // LIST, as the phone sent it
  uint16_t at[2 * MOST];  // where each place is in it, of both lists at first
  int length, count;
  int theirs;            // where the script's places begin in it. Bushline's are before them
  uint8_t what, chosen;
  uint8_t asking;        // whom: BY_SCRIPT, BY_APP
  bool both;             // Bushline has your routes and walks, and the script says only what it lacks
  bool app;              // whether Bushline was there to be asked
  bool kept;             // from flash, and the phone has not answered yet
  bool spelled;
  const char *trouble;   // why there is no answer
  uint32_t kept_time;
  int32_t e, n;          // where it was asked for
  AppTimer *write, *later;
  char title[WORDS], words[WORDS];
} Near;

// --- The rows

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
  if (l->asking) return "Looking";
  if (l->trouble) return l->trouble;
  return nearby(l) ? "None near here" : l->both ? "Save a route in Bushline on the phone" : "Add a GPX file in Bushline's settings on the phone";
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
  if (p.kind < KIND_ROUTE) card_show(&p);
  else route_preview((p.kind == KIND_ROUTE ? ROUTE_YOURS : ROUTE_RECORDED) | (p.flags & BY_APP), p.id, 0, 0, p.name);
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

// Where one of the script's goes among Bushline's: its routes at the top, and a walk after the last that is newer.
// Below 0 if it is there: a walk of the watch's own has the same id with both.
static int among(const Near *l, const Place *p) {
  int to = 0;
  for (int i = 0; i < l->count; i++) {
    Place q = get(l, i);
    if (q.id == p->id && q.kind == p->kind) return -1;
    if (q.kind == KIND_RECORDED ? p->kind == q.kind && q.id > p->id : l->at[i] >= l->theirs) to = i + 1;
  }
  return to;
}

static void index_places(Near *l) {
  Place p;
  Reader r = reader(l->body, l->length);
  read_u8(&r);
  l->count = 0;
  while (reader_left(&r)) {
    int at = r.at - l->body, to = l->count;
    if (!read_place(&r, &p)) break;
    if (l->both && at >= l->theirs) to = among(l, &p);
    if (to < 0) continue;
    if (l->count == 2 * MOST) break;
    for (int i = l->count++; i > to; i--) l->at[i] = l->at[i - 1];
    l->at[to] = at;
  }
  if (l->count > MOST) l->count = MOST;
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

// The places of one, and what the other has beside them, if there is room for that.
static void take(Near *l, const uint8_t *body, int length, const uint8_t *more, int beside) {
  if (length < 1 || beside < 0) return;
  uint8_t *own = malloc(length + beside);
  if (!own && length > 1) own = malloc(length), beside = 0;
  if (!own) {
    l->trouble = "No room for the list";
    return;
  }
  memcpy(own, body, length);
  memcpy(own + length, more, beside);
  // Who has moved down a list stays where they are in it. The nearest is always the first.
  uint32_t on = l->chosen < l->count && (l->chosen || !nearby(l)) ? get(l, l->chosen).id : 0;
  free(l->body);
  l->body = own;
  l->theirs = length;
  l->length = length + beside;
  l->kept = false;
  index_places(l);
  for (int i = 0; on && i < l->count; i++) {
    if (get(l, i).id == on) l->chosen = i;
  }
  if (l->what == LIST_STAYS && l->count) {
    if (l->write) app_timer_cancel(l->write);
    l->write = app_timer_register(KEEP_MS, write_kept, l);
  }
}

static void reload(Near *l) {
  // The list tells anew which row is chosen, by its number.
  int on = l->chosen;
  list_reload(l->list);
  list_choose(l->list, on);
  show(l);
}

static void look(Near *l);

// What the script has sent goes beside what Bushline has, if it is here.
static void take_script(Near *l, const uint8_t *body, int length) {
  bool with = l->both && l->body;
  take(l, with ? l->body : body, with ? l->theirs : 1, body + 1, length - 1);
}

static void answered(void *context, const uint8_t *body, int length, const char *trouble) {
  Near *l = context;
  l->asking &= ~BY_SCRIPT;
  if (trouble) l->trouble = trouble;
  else if (*body != l->what) look(l);  // the answer to an earlier question can cross this one on its way
  else take_script(l, body, length);
  reload(l);
}

static void library(void *context, const uint8_t *body, int length, const char *trouble);

static void ask_for(Near *l, uint8_t by) {
  l->asking |= by;
  // As docs/formats.md has it.
  struct __attribute__((packed)) {
    uint8_t what;
    int32_t e, n;
    uint8_t letters;
    char words[WORDS];
  } body = { l->what, l->what == LIST_YOURS ? l->both : l->e, l->n, strlen(l->words), "" };
  _Static_assert(sizeof body <= LINK_MOST, "one message");
  strcpy(body.words, l->words);
  ask(ASK_LIST | (by & BY_APP), &body, finding(l) ? 10 + body.letters : 9, by == BY_APP ? library : answered, l);
}

static void library(void *context, const uint8_t *body, int length, const char *trouble) {
  Near *l = context;
  l->asking &= ~BY_APP;
  if (trouble) {
    // All that the script has, then. With no phone at all it would only be waited for anew.
    l->both = false;
    l->trouble = link_state() == LINK_AWAY ? trouble : NULL;
    l->app = link_by_app(LIBRARY);
    if (!l->trouble) ask_for(l, BY_SCRIPT);
  } else {
    take(l, body, length, l->body ? l->body + l->theirs : body, l->length - l->theirs);
  }
  reload(l);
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
  l->trouble = NULL;
  l->both = l->app = l->what == LIST_YOURS && link_by_app(LIBRARY);
  if (l->both) ask_for(l, BY_APP);
  ask_for(l, BY_SCRIPT);
}

static bool moved(const Near *l) {
  return nearby(l) && (!here_known() || geo_length(g_here.fix.e - l->e, g_here.fix.n - l->n) > MOVED);
}

static void heard(void *context, const Event *event) {
  Near *l = context;
  bool yours = l->what == LIST_YOURS;
  if (event->kind == EVENT_MESSAGE && event->type == TELL_LIST && event->length && event->body[0] == l->what) {
    // The phone has fresher alerts than it answered with.
    take_script(l, event->body, event->length);
  } else if (!l->asking && ((yours && l->app != link_by_app(LIBRARY)) ||
      (event->kind == EVENT_LINK ? yours || l->trouble : event->kind == EVENT_FIX && moved(l)))) {
    look(l);
  } else {
    show(l);
    return;
  }
  reload(l);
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
    l->theirs = l->length;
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
