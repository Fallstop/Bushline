#include "../common/c/labels.h"
#include "ground.h"
#include "../common/c/geo.h"

// Every letter a block of six by eight, and every symbol one of eight by eight.
static uint32_t s_font[1024];
static const Glyphs *font(void) {
  uint8_t *at = (uint8_t *)s_font;
  int count = 0;
  memcpy(at + 1, (uint8_t[]) { 8, 10, 4 }, 3);
  for (int code = 32; code < 0xe010; code++) {
    if (code == 127) code = 0xe000;
    bool letter = code < 127;
    uint16_t head[2] = { code, 0 };
    memcpy(at + 4 + count * 10, head, 4);
    memcpy(at + 8 + count * 10, (uint8_t[]) { letter ? 6 : 8, 8, letter ? 0 : 252, letter ? 8 : 4, 7, 0 }, 6);
    count++;
  }
  at[0] = count;
  memset(at + 4 + count * 10, 0xff, 8);
  return (const Glyphs *)s_font;
}

typedef struct { int count, huts; Label hut; } Tally;
static bool tally(void *context, const Label *l) {
  Tally *t = context;
  t->count++;
  CHECK(l->kind <= LABEL_SHELTER && strlen(l->name) < LABEL_ROOM, "a label of kind %d", l->kind);
  CHECK(l->kind != LABEL_SPOT || l->height != NO_HEIGHT, "a spot with no height");
  if (l->kind == LABEL_HUT) t->huts++, t->hut = *l;
  return true;
}

static int inked(const MapView *view) {
  int count = 0;
  memset(g_screen, 1, sizeof g_screen);
  Ink ink = ink_begin(NULL, view->top, view->bottom);
  GRect keep = GRect(120, 120, 20, 20);
  labels_draw(&ink, view, font(), font(), &keep, 1);
  ink_end(NULL, &ink);
  for (int i = 0; i < SCREEN * SCREEN; i++) {
    if (g_screen[i] == 1) continue;
    int x = i % SCREEN, y = i / SCREEN;
    int from, to;
    ink_span(y, &from, &to);
    CHECK(x >= from - 1 && x <= to && y >= view->top && y < view->bottom, "ink at %d, %d", x, y);
    CHECK(x < 121 || x > 138 || y < 121 || y > 138, "a name over what is to be kept, at %d, %d", x, y);
    count++;
  }
  return count;
}

static void reads(void) {
  store_open(320, 6000);
  MapView view = ground_view(1);
  CHECK(!inked(&view), "names with no tiles");
  ground_bring(&view);
  Tally t = { 0 };
  labels_each(&view, tally, &t);
  CHECK(t.count > 10 && t.huts, "%d labels, %d huts", t.count, t.huts);
  CHECK(inked(&view) > 1000, "no names drawn");

  // A tap on the hut finds it, wherever it is on the screen.
  int32_t e = map_east(1, t.hut.x), n = map_north(1, t.hut.y), x, y;
  for (int turn = 0; turn < TRIG_MAX_ANGLE; turn += 5000) {
    MapView at = view;
    at.turn = turn;
    map_point(&at, e, n, &x, &y);
    Label found;
    if (x < 20 || x > 240 || y < 20 || y > 240) continue;
    CHECK(labels_at(&at, x + 5, y - 5, &found) && found.id == t.hut.id, "no hut at %d, %d", (int)x, (int)y);
  }
  // The nearest hut to one is itself, and from further than any there is none.
  MapView wide = ground_view(2);
  ground_bring(&wide);
  t = (Tally) { 0 };
  labels_each(&wide, tally, &t);
  Label found;
  e = map_east(2, t.hut.x), n = map_north(2, t.hut.y);
  uint32_t away = labels_near(e + 40, n - 30, 1 << LABEL_HUT, &found);
  CHECK(found.id == t.hut.id && away < 70, "%s at %u m", found.name, away);
  CHECK(abs(found.x - e) <= 16 && abs(found.y - n) <= 16, "%s is at %d, %d", found.name, (int)found.x, (int)found.y);
  SAME(labels_near(e + 200000, n, 1 << LABEL_HUT, &found), LABELS_NONE);

  // From flash once, and never again while it is on show.
  store_close();
  store_open(320, 6000);
  g_flash.reads = g_flash.walked = 0;
  map_open(0, MAP_BLOCKS);
  map_fill(&view, MAP_TILES, true);
  inked(&view);
  printf("  a screen from flash: %d reads, %ld records passed\n", g_flash.reads, g_flash.walked);
  CHECK(g_flash.reads < 50, "%d reads", g_flash.reads);
  g_flash.reads = 0;
  for (int i = 0; i < 5; i++) inked(&view);
  SAME(g_flash.reads, 0);
  map_close();
  store_close();
  store_open(320, 6000);
  g_flash.reads = 0;
  inked(&view);
  CHECK(g_flash.reads && g_flash.reads <= 27, "%d reads for the names alone", g_flash.reads);
  store_close();
}

// Tiles cut short anywhere are read no further than they go.
static void cut_short(void) {
  MapView view = ground_view(1);
  store_open(320, 6000);
  TileKey keys[MAP_TILES];
  int count = map_tiles(&view, keys);
  for (int i = 0; i < count; i++) {
    int length;
    const uint8_t *data = ground_tile(keys[i], &length);
    int coded = 2 + (data[0] | data[1] << 8);
    for (int cut = coded - 3; cut < length; cut++) {
      Tally t = { 0 };
      store_put(keys[i], data, cut, false);
      labels_each(&view, tally, &t);
    }
    store_put(keys[i], data, 1, false);
  }
  Tally t = { 0 };
  labels_each(&view, tally, &t);
  SAME(t.count, 0);
  store_close();
}

int main(void) {
  printf("labels\n");
  flash_erase();
  ground_load("golden/block.bin");
  reads();
  flash_erase();
  cut_short();
  return DONE();
}
