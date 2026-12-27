#include "link.h"
#include "messages.h"

#define WAITING 8
#define OUTBOX 640
#define HELLO_AFTER 2500  // the script says it is ready by itself, unless that came too early for us
#define PATIENCE 30000
#define HELLOS 6  // each waited for twice as long as the last; then only when there is something to ask

typedef struct {
  uint8_t type;  // 0: free
  uint8_t *body;
  uint16_t length;
  uint16_t turn;
} Waiting;

static Waiting s_waiting[WAITING];
static uint16_t s_turn;
static uint8_t s_sending;  // the type on its way, or 0
static uint16_t s_sending_turn;
static uint8_t s_failures, s_hellos;
static LinkState s_state;
static LinkTake s_take;
static void (*s_change)(void);
static AppTimer *s_timer;
static int s_inbox;

static void pump(void);

LinkState link_state(void) { return s_state; }

static void set_state(LinkState state) {
  if (state == s_state) return;
  s_state = state;
  s_change();
}

static void later(void *context) {
  s_timer = NULL;
  pump();
}

static void wait(uint32_t ms) {
  if (s_timer) app_timer_cancel(s_timer);
  s_timer = app_timer_register(ms, later, NULL);
}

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

static void pump(void) {
  if (s_sending || !connection_service_peek_pebblekit_connection()) return;
  if (s_state == LINK_AWAY) {
    if (s_hellos == HELLOS) return;
    uint8_t hello = PROTOCOL;
    send(ASK_HELLO, &hello, 1);
    wait(PATIENCE << s_hellos++);
    return;
  }
  Waiting *next = NULL;
  for (int i = 0; i < WAITING; i++) {
    Waiting *w = &s_waiting[i];
    if (w->type && (!next || (uint16_t)(s_turn - w->turn) > (uint16_t)(s_turn - next->turn))) next = w;
  }
  if (!next) return;
  s_sending_turn = next->turn;
  if (!send(next->type, next->body, next->length)) wait(200);
}

static void clear(Waiting *w) {
  free(w->body);
  *w = (Waiting) { 0 };
}

void link_forget(uint8_t type) {
  for (int i = 0; i < WAITING; i++) {
    if (s_waiting[i].type == type) clear(&s_waiting[i]);
  }
}

void link_send(uint8_t type, const void *body, int length) {
  link_forget(type);
  for (int i = 0; i < WAITING; i++) {
    if (s_waiting[i].type) continue;
    uint8_t *copy = malloc(length + 1);
    if (!copy) return;
    memcpy(copy, body, length);
    s_waiting[i] = (Waiting) { .type = type, .body = copy, .length = length, .turn = ++s_turn };
    break;
  }
  if (s_state == LINK_THERE) {
    pump();
  } else if (s_hellos > 1) {
    s_hellos = 1;
    pump();
  }
}

static void on_sent(DictionaryIterator *out, void *context) {
  for (int i = 0; i < WAITING; i++) {
    if (s_waiting[i].type == s_sending && s_waiting[i].turn == s_sending_turn) clear(&s_waiting[i]);
  }
  s_sending = 0;
  s_failures = 0;
  if (s_state == LINK_THERE) pump();
}

static void on_failed(DictionaryIterator *out, AppMessageResult why, void *context) {
  s_sending = 0;
  if (s_failures < 5) {
    s_failures++;
    if (s_state == LINK_AWAY && s_hellos) s_hellos--;
  } else if (s_state == LINK_AWAY) {
    return;  // a hello has its own time to try again
  } else {
    set_state(LINK_AWAY);
  }
  wait(250 << s_failures);
}

static void on_received(DictionaryIterator *in, void *context) {
  Tuple *type = dict_find(in, MESSAGE_KEY_Type), *body = dict_find(in, MESSAGE_KEY_Body);
  if (!type) return;
  if (type->value->uint8 == TELL_READY) {
    // A script that has just started knows of nothing we asked before: what still waits goes out again.
    s_failures = s_hellos = 0;
    set_state(LINK_THERE);
  }
  s_take(type->value->uint8, body ? body->value->data : NULL, body ? body->length : 0);
  if (type->value->uint8 == TELL_READY) pump();
}

static void on_connection(bool connected) {
  s_hellos = 0;
  if (connected) wait(HELLO_AFTER);
  else set_state(LINK_AWAY);
}

void link_open(int inbox, LinkTake take, void (*change)(void)) {
  s_take = take;
  s_change = change;
  int most = app_message_inbox_size_maximum();
  // The body sits in a dictionary with the type: 1 byte, two 7 byte heads and the type itself.
  s_inbox = (inbox + 24 < most ? inbox + 24 : most) - 24;
  app_message_register_inbox_received(on_received);
  app_message_register_outbox_sent(on_sent);
  app_message_register_outbox_failed(on_failed);
  app_message_open(s_inbox + 24, OUTBOX);
  connection_service_subscribe((ConnectionHandlers) { .pebblekit_connection_handler = on_connection });
  wait(HELLO_AFTER);
}

void link_close(void) {
  connection_service_unsubscribe();
  app_message_deregister_callbacks();
  if (s_timer) app_timer_cancel(s_timer);
  for (int i = 0; i < WAITING; i++) clear(&s_waiting[i]);
}
