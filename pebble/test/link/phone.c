#include "phone.h"
#include "../../common/c/messages.h"
#undef malloc
#undef calloc
#undef free
#undef time

// --- A clock, and what is to happen

struct AppTimer { int at; void (*f)(void *); void *context; bool on, post; };
static AppTimer s_events[4096];
static int s_count;
int g_now;

time_t phone_time(void) { return 1700000000 + g_now / 1000; }

AppTimer *app_timer_register(uint32_t ms, void (*f)(void *), void *context) {
  for (int i = 0; i < 4096; i++) {
    if (s_events[i].on) continue;
    s_events[i] = (AppTimer) { g_now + ms, f, context, true, false };
    if (i >= s_count) s_count = i + 1;
    return &s_events[i];
  }
  abort();
}

bool app_timer_reschedule(AppTimer *t, uint32_t ms) {
  if (t->on) t->at = g_now + ms;
  return t->on;
}

void app_timer_cancel(AppTimer *t) {
  if (!t->on) printf("a timer that is over was cancelled\n"), abort();
  t->on = false;
}

void run(int ms) {
  for (int end = g_now + ms;;) {
    AppTimer *next = NULL;
    for (AppTimer *e = s_events; e < s_events + s_count; e++) {
      if (e->on && e->at <= end && (!next || e->at < next->at)) next = e;
    }
    if (!next) {
      g_now = end;
      return;
    }
    g_now = next->at;
    next->on = false;
    next->f(next->context);
  }
}

// --- The messages of the watch

struct Message { uint8_t type; uint16_t room; const uint8_t *body; int length; };
typedef struct { Side *side; int id, kind; bool ok; uint8_t type; int length; uint8_t body[]; } Post;
// What is asked of one side, by its type. A new question of the type takes the place of the last.
typedef struct { uint8_t keys[256]; int length, at, id; bool lacked; } Job;

Side g_script, g_app;
void (*g_app_hears)(uint8_t type, const uint8_t *body, int length);
void (*g_script_hears)(uint8_t type, const uint8_t *body, int length);
Sent g_sent;
static Job s_jobs[2][16];
static bool s_said, s_connected;  // whether the app has said that it is ready
static int s_id, s_waits, s_out, s_in, s_room;
static struct Message s_message;
static Received s_received, s_sent;
static Failed s_failed;
static void (*s_connection)(bool);

static Post *post(Side *side, int after, void (*f)(void *), int length) {
  Post *p = calloc(1, sizeof *p + length);
  p->side = side;
  p->length = length;
  app_timer_register(after, f, p)->post = true;
  return p;
}

static void word(void *context) {
  Post *p = context;
  if (s_connected && s_waits == p->id && s_sent) {
    s_waits = 0;
    if (p->ok) s_sent(&s_message, NULL);
    else s_failed(&s_message, p->side ? APP_MSG_SEND_REJECTED : APP_MSG_SEND_TIMEOUT, NULL);
  }
  free(p);
}

static void arrive(void *context) {
  Post *p = context;
  // What does not fit is lost.
  if (s_connected && s_received && p->length + 24 <= s_in) {
    s_message = (struct Message) { .type = p->type, .body = p->body, .length = p->length };
    s_received(&s_message, NULL);
  }
  free(p);
}

void phone_says(Side *side, int after, uint8_t type, const void *body, int length) {
  Post *p = post(side, after, arrive, length);
  p->type = side == &g_app ? type | BY_APP : type;
  memcpy(p->body, body, length);
}

void phone_ready(Side *side, int after) {
  uint8_t body[9] = { PROTOCOL, side == &g_app, 7 };
  memcpy(body + 5, &side->answers, 4);
  if (side == &g_app) s_said = true;
  phone_says(side, after, TELL_READY, body, side == &g_app ? 9 : 5);
  if (side == &g_app && g_app_hears) g_app_hears(ASK_HELLO, NULL, 0);
}

int tile_made(TileKey key, uint8_t by, uint8_t *to) {
  uint32_t seed = key * 2654435761u;
  if (seed >> 28 == 0) return 0;
  // Whose, and which one, in the place of its picture. It has no names.
  int length = 7 + (seed >> 16) % (TILE_LONGEST - 7);
  if (!to) return length;
  memset(to, seed >> 8, length);
  to[0] = (length - 2) & 255;
  to[1] = (length - 2) >> 8;
  to[2] = by;
  memcpy(to + 3, &key, 4);
  return length;
}

// One message of an answer, and then the next.
static void work(void *context) {
  Post *p = context;
  Side *side = p->side;
  Job *job = &s_jobs[side == &g_app][p->kind];
  bool on = job->id == p->id && !side->dead && !side->mute;
  uint8_t *page = on ? malloc(s_room) : NULL;
  int length = 0;
  for (; on && job->at < job->length; job->at += 5) {
    const uint8_t *name = job->keys + job->at;
    TileKey key = tile_key(name[0], name[1] | name[2] << 8, name[3] | name[4] << 8);
    int n = tile_made(key, 0, NULL);
    if (side->lacks >> name[0] & 1 && (!side->half || (name[1] ^ name[3]) & 1)) {
      job->lacked = true;
      continue;
    }
    if (length + 7 + n > s_room) break;
    memcpy(page + length, name, 5);
    page[length + 5] = n & 255;
    page[length + 6] = n >> 8;
    tile_made(key, side == &g_app ? BY_THE_APP : BY_SCRIPT, page + length + 7);
    length += 7 + n;
    side->tiles++;
  }
  if (length) {
    phone_says(side, 20, p->kind | 0x80, page, length);
    Post *more = post(side, side->next + 20, work, 0);
    more->kind = p->kind;
    more->id = p->id;
  } else if (on) {
    job->id = 0;
    uint8_t sorry[2] = { p->kind, SORRY_NO_NETWORK };
    if (job->lacked) phone_says(side, 20, TELL_SORRY, sorry, 2);
  }
  free(page);
  free(p);
}

static void echo(void *context) {
  Post *p = context;
  if (p->side->dead || p->side->mute) return free(p);
  void (*hears)(uint8_t, const uint8_t *, int) = p->side == &g_app ? g_app_hears : g_script_hears;
  if (hears) hears(p->type, p->body, p->length);
  else phone_says(p->side, 20, p->type | 0x80, p->body, p->length);
  free(p);
}

static void hear(void *context) {
  Post *p = context;
  Side *side = p->side;
  bool app = side == &g_app, for_it = !!(p->type & BY_APP) == app;
  int type = p->type & ~BY_APP;
  if (!s_connected || !side->there || (side->dead && !app)) {
    free(p);
    return;
  }
  Post *w = post(side, side->ack, word, 0);
  w->ok = !side->dead;
  w->id = p->id;
  if (!side->dead) {
    if (type == ASK_HELLO || (app && !s_said)) phone_ready(side, side->ready);
    Job *job = &s_jobs[app][type];
    // The script leaves off when the watch asks the app. The app goes on with what it was asked for.
    if (for_it || !app) job->id = 0;
    if (type != ASK_HELLO && for_it) {
      side->asked[type]++;
      Post *next;
      if (type == ASK_TILES || type == ASK_KEEP) {
        *job = (Job) { .length = p->length, .id = p->id };
        memcpy(job->keys, p->body, p->length);
        next = post(side, side->answer, work, 0);
      } else {
        next = post(side, side->answer, echo, p->length);
        memcpy(next->body, p->body, p->length);
        next->type = type;
      }
      next->kind = type;
      next->id = p->id;
    }
  }
  free(p);
}

AppMessageResult app_message_outbox_begin(DictionaryIterator **out) {
  if (s_waits) return APP_MSG_BUSY;
  s_message = (struct Message) { 0 };
  *out = &s_message;
  return APP_MSG_OK;
}
void dict_write_uint8(DictionaryIterator *out, uint32_t key, uint8_t v) { if (key == MESSAGE_KEY_Type) out->type = v; }
void dict_write_uint16(DictionaryIterator *out, uint32_t key, uint16_t v) { if (key == MESSAGE_KEY_Room) out->room = v; }
void dict_write_data(DictionaryIterator *out, uint32_t key, const uint8_t *data, int length) {
  // A dictionary is a byte, and 7 more for each of its three.
  if (key != MESSAGE_KEY_Body || 1 + 3 * 7 + 3 + length > s_out) printf("%d bytes do not fit\n", length), abort();
  g_sent.length = out->length = length;
  memcpy(g_sent.body, data, length);
}

AppMessageResult app_message_outbox_send(void) {
  s_waits = ++s_id;
  g_sent.type = s_message.type;
  s_room = s_message.room;
  Side *sides[] = { &g_script, &g_app };
  for (int i = 0; i < 2; i++) {
    Post *p = post(sides[i], 20, hear, g_sent.length);
    memcpy(p->body, g_sent.body, g_sent.length);
    p->type = g_sent.type;
    p->id = s_id;
  }
  post(NULL, 10000, word, 0)->id = s_id;
  return APP_MSG_OK;
}

Tuple *dict_find(DictionaryIterator *in, uint32_t key) {
  static uint8_t s_tuples[2][sizeof(Tuple) + 8192];
  Tuple *t = (Tuple *)s_tuples[key == MESSAGE_KEY_Body];
  t->length = key == MESSAGE_KEY_Body ? in->length : 1;
  memcpy(t->value->data, key == MESSAGE_KEY_Body ? in->body : &in->type, t->length);
  return t;
}

void app_message_register_inbox_received(Received f) { s_received = f; }
void app_message_register_outbox_sent(Received f) { s_sent = f; }
void app_message_register_outbox_failed(Failed f) { s_failed = f; }
void app_message_deregister_callbacks(void) { s_received = s_sent = NULL; s_failed = NULL; }
void app_message_open(int in, int out) { s_in = in; s_out = out; }
int app_message_inbox_size_maximum(void) { return 8200; }

// --- What becomes of the phone

void connection_service_subscribe(ConnectionHandlers h) { s_connection = h.pebblekit_connection_handler; }
void connection_service_unsubscribe(void) { s_connection = NULL; }
bool connection_service_peek_pebblekit_connection(void) { return s_connected; }

void phone_connect(bool connected) {
  s_connected = connected;
  // The system gives up on what was on its way.
  if (!connected && s_waits) {
    s_waits = 0;
    s_failed(&s_message, APP_MSG_SEND_TIMEOUT, NULL);
  }
  s_connection(connected);
}

void phone_dies(Side *side) {
  side->dead = true;
  memset(s_jobs[side == &g_app], 0, sizeof s_jobs[0]);
}

void phone_starts(Side *side) {
  side->dead = false;
  if (side == &g_app) s_said = false;
  if (!side->shy) phone_ready(side, side->ready);
}

void phone_open(Side script, Side app) {
  for (AppTimer *e = s_events; e < s_events + s_count; e++) {
    if (e->on && e->post) free(e->context);
    e->on = false;
  }
  memset(s_jobs, 0, sizeof s_jobs);
  g_script = script;
  g_app = app;
  g_now = s_waits = 0;
  s_said = false;
  s_connected = true;
  // Each says that it is ready when it has started.
  if (script.there && !script.dead) phone_starts(&g_script);
  if (app.there && !app.dead) phone_starts(&g_app);
}

int phone_golden(const char *name, uint8_t type, uint8_t *to) {
  static char text[4000];
  FILE *f = fopen("golden/link.json", "r");
  text[fread(text, 1, sizeof text - 1, f)] = 0;
  fclose(f);
  const char *at = strstr(text, name);
  unsigned is = 0, byte;
  int length = 0;
  if (!at || sscanf(strstr(at, "\"type\""), "\"type\": \"%2x", &is) != 1 || is != type) printf("no golden %s\n", name), abort();
  for (at = strstr(at, "\"hex\": \"") + 8; sscanf(at, "%2x", &byte) == 1; at += 2) to[length++] = byte;
  return length;
}
