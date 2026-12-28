#include "keep.h"
#include "app.h"
#include "bytes.h"
#include "common/cover.h"
#include "common/labels.h"
#include "common/words.h"
#include "fetch.h"
#include "map_screen.h"
#include "walk.h"

#define TILES 256
#define SETTLE_MS 4000    // after a start or a change, for the map on screen comes first
#define BUSY_MS 1500
#define PATIENCE 60       // seconds for the next tile
#define WAIT 30           // after a failure, and twice as long after each more
#define LINGER 86400      // a route that is no longer followed may be taken up again
#define SLIDE 3000        // metres walked before a long route is kept further ahead

static struct {
  int32_t e, n;
  uint32_t route;    // which one is kept, or 0
  uint32_t let_go;   // when to let go of it, or 0 while it is followed
  uint8_t km;        // around the place, or 0 for none
  bool place_done;   // as far as there was room
  char name[KEEP_NAME];
  bool place_first;  // for it was asked for after the route
} s_kept;

static Cover s_cover;       // what is to be here, the most wanted first; its keys are held only until it is
static int s_first;         // how many of them are for the route, or for the place if that comes first
static bool s_fills;        // some of them may not be here at all
static bool s_done;
static uint32_t s_close;
static int32_t s_from;      // metres along the route, when it was planned
static int s_next;          // where to look on: what is not here before that cannot be had now
static int s_past;          // where the last look ended
static uint32_t s_asked;    // when a request went or a tile of it came, or 0
static uint32_t s_failed;
static uint8_t s_failures;
static AppTimer *s_timer;

static void step(void *context);

static void later(uint32_t ms) {
  if (!s_timer || !app_timer_reschedule(s_timer, ms)) s_timer = app_timer_register(ms, step, NULL);
}

static void save(void) { persist_write_data(KEY_KEPT, &s_kept, sizeof s_kept); }

static uint32_t followed(void) {
  if (!walk_following()) return 0;
  const Route *r = walk_state()->route;
  return ((uint32_t)r->e * 31 + r->n) * 31 + r->metres + r->point_count;
}

static void let_keys_go(void) {
  free(s_cover.keys);
  s_cover = (Cover) { 0 };
  s_next = 0;
}

static void start_over(uint32_t ms) {
  let_keys_go();
  link_forget(ASK_KEEP);
  s_asked = 0;
  later(ms);
}

static uint32_t cover_followed(Cover *c) {
  const Follow *f = walk_state();
  bool away = f->state == FOLLOW_AWAY;
  return cover_route(c, f->route, away ? g_here.fix.e : f->near_e, away ? g_here.fix.n : f->near_n);
}

// Decides what should be here. False if there is nothing to do.
static bool plan(void) {
  uint32_t route = followed(), now = time(NULL);
  s_close = 0;
  if (route) {
    if (route != s_kept.route || s_kept.let_go) {
      if (route != s_kept.route) s_kept.place_first = false;
      s_kept.route = route;
      s_kept.let_go = 0;
      save();
    }
  } else if (s_kept.route) {
    bool idle = (!s_kept.km || s_kept.place_done) && store_room() < store_keeps();
    if (!s_kept.let_go) {
      s_kept.let_go = now + LINGER;
      save();
    }
    if (idle && now < s_kept.let_go) return false;
    s_kept.route = 0;
    save();
  }
  if (!route && !s_kept.km) {
    store_keep(NULL, 0);
    return false;
  }
  store_spare();
  s_cover = (Cover) { .keys = malloc(TILES * sizeof(TileKey)), .room = TILES, .budget = store_keeps() };
  if (!s_cover.keys) {
    later(SETTLE_MS * 4);
    return false;
  }
  for (int k = 0; k < 2; k++) {
    if (k != s_kept.place_first) {
      if (s_kept.km) cover_place(&s_cover, s_kept.e, s_kept.n, s_kept.km);
    } else if (route) {
      s_from = walk_state()->done;
      s_close = cover_followed(&s_cover);
    }
    if (!k) s_first = s_cover.count;
  }
  store_keep(s_cover.keys, s_cover.count);
  s_fills = true;
  return true;
}

static int here(int from, int to) {
  int count = 0;
  for (int i = from; i < to; i++) count += store_has(s_cover.keys[i]);
  return count;
}

static void fail(void) {
  s_failed = time(NULL);
  if (s_failures < 6) s_failures++;
}

// The first of them that are not here, or that are, but of an older map.
static int wanted(TileKey keys[AT_ONCE], bool old) {
  int count = 0;
  for (s_past = s_next; s_past < s_cover.count && count < AT_ONCE; s_past++) {
    TileKey key = s_cover.keys[s_past];
    if (!store_fresh(key) && store_has(key) == old) keys[count++] = key;
  }
  if (count || !s_next) return count;
  // Those that nobody had are tried again later.
  s_next = 0;
  count = wanted(keys, old);
  if (count) fail();
  return count;
}

// Some of what was asked for cannot be had now. What the app has can be, so that is asked for first.
static void lacking(void) {
  link_forget(ASK_KEEP);
  s_asked = 0;
  if (link_by_app(ASK_KEEP)) s_next = s_past;
  else fail();
}

// Says what is here by looking, for tiles are larger than reckoned where there is much on the map.
static void filled(void) {
  s_fills = false;
  s_next = 0;
  // Some came for the map on screen, and nothing holds those yet.
  store_keep(s_cover.keys, s_cover.count);
  if (walk_following()) s_close = cover_followed(&(Cover) { .has = store_kept });
  if (s_kept.km && !s_kept.place_done) {
    s_kept.place_done = true;
    save();
  }
  s_done = true;
  app_tell(EVENT_TILES);
}

static void step(void *context) {
  s_timer = NULL;
  if (s_asked && time(NULL) - s_asked > PATIENCE) lacking();
  if (s_asked) {
    later(PATIENCE * 1000);
    return;
  }
  if (!s_cover.keys && !plan()) {
    if (!s_timer) s_done = true;
    return;
  }
  TileKey keys[AT_ONCE];
  int count = s_fills ? wanted(keys, false) : 0;
  // What comes first takes the room of the other.
  while (count && !store_room() && s_cover.count > s_first && here(0, s_first) < s_first) {
    s_cover.count = s_cover.count - AT_ONCE > s_first ? s_cover.count - AT_ONCE : s_first;
    store_keep(s_cover.keys, s_cover.count);
  }
  if (count && store_room()) s_done = false;
  else if (s_fills) filled();
  if (!s_fills) count = wanted(keys, true);
  if (!count) {
    let_keys_go();
    return;
  }
  if (link_state() == LINK_AWAY) return;
  uint32_t now = time(NULL);
  uint32_t wait = s_failures ? WAIT << (s_failures < 6 ? s_failures - 1 : 5) : 0;
  if (wait && now - s_failed < wait) later((wait - (now - s_failed)) * 1000 + 500);
  else if (map_screen_moving() || fetch_busy()) later(BUSY_MS);
  else {
    // One after another, so that the link is fast once for all of them and then rests.
    fetch_send(ASK_KEEP, keys, count);
    s_asked = now;
    later(PATIENCE * 1000 + 1000);
  }
}

static void on_event(void *context, const Event *event) {
  switch (event->kind) {
    case EVENT_TILES:
      if (!s_asked) break;
      s_failures = 0;
      s_asked = time(NULL);
      if (link_waits(ASK_KEEP)) break;
      s_asked = 0;
      later(50);
      break;
    case EVENT_MESSAGE:
      if (event->type != TELL_SORRY || event->body[0] != ASK_KEEP) break;
      lacking();
      later(50);
      break;
    case EVENT_LINK:
      s_failures = 0;
      if (link_state() == LINK_AWAY) break;
      // It may have told of a new map, so look again at what is done too.
      link_forget(ASK_KEEP);
      s_asked = s_next = 0;
      later(SETTLE_MS);
      break;
    case EVENT_WALK: {
      uint32_t route = followed();
      if (route ? route == s_kept.route && !s_kept.let_go : !s_kept.route || s_kept.let_go) break;
      if (route) s_done = false;
      start_over(SETTLE_MS);
      break;
    }
    case EVENT_MINUTE:
      if (s_kept.route && s_kept.let_go && (uint32_t)time(NULL) > s_kept.let_go) start_over(50);
      else if (walk_following() && s_close != COVER_ALL && abs(walk_state()->done - s_from) > SLIDE) start_over(50);
      break;
    default: break;
  }
}

void keep_open(void) {
  persist_read_data(KEY_KEPT, &s_kept, sizeof s_kept);
  app_listen(on_event, &s_kept);
  later(SETTLE_MS);
}

void keep_around(int32_t e, int32_t n, int km) {
  Label near;
  s_kept.e = e;
  s_kept.n = n;
  s_kept.km = km;
  s_kept.place_done = s_done = false;
  s_kept.place_first = walk_following();
  uint32_t kinds = 1 << LABEL_HUT | 1 << LABEL_CAMPSITE | 1 << LABEL_PEAK | 1 << LABEL_SADDLE | 1 << LABEL_LAKE | 1 << LABEL_TOWN | 1 << LABEL_SHELTER;
  if (labels_near(e, n, kinds, &near) < 2000) {
    Reader name = reader((const uint8_t *)near.name, strlen(near.name));
    read_text(&name, strlen(near.name), s_kept.name, sizeof s_kept.name);
  } else words_sheet(s_kept.name, sizeof s_kept.name, e, n);
  save();
  s_failures = 0;
  start_over(50);
}

void keep_forget(void) {
  s_kept.km = 0;
  save();
  start_over(50);
}

void keep_hurry(void) {
  s_failures = 0;
  if ((!s_done || s_cover.keys) && !s_asked) later(50);
}

static int part(bool place) {
  bool first = place == s_kept.place_first;
  int from = first ? 0 : s_first, to = first ? s_first : s_cover.count;
  return to > from ? here(from, to) * 100 / (to - from) : 0;
}

KeepState keep_state(void) {
  Cover around = { .has = store_kept };
  bool whole = cover_place(&around, s_kept.e, s_kept.n, s_kept.km);
  KeepState k = { .km = s_kept.km, .name = s_kept.name, .done = s_done, .lacks = whole ? NO_LEVEL : around.level, .close = s_close };
  if (s_done || !s_cover.keys) return k;
  k.place = part(true);
  k.route = part(false);
  if (link_state() == LINK_AWAY) k.waits = "Waits for the phone";
  else if (s_failures) k.waits = "Waits for a signal";
  return k;
}

void keep_note(char *to, int room) {
  KeepState k = keep_state();
  if ((!k.km && !walk_following()) || (!k.done && !s_cover.keys)) return;
  if (k.waits) snprintf(to, room, "%s", k.waits);
  else if (!k.done) snprintf(to, room, "%d%% here", part(!walk_following()));
  else if (!walk_following()) snprintf(to, room, k.lacks == NO_LEVEL ? "%d km kept" : k.lacks < 3 ? "%d km, not all close up" : "No room for it", k.km);
  else if (k.close == COVER_ALL) snprintf(to, room, "The route is kept");
  else if (!k.close) snprintf(to, room, "No room for the route");
  else strcat(words_distance_coarse(to, room, k.close), " of it kept");
}
