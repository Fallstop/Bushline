#include "../common/c/cells.h"
#include "ground.h"
#include <math.h>

static uint32_t s_seed = 7;
static int some(int below) { return (s_seed = s_seed * 1103515245 + 12345) / 65536 % below; }

static void draw(const MapView *view) {
  Ink ink = ink_begin(NULL, view->top, view->bottom);
  map_draw(&ink, view, THEME_DAY);
  ink_end(NULL, &ink);
}

static uint8_t colour(int32_t gx, int32_t gy) { return THEME_DAY[s_ground[gy & 511][gx & 511]][(gy & 1) * 2 + (gx & 1)]; }

// Every pixel in view is the ground's own. Says how many are not.
static int wrong(const MapView *view) {
  int bad = 0;
  memset(g_screen, 1, sizeof g_screen);
  draw(view);
  for (int y = view->top; y < view->bottom; y++) {
    int from, to;
    ink_span(y, &from, &to);
    for (int x = from; x < to; x++) bad += g_screen[y * SCREEN + x] != colour(view->x - MIDDLE + x, view->y - MIDDLE + y);
  }
  return bad;
}

static bool near_class(int32_t gx, int32_t gy, uint8_t got) {
  for (int dy = -2; dy <= 2; dy++) {
    for (int dx = -2; dx <= 2; dx++) {
      const uint8_t *c = THEME_DAY[s_ground[(gy + dy) & 511][(gx + dx) & 511]];
      if (memchr(c, got, 4)) return true;
    }
  }
  return false;
}

static int wrong_turned(const MapView *view) {
  int bad = 0;
  draw(view);
  for (int y = view->top; y < view->bottom; y++) {
    int from, to;
    ink_span(y, &from, &to);
    for (int x = from; x < to; x++) {
      int32_t e, n;
      map_place(view, x, y, &e, &n);
      bad += !near_class(map_x(view->level, e), map_y(view->level, n), g_screen[y * SCREEN + x]);
    }
  }
  return bad;
}

static void moves(bool above) {
  CHECK(map_open(0, above ? MAP_BLOCKS_ABOVE : MAP_BLOCKS), "no room for the picture");
  MapView view = ground_view(1);
  if (above) view.bottom = 158;
  for (int i = 0; i < 400; i++) {
    view.x += some(61) - 30;
    view.y += some(61) - 30;
    if (i % 50 == 49) view.x += some(2000);
    ground_bring(&view);
    int calls = 0;
    while (map_fill(&view, 1, false) == MAP_MORE) calls++;
    CHECK(calls <= MAP_TILES, "%d tiles drawn", calls);
    int bad = wrong(&view);
    CHECK(!bad, "%d pixels are not the ground's after %d moves", bad, i);
  }
  for (int i = 0; i < 200; i++) {
    view.turn = some(TRIG_MAX_ANGLE);
    view.x += some(31) - 15;
    view.y += some(31) - 15;
    ground_bring(&view);
    while (map_fill(&view, 1, false) == MAP_MORE) {}
    int bad = wrong_turned(&view);
    CHECK(bad < 40, "%d pixels are not the ground's, turned %d", bad, (int)view.turn);
  }
  map_close();
}

static void changes_level(void) {
  flash_erase();
  store_open(320, 6000);
  map_open(0, MAP_BLOCKS);
  MapView view = ground_view(2);
  ground_bring(&view);
  SAME(map_fill(&view, MAP_TILES, false), MAP_DONE);
  // The last picture stays until all of the next is here, or the wait is over.
  MapView in = ground_view(1);
  SAME(map_fill(&in, MAP_TILES, false), MAP_WAITING);
  SAME(map_fill(&in, MAP_TILES, true), MAP_DONE);
  // Then it is the coarse tiles, enlarged.
  draw(&in);
  int bad = 0;
  for (int x = 0; x < SCREEN; x++) {
    int32_t gx = (in.x - MIDDLE + x) >> 1, gy = in.y >> 1;
    bad += !memchr(THEME_DAY[s_ground[gy & 511][gx & 511]], g_screen[MIDDLE * SCREEN + x], 4);
  }
  SAME(bad, 0);
  ground_bring(&in);
  while (map_fill(&in, 1, false) == MAP_MORE) {}
  SAME(wrong(&in), 0);
  // Those of an older map do, and so do those of three levels up.
  store_edition(5, false);
  CHECK(store_edition(6, false), "a new map");
  SAME(map_fill(&view, MAP_TILES, false), MAP_DONE);
  SAME(wrong(&view), 0);
  view = ground_view(3);
  view.x += 5000;
  ground_bring(&view);
  in = ground_view(0);
  in.x += 5000 << 3;
  SAME(map_fill(&in, MAP_TILES, true), MAP_DONE);
  draw(&in);
  for (int x = 0; x < SCREEN; x++) {
    int32_t gx = (in.x - MIDDLE + x) >> 3, gy = in.y >> 3;
    bad += !memchr(THEME_DAY[s_ground[gy & 511][gx & 511]], g_screen[MIDDLE * SCREEN + x], 4);
  }
  SAME(bad, 0);
  map_close();
  store_close();
}

// What is drawn from an older map stays until the new tile is here, also when the store has long lost the old one.
static void another_edition(void) {
  flash_erase();
  store_open(320, 6000);
  store_edition(5, false);
  map_open(0, MAP_BLOCKS);
  MapView view = ground_view(1);
  ground_bring(&view);
  SAME(map_fill(&view, MAP_TILES, true), MAP_DONE);
  for (uint32_t edition = 6; edition < 9; edition++) {
    CHECK(store_edition(edition, false), "%d is not another", (int)edition);
    CHECK(!store_edition(edition, false), "%d is another twice", (int)edition);
    map_old();
    if (edition == 7) {
      store_close();
      flash_erase();
      store_open(320, 6000);
      store_edition(7, false);
    }
    // Drawn anew from the old tiles, as after a start.
    if (edition == 8) {
      map_close();
      map_open(0, MAP_BLOCKS);
    }
    map_fill(&view, MAP_TILES, true);
    SAME(wrong(&view), 0);
    ground_load(edition & 1 ? "golden/block.bin" : "golden/city.bin");
    CHECK(wrong(&view) > 9000, "the two are alike");
    ground_bring(&view);
    map_fill(&view, MAP_TILES, true);
    SAME(wrong(&view), 0);
  }
  ground_load("golden/block.bin");
  map_close();
  store_close();
}

static void enlarged(void) {
  flash_erase();
  store_open(320, 6000);
  map_open(0, MAP_BLOCKS);
  for (int zoom = 256; zoom <= 512; zoom += 37) {
    MapView view = ground_view(5);
    view.zoom = zoom;
    ground_bring(&view);
    while (map_fill(&view, MAP_TILES, true) == MAP_MORE) {}
    draw(&view);
    int bad = 0;
    for (int x = 0; x < SCREEN; x++) {
      int32_t gx = view.x + (int)floor((x - MIDDLE) * 256.0 / zoom + 0.5);
      bad += g_screen[MIDDLE * SCREEN + x] != THEME_DAY[s_ground[view.y & 511][gx & 511]][x & 1];
    }
    // Rounding may move the edge of a pixel by one.
    CHECK(bad <= SCREEN / 50, "enlarged by %d: %d pixels wrong", zoom, bad);
    int32_t x, y;
    map_point(&view, map_east(5, view.x + 50), map_north(5, view.y - 40), &x, &y);
    NEAR(x, MIDDLE + 50 * zoom / 256, 2);
    NEAR(y, MIDDLE - 40 * zoom / 256, 2);
  }
  map_close();
  store_close();
}

// A redraw can come between a move and the filling: what comes into view is then blank, not ground from elsewhere.
static void drawn_too_soon(void) {
  flash_erase();
  store_open(320, 6000);
  map_open(0, MAP_BLOCKS);
  MapView view = ground_view(1);
  ground_bring(&view);
  while (map_fill(&view, MAP_TILES, true) == MAP_MORE) {}
  view.x += 80;
  view.y -= 40;
  draw(&view);
  int bad = 0;
  for (int y = 0; y < SCREEN; y++) {
    int from, to;
    ink_span(y, &from, &to);
    for (int x = from; x < to; x++) {
      int32_t gx = view.x - MIDDLE + x, gy = view.y - MIDDLE + y;
      uint8_t got = g_screen[y * SCREEN + x];
      bool dot = (gx & (CELL - 1)) == CELL / 2 && (gy & (CELL - 1)) == CELL / 2;
      bad += got != colour(gx, gy) && got != THEME_DAY[CLASS_PAPER][0] && !dot;
    }
  }
  SAME(bad, 0);
  map_close();
  store_close();
}

static void asks_for_tiles(void) {
  MapView view = ground_view(0);
  for (int i = 0; i < 300; i++) {
    view.x += some(300);
    view.turn = i % 3 ? some(TRIG_MAX_ANGLE) : 0;
    view.bottom = i % 2 ? 158 : SCREEN;
    TileKey keys[MAP_TILES + 1];
    keys[MAP_TILES] = 1;
    int count = map_tiles(&view, keys);
    CHECK(count > 0 && count <= MAP_TILES && keys[MAP_TILES] == 1, "%d tiles", count);
    // Every pixel is on one of them, but for those at the rim that rounding moves over an edge.
    for (int y = 0; y < view.bottom; y += 3) {
      int from, to;
      ink_span(y, &from, &to);
      for (int x = from; x < to; x += 3) {
        int32_t e, n;
        if ((x - MIDDLE) * (x - MIDDLE) + (y - MIDDLE) * (y - MIDDLE) > 127 * 127 || y < 2 || y > view.bottom - 3) continue;
        map_place(&view, x, y, &e, &n);
        TileKey key = tile_key(0, map_x(0, e) >> TILE_BITS, map_y(0, n) >> TILE_BITS);
        int at = 0;
        while (at < count && keys[at] != key) at++;
        CHECK(at < count, "no tile asked for at %d, %d", x, y);
      }
    }
  }
  // The corner of the grid has nothing beyond it.
  MapView corner = { .level = 1, .x = 10, .y = 10, .bottom = SCREEN };
  TileKey keys[MAP_TILES];
  SAME(map_tiles(&corner, keys), 3);
}

static void places(void) {
  for (int i = 0; i < 1000; i++) {
    MapView view = ground_view(some(LEVELS));
    view.turn = some(TRIG_MAX_ANGLE);
    int x = some(SCREEN), y = some(SCREEN);
    int32_t e, n, bx, by;
    map_place(&view, x, y, &e, &n);
    map_point(&view, e, n, &bx, &by);
    CHECK(abs(bx - x) <= 2 && abs(by - y) <= 2, "%d, %d came back as %d, %d", x, y, (int)bx, (int)by);
  }
}

// Cells of every number of classes, put and dropped in no order: each stays what it was until there is no room.
static void cells(void) {
  static uint32_t want[CELLS * CELLS][CELL_WORDS];
  static bool there[CELLS * CELLS];
  SAME(cells_open(4), 1);
  int full = 0;
  for (int i = 0; i < 20000; i++) {
    int slot = some(CELLS * CELLS), colours = 1 + some(16);
    uint8_t classes[16];
    for (int k = 0; k < colours; k++) classes[k] = some(16);
    uint32_t seen = 0;
    memset(want[slot], 0, sizeof want[slot]);
    for (int p = 0; p < CELL * CELL; p++) {
      int c = classes[some(colours)];
      want[slot][p >> 3] |= (uint32_t)c << (p & 7) * 4;
      seen |= 1 << c;
    }
    Cell *cell = (Cell *)g_cells + slot;
    there[slot] = cell_put(cell, want[slot], seen, i & 1);
    if (there[slot]) SAME(!(*cell & CELL_ROUGH), !(i & 1));
    else full++;
    // About as many as there is room for.
    slot = some(CELLS * CELLS);
    ((Cell *)g_cells)[slot] = 0;
    there[slot] = false;
    slot = some(CELLS * CELLS);
    if (some(3)) ((Cell *)g_cells)[slot] = 0, there[slot] = false;
    if (i % 100) continue;
    if (!some(4)) cells_spare();
    for (int s = 0; s < CELLS * CELLS; s++) {
      if (!there[s]) continue;
      CellLook look = cell_look(((Cell *)g_cells)[s]);
      for (int p = 0; p < CELL * CELL; p++) {
        int c = want[s][p >> 3] >> (p & 7) * 4 & 15;
        if (cell_class(&look, p & 15, p >> 4) != c) SAME(cell_class(&look, p & 15, p >> 4), c);
      }
    }
  }
  CHECK(full > 100 && full < 15000, "%d were refused", full);
  // Four blocks at the most, and one when there is nothing to keep.
  int32_t before = g_free;
  memset(g_cells, 0, sizeof g_cells);
  cells_spare();
  SAME(g_free - before, 3 * (2048 + 4));
  cells_close();
}

static void little_memory(void) {
  MapView view = ground_view(1);
  for (int room = 0; room < 40000; room += 1000) {
    long more = g_free - room;
    g_free = room;
    bool open = map_open(0, MAP_BLOCKS);
    ground_bring(&view);
    int calls = 0;
    while (map_fill(&view, 1, true) == MAP_MORE) CHECK(++calls <= MAP_TILES, "never done with %d", room);
    draw(&view);
    if (open) map_close();
    g_free += more;
  }
}

int main(void) {
  printf("map\n");
  flash_erase();
  ground_load("golden/block.bin");
  store_open(320, 6000);
  moves(false);
  moves(true);
  store_close();
  changes_level();
  another_edition();
  enlarged();
  drawn_too_soon();
  asks_for_tiles();
  places();
  cells();
  long all = g_free;
  store_open(320, 6000);
  little_memory();
  store_close();
  SAME(g_free, all);
  return DONE();
}
