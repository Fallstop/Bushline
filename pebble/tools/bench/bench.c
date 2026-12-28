#include "common/link.h"
#include "common/scratch.h"
#include "common/tile.h"
#include "face.h"
#include "limits.h"
#include "relief.h"

// The watchface without its phone: draws each layout over and over on a fixed piece of the map,
// and logs what that takes. run.py builds it, starts it and reads the log.

#define NAMES 7
static const char *const LAYOUTS[NAMES] = { "faded", "ruled", "hands", "topo-stacked", "topo-tall", "white-stacked", "white-tall" };
#define LEVEL 1
#define ENOUGH 400  // milliseconds of drawing

static Window *s_window;
static Face s_face;
static time_t s_now = 1766880480;  // 10:08 in New Zealand
static int s_step;
static uint32_t *s_paint;  // the unused part of the stack
#define PAINTED 800
#define PAINT 0xabcd1234

time_t bench_time(time_t *to) {
  if (to) *to = s_now;
  return s_now;
}

static uint32_t ms(void) {
  time_t t;
  uint16_t part;
  time_ms(&t, &part);
  return (uint32_t)t * 1000 + part;
}

// Since then, if that is under a second: at a full one the seconds and what is over do not change at the same time.
static int since(uint32_t from) { return (ms() - from + 86400000) % 1000; }

static void say(const char *what, const char *of, int took, int times) {
  APP_LOG(APP_LOG_LEVEL_INFO, "bench %s %s %d", what, of, took * 1000 / times);
}

// Draws so often that the clock's milliseconds are fine enough.
static void repeat(GContext *ctx, const char *what, bool all) {
  uint32_t from = ms();
  face_draw(ctx, &s_face, all);
  int times = ENOUGH / (since(from) + 1) + 1;
  from = ms();
  for (int i = 0; i < times; i++) {
    if (!all) s_now += SECONDS_PER_MINUTE;
    face_draw(ctx, &s_face, all);
  }
  say(what, LAYOUTS[s_step], since(from), times);
}

// The most that one malloc can have.
static int largest(void) {
  int least = 0, most = heap_bytes_free();
  while (most - least > 16) {
    int size = (least + most) / 2;
    void *p = malloc(size);
    if (p) least = size;
    else most = size;
    free(p);
  }
  return least;
}

static void memory(const char *of) {
  int unused = 0;
  while (unused < PAINTED && s_paint[unused] == PAINT) unused++;
  APP_LOG(APP_LOG_LEVEL_INFO, "bench heap %s %d", of, (int)heap_bytes_free());
  APP_LOG(APP_LOG_LEVEL_INFO, "bench largest %s %d", of, largest());
  APP_LOG(APP_LOG_LEVEL_INFO, "bench stack %s %d", of, (PAINTED - unused) * 4);
}

// One real block of the map stands for all of the country, as in test/ground.h.
static void bring(const MapView *view) {
  ResHandle block = resource_get_handle(RESOURCE_ID_BLOCK);
  uint16_t lengths[16];
  resource_load(block, (uint8_t *)lengths, sizeof lengths);
  TileKey keys[MAP_TILES];
  int missing = map_missing(view, keys);
  for (int i = 0; i < missing; i++) {
    int which = (tile_y(keys[i]) & 3) * 4 + (tile_x(keys[i]) & 3), at = sizeof lengths;
    for (int t = 0; t < which; t++) at += lengths[t];
    uint8_t *tile = malloc(lengths[which]);
    if (!tile) return;
    resource_load_byte_range(block, at, tile, lengths[which]);
    store_put(keys[i], tile, lengths[which], false);
    free(tile);
  }
}

static void bring_relief(const MapView *view, int apart) {
  ResHandle relief = resource_get_handle(RESOURCE_ID_RELIEF);
  int size = resource_size(relief);
  uint8_t *body = malloc(size);
  if (!body) return;
  resource_load(relief, body, size);
  body[0] = view->level;
  memcpy(body + 1, &view->x, 4);
  memcpy(body + 5, &view->y, 4);
  body[9] = apart;
  relief_take(body, size);
  free(body);
}

static void prepare(void) {
  MapView view;
  s_face.settings.layout = s_step;
  face_view(&s_face, &s_face.place, &view);
  bring(&view);
  int apart = face_contours(&s_face, &view);
  if (apart) bring_relief(&view, apart);
}

static void draw(Layer *layer, GContext *ctx) {
  if (s_step < 0 || s_step >= NAMES) return;
  const char *name = LAYOUTS[s_step];
  map_close();
  uint32_t from = ms();
  map_open(RESOURCE_ID_PRIORS, MAP_BLOCKS);
  face_draw(ctx, &s_face, true);
  say("first", name, since(from), 1);
  repeat(ctx, "all", true);
  repeat(ctx, "minute", false);
  store_spare();  // as main.c does when all is drawn
  memory(name);
}

static void next(void *context) {
  s_step++;
  if (s_step == NAMES) {
    APP_LOG(APP_LOG_LEVEL_INFO, "bench done");
    return;
  }
  prepare();
  layer_mark_dirty(window_get_root_layer(s_window));
  app_timer_register(2500, next, NULL);
}

static void take(uint8_t type, const uint8_t *body, int length) {}
static void on_link(void) {}

int main(void) {
  uint32_t here;
  s_paint = &here - 40 - PAINTED;
  for (int i = 0; i < PAINTED; i++) s_paint[i] = PAINT;
  store_open(SLOTS, MEMORY);
  uint32_t from = ms();
  face_open();
  say("open", "face", since(from), 1);
  s_face = (Face) { .settings = { .level = LEVEL, .often = 10 }, .visible = SCREEN };
  s_face.place.fix = (Fix) { .time = s_now, .e = map_east(LEVEL, 300 * 512 >> LEVEL), .n = map_north(LEVEL, 760 * 512 >> LEVEL), .accuracy = 8, .height = 1290 };
  s_window = window_create();
  window_set_background_color(s_window, GColorClear);
  layer_set_update_proc(window_get_root_layer(s_window), draw);
  s_step = -1;
  app_timer_register(1000, next, NULL);
  window_stack_push(s_window, false);
  link_open(8160, take, on_link);
  app_event_loop();
  link_close();
  store_close();
  face_close();
  window_destroy(s_window);
}
