#include "link.h"

#define WAITING (FOR_APP ? 10 : 8)
#define OUTBOX 256
#define HELLO_AFTER 2500  // the script says it is ready by itself, unless that came too early for us
#define PATIENCE 30000
#define HELLOS 6  // each waited for twice as long as the last; then only when there is something to ask
#define HOPE 1500       // for the app, if it came last time: to ask the script meanwhile is work done twice
#define SILENT 6000     // of an app that owes an answer
#define DOUBTS 3        // silences without an answer between them, and it is asked no more
#define KEY_ANSWERS 98  // what the app answered last time
// The inbox, beside the longest body: its type and heads take up to 24. With two who answer, a position
// and an acknowledgement from each may lie there too, and what does not fit is lost.
#define BESIDE (FOR_APP ? 126 : 24)
_Static_assert(25 + LINK_MOST <= OUTBOX, "a body, its type, the room we have, and their heads");

typedef struct {
  uint8_t type;  // 0: free. With BY_APP it is for the app alone
  uint8_t went;  // as what it last went out: its type, with BY_APP if that was to the app
  bool heard;    // the phone has it, and has not answered yet
  bool passed;   // the app does not have this, so it is for the script
  uint8_t *body;
  uint16_t length;
  uint16_t turn;
} Waiting;

static Waiting s_waiting[WAITING];
static uint16_t s_turn;
static uint8_t s_sending;  // as what the one on its way went out, or 0
static uint16_t s_sending_turn;
static uint8_t s_failures[2], s_hellos;  // of what was for the script, and for the app
static LinkState s_state;  // of the script
static enum { APP_AWAY, APP_HOPED, APP_THERE } s_app;
static uint32_t s_answers;  // what the app answers when it is there, a bit for each type
static uint8_t s_doubts;
static bool s_owes;  // the app has been asked something, and has not said anything since
static LinkTake s_take;
static void (*s_change)(void);
static AppTimer *s_timer, *s_silence;
static int s_inbox;

static void pump(void);

bool link_by_app(uint8_t type) { return FOR_APP && s_app && s_answers >> type & 1; }
bool link_app(void) { return FOR_APP && s_app == APP_THERE; }
LinkState link_state(void) { return link_app() && s_answers ? LINK_THERE : s_state; }

// The tiles of one question come in several messages, from either. The answer to any other is one.
static bool in_parts(uint8_t type) { return FOR_APP && (type == ASK_TILES || type == ASK_KEEP); }
static bool with_app(uint8_t type) { return FOR_APP && type & BY_APP; }
static bool for_app(const Waiting *w) { return with_app(w->type) || (!w->passed && link_by_app(w->type)); }

static Waiting *find(uint8_t type) {
  for (Waiting *w = s_waiting; w < s_waiting + WAITING; w++) {
    if (w->type == type) return w;
  }
  return NULL;
}

static void clear(Waiting *w) {
  free(w->body);
  *w = (Waiting) { 0 };
}

static void set_state(LinkState state) {
  if (state == s_state) return;
  s_state = state;
  s_change();
}

// --- Sending

static bool busy(void) { return s_sending || !connection_service_peek_pebblekit_connection(); }

static bool send(uint8_t type, const uint8_t *body, int length) {
  DictionaryIterator *out;
  if (app_message_outbox_begin(&out) != APP_MSG_OK) return false;
  dict_write_uint8(out, MESSAGE_KEY_Type, type);
  dict_write_uint16(out, MESSAGE_KEY_Room, s_inbox);
  dict_write_data(out, MESSAGE_KEY_Body, body, length);
  s_sending = type;
  if (app_message_outbox_send() == APP_MSG_OK) return true;
  s_sending = 0;
  return false;
}

static void later(void *context);

static void wait(uint32_t ms) {
  if (s_timer) app_timer_cancel(s_timer);
  s_timer = app_timer_register(ms, later, NULL);
}

static void greet(void) {
  if (s_hellos == HELLOS) return;
  // What is on its way to the app says nothing of the script, which is still to be asked.
  if (with_app(s_sending)) wait(200);
  if (busy()) return;
  uint8_t hello = PROTOCOL;
  send(ASK_HELLO, &hello, 1);
  wait(PATIENCE << s_hellos++);
}

static void later(void *context) {
  s_timer = NULL;
  if (s_state == LINK_AWAY) greet();
  pump();
}

// Sends the oldest of those whose turn it is, if there is somebody to answer it.
static void pump(void) {
  if (busy()) return;
  Waiting *next = NULL;
  for (Waiting *w = s_waiting; w < s_waiting + WAITING; w++) {
    if (!w->type || w->heard || (for_app(w) ? !link_app() : s_state == LINK_AWAY)) continue;
    if (!next || (uint16_t)(s_turn - w->turn) > (uint16_t)(s_turn - next->turn)) next = w;
  }
  if (!next) return;
  s_sending_turn = next->turn;
  next->went = for_app(next) ? next->type | BY_APP : next->type;
  if (!send(next->went, next->body, next->length)) wait(200);
}

// Something is for the script, and it is not there: it may be if asked.
static void want_script(void) {
  if (s_state == LINK_THERE || s_hellos <= 1) return;
  s_hellos = 1;
  greet();
}

// The bit for it in what the app answers.
static uint8_t which(uint8_t type, const uint8_t *body) {
  type &= ~BY_APP;
  return type == ASK_ROUTE ? ROUTE_BIT + *body : type == ASK_LIST ? LIST_BIT + *body : type;
}

void link_forget(uint8_t type) {
  Waiting *w = find(type);
  if (w) clear(w);
}

bool link_waits(uint8_t type) { return find(type); }

// It is for the app alone, which does not answer it.
static void fail(Waiting *w) {
  uint8_t sorry[] = { w->type & ~BY_APP, SORRY_NO_ANSWER };
  link_forget(w->type);
  s_take(TELL_SORRY | BY_APP, sorry, sizeof sorry);
}

void link_send(uint8_t type, const void *body, int length) {
  link_forget(type);
  Waiting *w = find(0);
  uint8_t *copy = w ? malloc(length + 1) : NULL;
  if (!copy) return;
  memcpy(copy, body, length);
  *w = (Waiting) { .type = type, .body = copy, .length = length, .turn = ++s_turn };
  if (!for_app(w)) want_script();
  else if (with_app(type) && !link_by_app(which(type, copy))) fail(w);
  pump();
}

void link_knock(void) {
  uint8_t say[5] = { PHONE_SAY };
  if (FOR_APP) send(ASK_PHONE | BY_APP, say, sizeof say);
}

void link_came(const uint8_t *tile) {
  for (Waiting *w = s_waiting; w < s_waiting + WAITING; w++) {
    if (!in_parts(w->type)) continue;
    for (int i = 0; i < w->length; i += TILE_NAME) {
      if (memcmp(w->body + i, tile, TILE_NAME)) continue;
      w->length -= TILE_NAME;
      memmove(w->body + i, w->body + i + TILE_NAME, w->length - i);
      break;
    }
    if (!w->length) clear(w);
  }
}

// --- The app

// What was asked of the app, or of the script, is to be asked again of whoever answers it now.
static void ask_again(uint8_t by) {
  for (Waiting *w = s_waiting; w < s_waiting + WAITING; w++) {
    if ((w->went & BY_APP) == by) w->heard = false;
  }
}

static void app_gone(void) {
  s_app = APP_AWAY;
  s_owes = false;
  s_failures[1] = 0;
  ask_again(BY_APP);
  for (Waiting *w = s_waiting; w < s_waiting + WAITING; w++) {
    if (with_app(w->type)) fail(w);
  }
  s_change();
  want_script();
  pump();
}

static void on_silence(void *context) {
  s_silence = NULL;
  bool owes = s_app == APP_HOPED || s_owes;
  // It is no longer to be counted on, unless it was only late.
  if (s_app == APP_HOPED) s_answers = 0;
  for (Waiting *w = s_waiting; w < s_waiting + WAITING; w++) owes |= w->heard && w->went & BY_APP;
  if (!owes) return;
  s_doubts++;
  app_gone();
}

// From now on it has so long to say something, if it owes us that.
static void expect_app(void) {
  uint32_t ms = s_app == APP_HOPED ? HOPE : SILENT;
  if (!s_silence || !app_timer_reschedule(s_silence, ms)) s_silence = app_timer_register(ms, on_silence, NULL);
}

static void hope(void) {
  s_answers = persist_read_int(KEY_ANSWERS);
  s_app = s_answers ? APP_HOPED : APP_AWAY;
  s_doubts = s_owes = 0;
  if (s_silence) app_timer_cancel(s_silence);
  s_silence = NULL;
  ask_again(BY_APP);
}

// Whether what it said is for others to hear.
static bool app_said(uint8_t type, const uint8_t *body, int length) {
  if (type == TELL_READY) {
    uint32_t answers;
    if (s_doubts >= DOUBTS || length < 9) return false;
    memcpy(&answers, body + 5, 4);
    s_answers = answers & FOR_APP;
    if (s_answers != (uint32_t)persist_read_int(KEY_ANSWERS)) persist_write_int(KEY_ANSWERS, s_answers);
    // Its process may be new, and know of nothing we asked before.
    ask_again(BY_APP);
  } else {
    s_doubts = 0;
  }
  // If it was only slow, it is asked again from now on.
  s_app = APP_THERE;
  s_owes = false;
  expect_app();
  if (type != TELL_SORRY || !length || !in_parts(body[0])) return true;
  Waiting *w = find(body[0]);
  if (w && w->went & BY_APP) {
    w->passed = true;
    w->heard = false;
    want_script();
  }
  return false;
}

static bool script_said(uint8_t type, const uint8_t *body, int length) {
  if (type == TELL_READY) {
    ask_again(0);
    if (s_app == APP_HOPED) expect_app();
    return true;
  }
  bool sorry = type == TELL_SORRY && length;
  uint8_t about = sorry ? body[0] : type & 0x3f;
  if (in_parts(about) && !sorry) return true;
  Waiting *w = find(about);
  bool asked = w && w->went == about;
  // An answer is as good as the word that the question was heard, which a refusal of the app's can hide.
  // But positions come all the time, and not to say that another rate was heard.
  if (asked && (w->heard || about != ASK_WHERE)) clear(w);
  // It cannot get some tiles, but the question has since gone to the app, or they have come.
  return asked || !in_parts(about);
}

// The script and the app speak to each other through the watch, which does not wait for an answer. What it cannot
// pass on now is lost, and whoever wants something says so again.
static void pass_on(uint8_t type, const uint8_t *body, int length) {
  for (Waiting *w = s_waiting; w < s_waiting + WAITING; w++) {
    if (w->type) return;
  }
  if (link_by_app(ASK_LINE) && length <= LINK_MOST) send(with_app(type) ? ASK_LINE : ASK_LINE | BY_APP, body, length);
}

// --- What the system says

// What was on its way, if it has not been asked anew since.
static Waiting *sent(void) {
  uint8_t type = s_sending & ~BY_APP;
  Waiting *w = find(in_parts(type) ? type : s_sending);
  return w && w->turn == s_sending_turn ? w : NULL;
}

static void on_sent(DictionaryIterator *out, void *context) {
  Waiting *w = sent();
  if (w) {
    if (!in_parts(w->type) && !with_app(w->type)) clear(w);
    // If it has been passed on since, the one that it is for now has not heard it.
    else w->heard = w->went == (for_app(w) ? w->type | BY_APP : w->type);
  }
  // One question in the place of another gives it no more time. What it has answered already is no debt, nor are LINE
  // and a knock, which nobody waits for.
  if (w && with_app(s_sending) && !s_owes) {
    s_owes = true;
    expect_app();
  }
  s_failures[with_app(s_sending)] = 0;
  s_sending = 0;
  pump();
}

static void on_failed(DictionaryIterator *out, AppMessageResult why, void *context) {
  bool app = with_app(s_sending);
  // The script refuses nothing: that was an app that has died. The script may be at work on it, and would
  // begin again if it were asked again.
  Waiting *w = FOR_APP && !app && why == APP_MSG_SEND_REJECTED ? sent() : NULL;
  if (w) w->heard = true;
  s_sending = 0;
  if (s_failures[app] < (app ? 2 : 5)) {
    s_failures[app]++;
    if (s_state == LINK_AWAY && s_hellos && !app) s_hellos--;
  } else if (app) {
    app_gone();
    return;
  } else if (s_state == LINK_AWAY) {
    return;  // a hello has its own time to try again
  } else {
    if (FOR_APP) s_app = APP_AWAY, ask_again(BY_APP);
    set_state(LINK_AWAY);
  }
  wait(250 << s_failures[app]);
}

static void on_received(DictionaryIterator *in, void *context) {
  Tuple *head = dict_find(in, MESSAGE_KEY_Type), *tuple = dict_find(in, MESSAGE_KEY_Body);
  if (!head) return;
  uint8_t type = head->value->uint8;
  const uint8_t *body = tuple ? tuple->value->data : NULL;
  int length = tuple ? tuple->length : 0;
  bool told = true;
  if (FOR_APP) {
    s_failures[with_app(type)] = 0;
    told = with_app(type) ? app_said(type & ~BY_APP, body, length) : script_said(type, body, length);
    if (in_parts(type & 0x3f)) type &= ~BY_APP;
  }
  if (type == TELL_READY) {
    // A script that has just started knows of nothing we asked before: what still waits goes out again.
    s_failures[0] = s_hellos = 0;
    set_state(LINK_THERE);
  }
  if (FOR_APP && (type & 0x3f) == ASK_LINE) pass_on(type, body, length);
  else if (told) s_take(type, body, length);
  if (FOR_APP || type == TELL_READY) pump();
}

static void on_connection(bool connected) {
  bool alone = s_state == LINK_AWAY && link_state() == LINK_THERE;
  s_hellos = 0;
  if (FOR_APP) hope();
  // Of the app alone nothing else tells.
  if (alone) s_change();
  if (connected) wait(HELLO_AFTER);
  else set_state(LINK_AWAY);
}

void link_open(int inbox, LinkTake take, void (*change)(void)) {
  s_take = take;
  s_change = change;
  if (FOR_APP) hope();
  int most = app_message_inbox_size_maximum();
  s_inbox = (inbox + BESIDE < most ? inbox + BESIDE : most) - BESIDE;
  app_message_register_inbox_received(on_received);
  app_message_register_outbox_sent(on_sent);
  app_message_register_outbox_failed(on_failed);
  app_message_open(s_inbox + BESIDE, OUTBOX);
  connection_service_subscribe((ConnectionHandlers) { .pebblekit_connection_handler = on_connection });
  wait(HELLO_AFTER);
}

void link_close(void) {
  connection_service_unsubscribe();
  app_message_deregister_callbacks();
  if (s_timer) app_timer_cancel(s_timer);
  if (FOR_APP && s_silence) app_timer_cancel(s_silence);
  if (FOR_APP && !s_answers && persist_read_int(KEY_ANSWERS)) persist_delete(KEY_ANSWERS);
  for (Waiting *w = s_waiting; w < s_waiting + WAITING; w++) clear(w);
}
