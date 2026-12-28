#include "common/link.h"
#include "common/messages.h"
#include "common/tile.h"
#include "face.h"
#include "relief.h"
#include "when.h"

#define KEY_PLACE 1
#define KEY_SETTINGS 2
#define KEY_WHEN 3
#define SLOTS 40
#define MEMORY 16000
#define PATIENCE_MS 40000  // for the map of a new place
#define ANSWER_MS 6000     // for the phone to say where that is; more than when.c gives it
#define FIRST_SECONDS 60   // between questions while we have never had a place, and between looks that ask for its map
#define TRIES_MOST 7       // without a look the map is asked for after 1, 2, 4 ... 64 minutes
#define COARSER 2          // levels up from the one shown, for when there is no signal further on
#define FIX_BYTES 28
#define STALE_SECONDS 60

static const char AWAY[] = "Phone not connected";
static Window *s_window;
static Face s_face = { .settings = { .layout = LAYOUT_TOPO_STACKED, .level = 2, .often = 10 }, .visible = SCREEN };
static When s_when;
static bool s_all = true;  // more than the minute has changed
static Place s_next;       // a new place, until its map is here
static bool s_coming;
static bool s_held;        // it is a rough one, which first waits for a better one
static uint32_t s_wanted;  // when we last asked for tiles or contours
static uint8_t s_tries;    // how many times since we last had them all; 0: we do
static bool s_some;        // tiles are here that have not been drawn
static AppTimer *s_settle, *s_give_up;

// Counted once a minute, for that takes longer than to draw one.
static int32_t steps(void) {
  static time_t s_minute;
  static int32_t s_steps;
  time_t now = time(NULL);
  if (now / SECONDS_PER_MINUTE == s_minute) return s_steps;
  s_minute = now / SECONDS_PER_MINUTE;
  // Not from the start of today: at midnight that is no time at all, which reads as a refusal.
  HealthServiceAccessibilityMask can = health_service_metric_accessible(HealthMetricStepCount, now - SECONDS_PER_HOUR, now);
  s_steps = can & HealthServiceAccessibilityMaskAvailable ? health_service_sum_today(HealthMetricStepCount) : NO_STEPS;
  return s_steps;
}

static void redraw(void) {
  s_all = true;
  s_some = false;
  layer_mark_dirty(window_get_root_layer(s_window));
}

// A place is not sure either while we know of a newer one.
static void check_old(void *context) {
  bool old = s_coming || when_old(&s_when, time(NULL), steps());
  if (old == s_face.old) return;
  s_face.old = old;
  redraw();
}

// Tiles are not needed again until the map moves, but new ones are written to flash first.
static void settle(void *context) {
  s_settle = store_settle() ? app_timer_register(200, settle, NULL) : NULL;
  if (!s_settle) store_spare();
}

static const Place *newest(void) { return s_coming ? &s_next : &s_face.place; }

// Whether there was a place to wait for.
static bool stop_waiting(void) {
  if (s_give_up) app_timer_cancel(s_give_up);
  s_give_up = NULL;
  bool was = s_coming;
  s_coming = s_held = false;
  return was;
}

static void arrive(void) {
  if (!stop_waiting()) return;
  s_face.place = s_next;
  s_face.trouble = NULL;
  s_face.old = false;
  persist_write_data(KEY_PLACE, &s_face.place, sizeof s_face.place);
  redraw();
}

static void wanted(void) {
  s_wanted = time(NULL);
  if (s_tries < TRIES_MOST) s_tries++;
}

// The one whose map is asked for.
static const Place *wanting(void) { return s_held ? &s_face.place : newest(); }

// Asks for what that still lacks: its tiles, and then the shape of the ground if the layout draws that.
static void want_map(void) {
  MapView view;
  TileKey keys[MAP_TILES + 1];
  const Place *place = wanting();
  bool on_map = face_view(&s_face, place, &view);
  int missing = on_map ? map_missing(&view, keys) : 0, apart = on_map ? face_contours(&s_face, &view) : 0;
  if (!missing && !apart) {
    s_tries = 0;
    if (!s_held) arrive();
    return;
  }
  if (!missing) {
    uint8_t body[10] = { view.level };
    memcpy(body + 1, &view.x, 4);
    memcpy(body + 5, &view.y, 4);
    body[9] = apart;
    wanted();
    link_send(ASK_RELIEF, body, sizeof body);
    return;
  }
  int far = view.level + COARSER < LEVELS ? view.level + COARSER : LEVELS - 1;
  TileKey wide = tile_key(far, map_x(far, place->fix.e) >> TILE_BITS, map_y(far, place->fix.n) >> TILE_BITS);
  if (far > view.level && !store_fresh(wide)) keys[missing++] = wide;
  uint8_t body[(MAP_TILES + 1) * TILE_NAME], *at = body;
  _Static_assert(sizeof body <= LINK_MOST, "one message");
  for (int i = 0; i < missing; i++, at += TILE_NAME) {
    int x = tile_x(keys[i]), y = tile_y(keys[i]);
    at[0] = tile_level(keys[i]);
    at[1] = x & 255;
    at[2] = x >> 8;
    at[3] = y & 255;
    at[4] = y >> 8;
  }
  wanted();
  link_send(ASK_TILES, body, at - body);
}

static void give_up(void *context) {
  s_give_up = NULL;
  arrive();
  if (face_rough(&s_face.place.fix)) want_map();
}

static void ask(void) {
  if (face_rough(&s_face.place.fix)) s_when.doubt = true;
  uint8_t how = s_when.doubt ? WHERE_ONCE : WHERE_CHEAP;
  when_asked(&s_when, time(NULL));
  link_send(ASK_WHERE, &how, 1);
  app_timer_register(ANSWER_MS, check_old, NULL);
}

static void on_fix(const uint8_t *body, int length) {
  if (length < FIX_BYTES) return;
  // Of several the last is the best.
  body += (length / FIX_BYTES - 1) * FIX_BYTES;
  Place place;
  memcpy(&place.fix, body, 16);
  memcpy(&place.lat_e5, body + 20, 8);
  // The phone may first tell the place it had before, with the time of then. That is no answer from its GPS.
  if (s_when.doubt && (int32_t)(s_when.asked - place.fix.time) > STALE_SECONDS) return;
  place.fix.time = time(NULL);

  Fix *fix = &s_face.place.fix;
  bool first = !fix->time, rough = face_rough(&place.fix);
  uint32_t metres = first ? 1 : geo_length(place.fix.e - fix->e, place.fix.n - fix->n);
  // A move the fix is not sure of is no move, and how far it is to a rough one, or from one, says nothing.
  if (!first && metres < 25u + place.fix.accuracy / 2) metres = 0;
  else if (rough || face_rough(fix)) metres = 1;
  // From cell towers it can be the wrong valley: the GPS must say.
  bool guess = metres && rough && !s_when.doubt;
  if (guess) s_when.doubt = true;
  if (when_answered(&s_when, time(NULL), steps(), metres)) {
    ask();
    return;
  }
  if (!metres && place.fix.accuracy * 2 > fix->accuracy) {
    stop_waiting();
    s_face.trouble = NULL;
    // Off the map every place is at 0, 0, and only the sun tells them apart.
    if (place.fix.e) fix->time = place.fix.time;
    else s_face.place = place;
    want_map();
  } else {
    if (!s_coming) s_give_up = app_timer_register(PATIENCE_MS, give_up, NULL);
    s_next = place;
    s_coming = true;
    s_held = rough && !first;
    if (!s_held) want_map();
  }
  // The map of a new place is mostly here in a moment.
  if (s_coming) app_timer_register(ANSWER_MS, check_old, NULL);
  else check_old(NULL);
  if (guess) ask();
}

static bool lacks_tiles(void) {
  MapView view;
  TileKey keys[MAP_TILES];
  return face_view(&s_face, wanting(), &view) && map_missing(&view, keys);
}

static void on_tiles(const uint8_t *at, int length) {
  const uint8_t *end = at + length;
  while (end - at >= 7) {
    TileKey key = tile_key(at[0], at[1] | at[2] << 8, at[3] | at[4] << 8);
    int n = at[5] | at[6] << 8;
    at += 7;
    if (end - at < n) break;
    store_put(key, at, n, false);
    at += n;
  }
  if (!s_settle) s_settle = app_timer_register(1000, settle, NULL);
  s_some = true;
  if (lacks_tiles()) return;
  if (!s_coming || s_held) redraw();
  want_map();
}

static void on_relief(const uint8_t *body, int length) {
  MapView view;
  // One that comes late, for a look or a place we have left, must not take the place of the one in use.
  if (!face_view(&s_face, wanting(), &view) || !face_contours(&s_face, &view)) return;
  relief_take(body, length);
  if (!s_coming || s_held) redraw();
  // With no memory for it, or if it is late here too, it is not asked for again at once: that would never end,
  // or is under way.
  if (!face_contours(&s_face, &view)) want_map();
}

static void on_sorry(const uint8_t *body, int length) {
  if (length < 2) return;
  if (body[0] == ASK_TILES) {
    if (s_some) redraw();
    if (!s_held) arrive();
  }
  // It may be for the place before, while the tiles of this one are on their way.
  if (body[0] == ASK_RELIEF && !s_held && !lacks_tiles()) arrive();
  if (body[0] == ASK_WHERE) {
    const char *was = s_face.trouble;
    s_face.trouble = body[1] == SORRY_NO_PERMISSION ? "Location is off" : s_face.place.fix.time ? NULL : "No position yet";
    if (s_face.trouble != was) redraw();
    // Without a network a phone never turns its GPS on for the quick answer.
    if (body[1] == SORRY_NO_FIX && !s_when.doubt) {
      s_when.doubt = true;
      ask();
    }
  }
}

static void consider(bool looking) {
  uint32_t now = time(NULL);
  // To turn over in bed is not to look.
  if (health_service_peek_current_activities() & HealthActivitySleep) looking = false;
  bool lost = looking && !s_face.place.fix.time && now - s_when.asked >= FIRST_SECONDS;
  if (lost || when_to_ask(&s_when, now, steps(), looking, s_face.settings.often)) ask();
  else if (s_tries && link_state() == LINK_THERE && now - s_wanted >= (looking ? FIRST_SECONDS : 30u << s_tries)) want_map();
}

static void on_ready(const uint8_t *body, int length) {
  // A version and the map's edition come first. A phone that has no settings of ours sends no more.
  if (length < 5) return;
  uint32_t edition;
  memcpy(&edition, body + 1, 4);
  if (store_edition(edition, false)) map_old();
  if (length < 5 + (int)sizeof(Settings) || !memcmp(&s_face.settings, body + 5, sizeof(Settings))) return;
  memcpy(&s_face.settings, body + 5, sizeof(Settings));
  if (s_face.settings.level >= LEVELS) s_face.settings.level = 2;
  persist_write_data(KEY_SETTINGS, &s_face.settings, sizeof(Settings));
  redraw();
}

static void take(uint8_t type, const uint8_t *body, int length) {
  switch (type) {
    case TELL_READY:
      on_ready(body, length);
      want_map();
      break;
    case TELL_FIX: on_fix(body, length); break;
    case TELL_TILES: on_tiles(body, length); break;
    case TELL_RELIEF: on_relief(body, length); break;
    case TELL_SORRY: on_sorry(body, length); break;
  }
}

static void on_link(void) {
  bool there = link_state() == LINK_THERE;
  if (!s_face.place.fix.time) {
    s_face.trouble = there ? NULL : AWAY;
    redraw();
  }
  if (there) consider(true);
}

static void on_minute(struct tm *now, TimeUnits changed) {
  // Nothing has when the wearer goes from 24 hours to twice 12, or back.
  if (changed) {
    consider(false);
    check_old(NULL);
  }
  layer_mark_dirty(window_get_root_layer(s_window));
}

static void on_shake(AccelAxisType axis, int32_t direction) { consider(true); }
static void on_light(bool on) {
  if (on) consider(true);
}

static int visible(void) { return layer_get_unobstructed_bounds(window_get_root_layer(s_window)).size.h; }

static void on_cover(void *context) {
  if (s_face.visible == visible()) return;
  s_face.visible = visible();
  want_map();
  redraw();
}

static void draw(Layer *layer, GContext *ctx) {
  s_face.steps = steps();
  face_draw(ctx, &s_face, s_all);
  if (s_all && !s_settle) store_spare();
  s_all = false;
}

static void init(void) {
  persist_read_data(KEY_PLACE, &s_face.place, sizeof s_face.place);
  persist_read_data(KEY_SETTINGS, &s_face.settings, sizeof s_face.settings);
  uint32_t then = s_face.place.fix.time;
  if (persist_read_data(KEY_WHEN, &s_when, sizeof s_when) != sizeof s_when) s_when = (When) { .asked = then, .answered = then, .steps = steps() };
  s_face.old = when_old(&s_when, time(NULL), steps());
  if (!then && !connection_service_peek_pebble_app_connection()) s_face.trouble = AWAY;
  store_open(SLOTS, MEMORY);
  face_open();
  s_window = window_create();
  // The face covers the disc itself, and what it drew stays for the next minute.
  window_set_background_color(s_window, GColorClear);
  layer_set_update_proc(window_get_root_layer(s_window), draw);
  window_stack_push(s_window, false);
  s_face.visible = visible();

  link_open(8160, take, on_link);
  tick_timer_service_subscribe(MINUTE_UNIT, on_minute);
  accel_tap_service_subscribe(on_shake);
  backlight_service_subscribe(on_light);
  unobstructed_area_service_subscribe((UnobstructedAreaHandlers) { .did_change = on_cover }, NULL);
}

static void finish(void) {
  // Every app the wearer opens ends this one. A question still open is asked again.
  if (s_coming) s_face.place = s_next;
  if (s_coming || s_when.asked > s_when.answered) s_when.asked = 0;
  persist_write_data(KEY_PLACE, &s_face.place, sizeof s_face.place);
  persist_write_data(KEY_WHEN, &s_when, sizeof s_when);
  link_close();
  store_close();
  face_close();
  window_destroy(s_window);
}

int main(void) {
  init();
  app_event_loop();
  finish();
}
