#include "fetch.h"
#include "app.h"
#include "common/link.h"
#include "common/messages.h"
#include "common/tile.h"

#define PATIENCE 25     // seconds for the next tile
#define LATE 8          // seconds with nothing to show, before we say so
#define WAIT 15         // after a failure, and twice as long after each more
#define WAIT_ELSEWHERE 4  // the same for ground not asked for yet: the phone may have that
#define WARM 8          // the link stays fast for 10 s after a message
#define WORTHWHILE 4    // tiles that nobody has asked to see yet

bool g_no_tiles;

static TileKey s_asked[AT_ONCE];
static int s_count;
static uint32_t s_heard;   // when a tile last came, or the request went
static uint32_t s_failed;  // when it last failed
static uint8_t s_failures;
static uint32_t s_bare;    // since when there has been nothing to show, or 0
static AppTimer *s_late;
static MapView s_from;     // the view last asked for

void fetch_send(uint8_t type, const TileKey *keys, int count) {
  uint8_t body[AT_ONCE * TILE_NAME], *at = body;
  _Static_assert(sizeof body <= LINK_MOST, "one message");
  for (int i = 0; i < count; i++, at += TILE_NAME) {
    int x = tile_x(keys[i]), y = tile_y(keys[i]);
    at[0] = tile_level(keys[i]);
    at[1] = x & 255;
    at[2] = x >> 8;
    at[3] = y & 255;
    at[4] = y >> 8;
  }
  link_send(type, body, at - body);
}

static bool in(const TileKey *keys, int count, TileKey key) {
  while (count > 0 && keys[count - 1] != key) count--;
  return count > 0;
}

// Adds what will likely be wanted next: a tile further the way we go, and the next levels.
static int add_next(TileKey *keys, int count, const MapView *view) {
  int32_t dx = view->x - s_from.x, dy = view->y - s_from.y, far = abs(dx) > abs(dy) ? abs(dx) : abs(dy);
  for (int k = 0; k < 3; k++) {
    MapView next = *view;
    if (!k) {
      if (view->level != s_from.level || far < TILE_SIZE / 8 || far >= 1 << 14) continue;
      next.x += dx * TILE_SIZE / far;
      next.y += dy * TILE_SIZE / far;
    } else {
      next.level += k == 1 ? 1 : -1;
      if (next.level < 0 || next.level >= LEVELS) continue;
      next.x = k == 1 ? view->x >> 1 : view->x << 1;
      next.y = k == 1 ? view->y >> 1 : view->y << 1;
    }
    TileKey more[MAP_TILES];
    int missing = map_missing(&next, more), most = k ? 6 : AT_ONCE;
    for (int i = 0; i < missing && most > 0 && count < AT_ONCE; i++) {
      if (in(keys, count, more[i])) continue;
      keys[count++] = more[i];
      most--;
    }
  }
  return count;
}

// Whether there is nothing to show in the middle, not even something coarser.
static bool is_bare(const MapView *view) {
  for (int up = 0; up <= 3 && view->level + up < LEVELS; up++) {
    if (store_has(tile_key(view->level + up, view->x >> (TILE_BITS + up), view->y >> (TILE_BITS + up)))) return false;
  }
  return true;
}

// Nothing else may happen while the phone waits for an answer.
static void late(void *context) {
  s_late = NULL;
  app_tell(EVENT_TILES);
}

static bool coming(void) { return link_waits(ASK_TILES); }
bool fetch_busy(void) { return coming() && (uint32_t)time(NULL) - s_heard <= PATIENCE; }

void fetch_view(const MapView *view) {
  TileKey keys[AT_ONCE];
  uint32_t now = time(NULL);
  int missing = map_missing(view, keys), count = missing;
  if (coming() && !fetch_busy()) fetch_failed();
  bool away = link_state() == LINK_AWAY;
  if (!is_bare(view)) {
    s_bare = 0;
  } else if (!s_bare) {
    s_bare = now;
    if (!s_late || !app_timer_reschedule(s_late, LATE * 1000)) s_late = app_timer_register(LATE * 1000, late, NULL);
  }
  g_no_tiles = s_bare && (away || s_failures || now - s_bare >= LATE);
  if (away) return;
  bool elsewhere = false;
  for (int i = 0; i < missing; i++) elsewhere |= !in(s_asked, s_count, keys[i]);
  if (coming()) {
    if (!elsewhere) return;
  } else if (s_failures) {
    // The app does not need the signal that the script lacks.
    uint32_t wait = elsewhere ? link_by_app(ASK_TILES) ? 0 : WAIT_ELSEWHERE : WAIT << (s_failures < 5 ? s_failures - 1 : 4);
    if (!missing || now - s_failed < wait) return;
  } else if (!missing && now - s_heard > WARM) {
    return;
  }
  count = add_next(keys, count, view);
  if (!missing && count < WORTHWHILE) return;
  memcpy(s_asked, keys, sizeof keys);
  s_count = count;
  s_heard = now;
  s_from = *view;
  fetch_send(ASK_TILES, keys, count);
}

void fetch_came(TileKey key) {
  s_failures = 0;
  s_heard = time(NULL);
  for (int i = 0; i < s_count; i++) {
    if (s_asked[i] != key) continue;
    s_asked[i] = s_asked[--s_count];
    break;
  }
}

void fetch_failed(void) {
  link_forget(ASK_TILES);
  s_failed = time(NULL);
  if (s_failures < 255) s_failures++;
}

bool fetch_failing(void) { return s_failures || link_state() == LINK_AWAY; }

void fetch_reset(void) {
  link_forget(ASK_TILES);
  s_failures = s_count = s_bare = 0;
}
