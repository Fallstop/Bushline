#include "../common/c/store.h"
#include "check.h"
#include "pebble.h"

#define SLOTS 320
#define MEMORY 6000
#define KEEPS (SLOTS * STORE_EACH / 5 * 4)

// Tiles made up from their keys: sizes as those of the map are, a few of them open sea.
static uint8_t s_tile[4096];
static int s_salt;  // of the edition

static int made(TileKey key) {
  uint32_t r = key * 2654435761u + s_salt;
  int length = r % 23 == 0 ? 0 : 200 + (r >> 8) % 900 + ((r >> 5) % 16 == 0 ? 1000 : 0);
  for (int i = 0; i < length; i++) s_tile[i] = (r = r * 1103515245 + 12345) >> 16;
  if (length) {
    int coded = length - 2 - (key & 63) * 2;
    s_tile[0] = coded;
    s_tile[1] = coded >> 8;
  }
  return length;
}

static TileKey nth(int i) { return tile_key(i % 5, 2300 + i * 7 % 400, 6000 + i / 3); }
static void put(int i, bool keep) {
  int length = made(nth(i));
  store_put(nth(i), s_tile, length, keep);
}

static void named(int i) {
  int want = made(nth(i)), from = want < 2 ? want : 2 + (s_tile[0] | s_tile[1] << 8), length = -1;
  const uint8_t *got = store_labels(nth(i), &length);
  CHECK(!got || (length == want - from && !memcmp(got, s_tile + from, length)), "labels of tile %d are not its own", i);
}

// Whether a tile that is here is as it was sent. Says if it is here at all.
static bool right(int i) {
  int length = -1, want = made(nth(i));
  const uint8_t *got = store_get(nth(i), &length);
  if (!got) return false;
  CHECK(length == want && !memcmp(got, s_tile, want), "tile %d: %d bytes, not %d, or other ones", i, length, want);
  named(i);
  return true;
}

static void settle(void) { while (store_settle()) {} }
static void restart(void) {
  store_close();
  store_open(SLOTS, MEMORY);
}

static void begin(void) {
  flash_erase();
  s_salt = 0;
  store_open(SLOTS, MEMORY);
}

static void holds(void) {
  long free_before = g_free;
  begin();
  for (int i = 0; i < 150; i++) {
    put(i, false);
    if (i % 4 == 0) store_settle();
  }
  for (int i = 0; i < 150; i++) CHECK(right(i), "lost tile %d", i);
  restart();
  for (int i = 149; i >= 0; i--) CHECK(right(i), "lost tile %d over a restart", i);
  store_close();
  SAME(g_free, free_before);
}

static void lets_go_in_order(void) {
  begin();
  for (int i = 0; i < 200; i++) put(i, false);
  settle();
  // The first fifty are looked at again, and more come than there is room for.
  for (int i = 0; i < 50; i++) right(i);
  for (int i = 200; i < 330; i++) put(i, false);
  settle();
  for (int i = 0; i < 50; i++) CHECK(store_has(nth(i)), "let go of tile %d, just looked at", i);
  int first = 50;
  while (first < 330 && !store_has(nth(first))) first++;
  for (int i = first; i < 330; i++) CHECK(store_has(nth(i)), "let go of tile %d before %d", i, first);
  CHECK(first > 60 && first < 200, "the oldest left is %d", first);
  // The order outlives the app.
  restart();
  right(first);
  right(first + 1);
  restart();
  for (int i = 330; i < 380; i++) put(i, false);
  settle();
  CHECK(store_has(nth(first)) && store_has(nth(first + 1)) && !store_has(nth(first + 2)), "forgot what was used last");
  store_close();
}

static void keeps(void) {
  begin();
  int kept = 0;
  while (store_room() > 2600) put(kept++, true);
  CHECK(kept > 170 && kept < 256, "%d tiles kept", kept);
  for (int i = 1000; i < 2000; i++) {
    put(i, false);
    if (i % 3 == 0) store_settle();
    if (i % 400 == 0) restart();
  }
  settle();
  for (int i = 0; i < kept; i++) CHECK(right(i), "lost kept tile %d", i);
  int passing = 0;
  for (int i = 1000; i < 2000; i++) passing += store_has(nth(i));
  CHECK(passing > 35, "only %d others", passing);
  // One that is kept stays so when it comes again unasked.
  put(0, false);
  for (int i = 2000; i < 2200; i++) put(i, false);
  CHECK(right(0), "a second copy of a kept tile was not kept");
  // No more than there is room for, and it says so.
  bool ok = true;
  for (int i = 3000; i < 3040 && ok; i++) ok = store_put(nth(i), s_tile, made(nth(i)), true);
  CHECK(!ok && !store_room(), "kept more than there is room for");
  // Others in their place: those left out can go.
  TileKey keys[20];
  for (int i = 0; i < 20; i++) keys[i] = nth(i + 30);
  SAME(store_keep(keys, 20), 20);
  CHECK(store_room() > KEEPS - 40000, "room %d", store_room());
  for (int i = 4000; i < 4500; i++) put(i, false);
  settle();
  for (int i = 0; i < kept; i++) CHECK(store_has(nth(i)) == (i >= 30 && i < 50), "tile %d", i);
  store_close();
}

// A store so small that a tile brought in puts others out, even the one that is being asked for.
static void crowded(void) {
  uint32_t r = 5;
  for (int round = 0; round < 60; round++) {
    flash_erase();
    store_open(4 + round % 12, 3000);
    for (int i = 0; i < 1500; i++) {
      r = r * 1103515245 + 12345;
      int which = r >> 16 & 31;
      switch (r >> 24 & 7) {
        case 0: case 1: put(which, false); break;
        case 2: put(which, true); break;
        case 3: case 4: right(which); break;
        case 5: named(which); break;
        case 6: store_settle(); break;
        case 7: {
          if (i % 4) break;
          TileKey keys[] = { nth(which), nth(which / 2), nth(which / 3) };
          int here = store_has(keys[0]) + store_has(keys[1]) + store_has(keys[2]);
          CHECK(store_keep(keys, 3) <= here, "keeps more than there is");
          for (int k = 0; k < 3; k++) CHECK(store_kept(keys[k]) || !store_has(keys[k]) || !store_room(), "tile %d is here, and is not kept", which / (k + 1));
        }
      }
    }
    store_close();
  }
}

static void fits(void) {
  // Whatever comes, what is in flash stays within what was given to it.
  begin();
  for (int i = 0; i < 4000; i++) {
    put(i, i % 9 == 0 && store_room() > 40000);
    store_settle();
    CHECK(g_flash.live < SLOTS * STORE_EACH + 4000, "%d bytes in flash", g_flash.live);
  }
  printf("  4000 tiles: %d KB held in a file of %d KB, rewritten %d times\n", g_flash.live / 1024, g_flash.size / 1024, g_flash.rewrites);
  store_close();
}

static void new_edition(void) {
  begin();
  store_edition(7, false);
  for (int i = 0; i < 100; i++) put(i, i < 50);
  store_edition(0, false);
  store_edition(7, false);
  CHECK(right(0) && right(99), "let go of tiles of this edition");
  // Those of the last one serve until the new ones are here, and are asked for.
  CHECK(store_edition(8, false), "a new map");
  for (int i = 0; i < 100; i++) CHECK(right(i) && !store_fresh(nth(i)), "tile %d is gone, or taken for a new one", i);
  restart();
  s_salt = 99;
  for (int i = 0; i < 100; i += 2) {
    put(i, i < 50);
    CHECK(store_fresh(nth(i)), "tile %d has come, and would be asked for again", i);
  }
  settle();
  restart();
  for (int i = 0; i < 100; i++) {
    s_salt = i % 2 ? 0 : 99;
    CHECK(right(i) && store_fresh(nth(i)) == !(i % 2) && store_kept(nth(i)) == (i < 50), "tile %d is not as it should be", i);
  }
  store_close();
  s_salt = 0;
}

// The server and the phone app each draw the map. Who answers may change every day.
static void two_editions(void) {
  begin();
  for (int i = 0; i < 100; i++) put(i, i < 50);
  CHECK(!store_edition(7, false) && !store_edition(3, true), "the first of either is no new map");
  for (int day = 0; day < 20; day++) CHECK(!store_edition(day % 2 ? 3 : 7, day % 2), "day %d", day);
  restart();
  for (int i = 0; i < 100; i++) CHECK(right(i) && store_fresh(nth(i)), "tile %d is as good as it was", i);
  CHECK(store_edition(4, true) && !store_edition(4, true), "a new map of the app's");
  for (int i = 0; i < 100; i++) CHECK(right(i) && !store_fresh(nth(i)), "tile %d is old", i);
  put(5, true);
  CHECK(!store_edition(7, false) && store_fresh(nth(5)), "the server's is still the same");
  store_close();
}

// As much as can be kept, and then all of it again from a new map, whose tiles are larger or smaller.
static void renewed(void) {
  begin();
  store_edition(7, false);
  int kept = 0;
  while (store_room()) put(kept++, true);
  // A last one may not have fitted.
  if (!store_has(nth(kept - 1))) kept--;
  for (int i = 1000; i < 1200; i++) put(i, false);
  settle();
  CHECK(store_edition(8, false), "a new map");
  int wrote = g_flash.writes, rewrites = g_flash.rewrites;
  for (int i = 0; i < kept; i++) {
    s_salt = 99;
    // One that is seen on the way comes for the screen, and stays kept.
    put(i, i % 7);
    if (i % 16 == 15) settle();
    for (int k = i % 10; k < kept; k += 10) CHECK(store_kept(nth(k)), "tile %d went while tile %d was renewed", k, i);
  }
  settle();
  restart();
  int fresh = 0;
  for (int i = 0; i < kept; i++) {
    int length;
    const uint8_t *got = store_get(nth(i), &length);
    s_salt = 99;
    bool now = got && made(nth(i)) == length && !memcmp(got, s_tile, length);
    s_salt = 0;
    fresh += now;
    CHECK(now || right(i), "tile %d is neither the old one nor the new one", i);
    CHECK(store_fresh(nth(i)), "tile %d would be asked for for ever", i);
  }
  printf("  %d of %d kept tiles renewed in %d writes, the file rewritten %d times\n", fresh, kept, g_flash.writes - wrote, g_flash.rewrites - rewrites);
  CHECK(fresh > kept * 9 / 10 && g_flash.rewrites - rewrites < 6, "too few, or too often");
  store_close();
}

// Work as it goes, with the power cut at each write in turn. What is there after must be right.
static void work(void) {
  for (int i = 0; i < 12; i++) put(i, i % 3 == 0);
  settle();
  CHECK(store_edition(5, false), "a new map");
  s_salt = 99;
  for (int i = 0; i < 12; i++) put(i, i % 4 == 0);
  settle();
  TileKey keys[] = { nth(1), nth(2) };
  store_keep(keys, 2);
  for (int i = 12; i < 24; i++) put(i, false);
  store_close();
}

static void power_cuts(void) {
  static volatile int cut;
  for (cut = 0;; cut++) {
    flash_erase();
    s_salt = 0;
    // A store so small that tiles are written over others.
    store_open(14, 3000);
    store_edition(4, false);
    g_flash.writes_left = cut;
    if (!setjmp(g_flash.cut)) {
      work();
      break;
    }
    g_flash.writes_left = -1;
    // Gives back its memory, and writes nothing.
    g_flash.most = -1;
    store_close();
    g_flash.most = 1 << 20;
    store_open(14, 3000);
    int now = persist_read_int(99) == 5 ? 99 : 0;
    for (int i = 0; i < 24; i++) {
      s_salt = store_fresh(nth(i)) ? now : 0;
      named(i);
      right(i);
    }
    s_salt = now;
    // And it goes on working.
    for (int i = 0; i < 24; i++) put(i, false);
    settle();
    CHECK(right(23), "nothing can be stored after a cut at write %d", cut);
    store_close();
  }
  printf("  power cut at each of %d writes\n", cut);
  CHECK(cut > 80, "only %d writes", cut);
}

static void trouble(void) {
  // Flash that takes no more.
  begin();
  for (int i = 0; i < 60; i++) put(i, false);
  settle();
  g_flash.most = g_flash.live + 300;
  for (int i = 100; i < 160; i++) {
    put(i, false);
    store_settle();
  }
  put(200, true);
  SAME(store_room(), 0);
  for (int i = 0; i < 160; i++) right(i);
  g_flash.most = 1 << 20;
  put(300, false);
  settle();
  restart();
  CHECK(right(300), "did not recover from a full flash");

  // A directory of rubbish, and one that lies.
  for (int spoiled = 0; spoiled < 256; spoiled++) {
    for (int r = 0; r < 3; r++) flash_spoil(100 + r, spoiled);
    if (spoiled % 16) continue;
    restart();
    for (int i = 0; i < 160; i++) right(i);
    for (int i = 400; i < 420; i++) put(i, i & 1);
    settle();
    CHECK(right(419), "nothing can be stored in a spoiled store");
  }
  store_close();

  // Little memory, then none.
  begin();
  for (int i = 0; i < 40; i++) put(i, false);
  settle();
  g_free = 1500;
  for (int i = 0; i < 40; i++) right(i);
  g_free = 0;
  int length;
  for (int i = 0; i < 40; i++) store_get(nth(i), &length);
  g_free = 1 << 20;
  restart();
  g_free = 0;
  put(50, false);
  store_keep(NULL, 0);
  g_free = 1 << 20;
  restart();
  for (int i = 0; i < 40; i++) CHECK(right(i), "lost tile %d for want of memory", i);
  CHECK(right(50), "lost a new tile for want of memory");
  store_close();
  g_free = 1000;
  store_open(SLOTS, MEMORY);
  CHECK(!store_has(nth(0)) && !store_room(), "no directory, and yet tiles");
  put(0, false);
  put(0, true);
  store_settle();
  store_close();
  g_free = 1 << 30;
}

// What a screen costs that is drawn from flash: nine tiles, and their names at each redraw.
static void costs(void) {
  begin();
  for (int i = 0; i < 320; i++) put(i, false);
  restart();
  g_flash.reads = g_flash.walked = 0;
  int length;
  for (int i = 100; i < 109; i++) store_get(nth(i), &length);
  printf("  nine tiles: %d reads, %ld records passed\n", g_flash.reads, g_flash.walked);
  CHECK(g_flash.reads < 45, "%d reads for nine tiles", g_flash.reads);
  g_flash.reads = 0;
  for (int redraw = 0; redraw < 5; redraw++) {
    for (int i = 100; i < 109; i++) store_labels(nth(i), &length);
  }
  SAME(g_flash.reads, 0);
  restart();
  g_flash.reads = 0;
  for (int i = 100; i < 109; i++) store_labels(nth(i), &length);
  CHECK(g_flash.reads <= 27, "%d reads for the names alone", g_flash.reads);
  g_flash.reads = g_flash.writes = g_flash.walked = 0;
  for (int i = 1000; i < 1016; i++) put(i, true);
  settle();
  printf("  sixteen tiles kept: %d writes, %ld records passed\n", g_flash.writes, g_flash.walked);
  store_close();
}

int main(void) {
  printf("tiles in store\n");
  holds();
  lets_go_in_order();
  keeps();
  crowded();
  fits();
  new_edition();
  two_editions();
  renewed();
  power_cuts();
  trouble();
  costs();
  return DONE();
}
