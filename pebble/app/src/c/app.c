#include "app.h"
#include "ask.h"
#include "common/store.h"
#include "common/words.h"
#include "fetch.h"
#include "glance.h"
#include "keep.h"
#include "map_screen.h"
#include "marks.h"
#include "phone.h"
#include "record.h"
#include "routes.h"
#include "ui.h"
#include "walk.h"

#define SLOTS 320
#define MEMORY 6000
#define INBOX 4101  // a route, which is 4096 at the most, and what stands before it
#define LISTENERS 8
#define AWAKE_SECONDS 60
#define GLANCE_SECONDS 20  // for the light alone
#define LATE_BY 60         // seconds: a fix from longer before the last is by a clock put right

Here g_here;
uint8_t g_trouble;
Settings g_settings;

static struct {
  Listener listener;
  void *context;
} s_listeners[LISTENERS];

static struct {
  AppTimer *settle, *sleep;
  bool awake, hard;
  uint8_t rate;
  uint32_t editions[2];  // of the map: the server's, and what the phone app draws. 0: not told yet
} s;

bool here_known(void) { return g_here.fix.time && g_here.fix.e; }
int here_age(void) { return time(NULL) - g_here.fix.time; }
bool here_stale(void) { return here_age() > STALE; }
bool here_rough(void) { return g_here.fix.accuracy > WALK_ROUGH; }

bool here_doubt(char *to, int room) {
  char far[WORDS_ROOM];
  to[0] = 0;
  if (here_stale()) words_age(to, room, here_age());
  else if (here_rough()) snprintf(to, room, "within %s", words_distance(far, sizeof far, g_here.fix.accuracy));
  return to[0];
}

char *here_to(char *to, int room, int32_t e, int32_t n) {
  int32_t de = e - g_here.fix.e, dn = n - g_here.fix.n;
  uint32_t metres = geo_length(de, dn);
  words_distance_coarse(to, room, metres);
  int at = strlen(to);
  // Nearer than that it is the fix that points, not the place.
  if (metres >= 20) snprintf(to + at, room - at, " %s", words_point(geo_bearing(de, dn)));
  return to;
}

int32_t here_course(void) {
  if (g_here.course == 0xffff || g_here.speed == 0xffff || g_here.speed < 60 || here_stale()) return -1;
  // The phone's course is from true north, and the map's up is grid north, where there is a grid.
  if (!g_here.fix.e) return g_here.course;
  int32_t east = g_here.lon_e5 - 17300000;
  int32_t turn = share(east, 36000000, sin_lookup(share(g_here.lat_e5, 36000000, TRIG_MAX_ANGLE)));
  return (g_here.course - turn) & (TRIG_MAX_ANGLE - 1);
}

void app_listen(Listener listener, void *context) {
  app_unlisten(context);
  for (int i = 0; i < LISTENERS; i++) {
    if (s_listeners[i].listener) continue;
    s_listeners[i].listener = listener;
    s_listeners[i].context = context;
    return;
  }
}

void app_unlisten(void *context) {
  for (int i = 0; i < LISTENERS; i++) {
    if (s_listeners[i].context == context) s_listeners[i].listener = NULL;
  }
}

static void tell(const Event *event) {
  for (int i = 0; i < LISTENERS; i++) {
    if (s_listeners[i].listener) s_listeners[i].listener(s_listeners[i].context, event);
  }
}

void app_tell(EventKind kind) {
  Event event = { .kind = kind };
  tell(&event);
}

void settings_save(void) { persist_write_data(KEY_SETTINGS, &g_settings, sizeof g_settings); }

// How often the phone is to say where it is: often while the watch is looked at.
static void set_rate(void) {
  uint8_t rate = s.hard ? 1 : s.awake ? 3 : walk_following() || walk_recording() ? 12 : 30;
  if (rate == s.rate) return;
  s.rate = rate;
  uint8_t body[] = { s.hard ? WHERE_ONCE : WHERE_LIVE, rate };
  link_send(ASK_WHERE, body, sizeof body);
}

static void doze(void *context) {
  s.sleep = NULL;
  s.awake = false;
  set_rate();
}

static void wake(int seconds) {
  s.awake = true;
  if (!s.sleep || !app_timer_reschedule(s.sleep, seconds * 1000)) s.sleep = app_timer_register(seconds * 1000, doze, NULL);
  set_rate();
}

void app_poke(void) { wake(AWAKE_SECONDS); }
bool app_awake(void) { return s.awake; }

void app_look_hard(bool wanted) {
  s.hard = wanted;
  set_rate();
}

static void settle(void *context) {
  // A write can stop the watch, so it waits for a still map.
  bool more = map_screen_moving() || store_settle();
  s.settle = more ? app_timer_register(250, settle, NULL) : NULL;
}

static void on_fix(const uint8_t *body, int length) {
  if (length < (int)sizeof(Here)) return;
  g_trouble = 0;
  for (; length >= (int)sizeof(Here); body += sizeof(Here), length -= sizeof(Here)) {
    Here next;
    memcpy(&next, body, sizeof next);
    int32_t since = next.fix.time - g_here.fix.time;
    if (since < 0 && since >= -LATE_BY) continue;
    g_here = next;
    if (here_known()) walk_fix(&g_here.fix);
  }
  app_tell(EVENT_FIX);
}

static void on_tiles(const uint8_t *at, int length, bool keep) {
  const uint8_t *end = at + length;
  while (end - at >= 7) {
    TileKey key = tile_key(at[0], at[1] | at[2] << 8, at[3] | at[4] << 8);
    int n = at[5] | at[6] << 8;
    at += 7;
    if (end - at < n) break;
    link_came(at - 7);
    store_put(key, at, n, keep);
    fetch_came(key);
    at += n;
  }
  if (!s.settle) s.settle = app_timer_register(1000, settle, NULL);
  app_tell(EVENT_TILES);
}

// Whether the map is a new one, by the edition of whoever gives the tiles now.
static bool look_at_edition(void) {
  bool app = link_by_app(ASK_TILES), another = store_edition(s.editions[app], app);
  if (another) map_old();
  return another;
}

static void take(uint8_t type, const uint8_t *body, int length) {
  switch (type) {
    case TELL_READY:
      s.rate = 0;
      set_rate();
      record_tell();
      // Fall through.
    case TELL_READY | BY_APP:
      if (length >= 5) memcpy(&s.editions[type != TELL_READY], body + 1, 4);
      look_at_edition();
      app_tell(EVENT_LINK);
      return;
    case TELL_SHOW | BY_APP: route_show(body, length); return;
    case TELL_PHONE | BY_APP:
      if (!phone_told(body, length)) return;
      break;
    case TELL_FIX: on_fix(body, length); return;
    case TELL_TILES:
    case TELL_KEEP: on_tiles(body, length, type == TELL_KEEP); break;
    case TELL_SORRY:
      if (length >= 2 && body[0] == ASK_WHERE) {
        g_trouble = body[1];
        app_tell(EVENT_FIX);
        return;
      }
      if (length >= 2 && body[0] == ASK_TILES) {
        fetch_failed();
        app_tell(EVENT_TILES);
        return;
      }
  }
  if (ask_take(type, body, length)) return;
  Event event = { .kind = EVENT_MESSAGE, .type = type, .body = body, .length = length };
  tell(&event);
}

// Its coming is told when it says that it is ready.
static void on_link(void) {
  if (!link_app()) phone_gone();
  if (look_at_edition() || link_state() == LINK_AWAY) app_tell(EVENT_LINK);
}
static void save(void) {
  settings_save();
  if (g_here.fix.time) persist_write_data(KEY_HERE, &g_here, sizeof g_here);
}
static void on_minute(struct tm *now, TimeUnits changed) {
  // The watch may stop without closing the app.
  if (now->tm_min % 5 == 0) save();
  phone_minute();
  app_tell(EVENT_MINUTE);
}
static void on_light(bool on) {
  if (on && !s.awake) wake(GLANCE_SECONDS);
}

static void init(void) {
  persist_read_data(KEY_HERE, &g_here, sizeof g_here);
  persist_read_data(KEY_SETTINGS, &g_settings, sizeof g_settings);
  store_open(SLOTS, MEMORY);
  ui_open();
  marks_open();
  walk_open();
  phone_open();
  keep_open();
  // Before the map, which takes what memory it finds.
  link_open(INBOX, take, on_link);
  map_screen_open();
  tick_timer_service_subscribe(MINUTE_UNIT, on_minute);
  backlight_service_subscribe(on_light);
  app_poke();
}

static void finish(void) {
  glance_leave();
  walk_close();
  save();
  link_close();
  store_close();
  map_screen_close();
  ui_close();
}

int main(void) {
  init();
  app_event_loop();
  finish();
}
