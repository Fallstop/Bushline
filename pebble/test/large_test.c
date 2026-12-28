#define RESOURCE_ID_STACKED 1
#define RESOURCE_ID_TALL 2
#include "../watchface/src/c/figures.c"
#include "../watchface/src/c/large.c"
#include "../watchface/src/c/relief.c"
#include "../watchface/src/c/marks.c"
#include "ground.h"
#include <math.h>

// golden/stacked.bin and tall.bin are what tools/build.mjs makes. After a change that is meant:
//   cp ../watchface/resources/{stacked,tall}.bin golden

static const Large STYLES[] = { { true, false }, { false, false }, { true, true }, { false, true } };

// --- The figures

typedef struct {
  uint8_t zones[SCREEN][SCREEN];
  bool ring[SCREEN][SCREEN];  // round the colon
  int count, taken;           // pixels, and those that hold no FAR
  int left, right, top, bottom;  // of the figures themselves
  int off;                    // pixels of a figure that cannot be seen
} Seen;

static void see(void *context, int x, int y, int count, Zone zone, int hole) {
  Seen *s = context;
  CHECK(x >= 0 && x + count <= SCREEN && y >= 0 && y < SCREEN, "run off the frame buffer");
  CHECK(hole >= -1 && hole <= 1, "hole %d", hole);
  for (int end = x + count; x < end; x++) {
    int from = 0, to = 0;
    bool on = y >= 0 && y < SCREEN;
    if (on) ink_span(y, &from, &to);
    on = on && x >= from && x < to;
    if (on && zone > s->zones[y][x]) s->zones[y][x] = zone;
    if (on && zone < ZONE_FIGURE && hole < 0) s->ring[y][x] = true;
    s->taken++;
    if (zone < ZONE_FIGURE) continue;
    s->count++;
    s->off += !on;
    if (x < s->left) s->left = x;
    if (x > s->right) s->right = x;
    if (y < s->top) s->top = y;
    if (y > s->bottom) s->bottom = y;
  }
}

static Seen seen(const Large *large, const char *clock) {
  static Seen s;
  s = (Seen) { .left = SCREEN, .top = SCREEN };
  figures(large, clock, see, NULL, &s);
  return s;
}

// Every time of the day is whole on the screen, and in its middle.
static void times(void) {
  for (int style = 0; style < 2; style++) {
    for (int m = 0; m < 1440; m++) {
      char clock[8];
      snprintf(clock, sizeof clock, "%02d:%02d", m / 60, m % 60);
      for (const char *text = clock; text; text = clock[0] == '0' && text == clock ? clock + 1 : NULL) {
        Seen s = seen(&STYLES[style], text);
        CHECK(!s.off, "%s: %d pixels are off the screen", text, s.off);
        CHECK(s.count > 5000, "%s: only %d pixels", text, s.count);
        CHECK(abs(s.left + s.right - 259) <= 14 && abs(s.top + s.bottom - 259) <= 3, "%s lies from %d, %d to %d, %d", text, s.left, s.top, s.right, s.bottom);
      }
    }
  }
}

// --- The ground

static uint8_t s_body[MOST + 1];
static int s_size;
enum { LINE = 16, HEAVY = 32 };
static Marks s_marks[SCREEN];

static MapView relief_view(int dx, int dy) {
  Relief *r = (Relief *)s_body;
  return (MapView) { .level = r->level, .x = r->x + dx, .y = r->y + dy, .top = 0, .bottom = SCREEN };
}

static void lines(int dx, int dy) {
  MapView view = relief_view(dx, dy);
  memset(s_marks, 0, sizeof s_marks);
  relief_lines(s_marks, &view);
}

static int s_posts[POSTS][POSTS];

// The long way round, from the file's description.
static void unpack(void) {
  const uint8_t *at = ((Relief *)s_body)->posts;
  for (int j = 0; j < POSTS; j++) {
    for (int i = 0; i < POSTS; i++) {
      int value = 0, shift = 0;
      do value |= (*at & 127) << shift, shift += 7; while (*at++ & 128);
      int a = i ? s_posts[j][i - 1] : 0, b = j ? s_posts[j - 1][i] : 0, guess = a + b;
      if (i && j) {
        int c = s_posts[j - 1][i - 1], sum = a + b - c, least = a < b ? a : b, most = a < b ? b : a;
        guess = sum < least ? least : sum > most ? most : sum;
      }
      s_posts[j][i] = guess + (value & 1 ? -(value + 1) / 2 : value / 2);
    }
  }
  SAME(at - s_body, s_size);
}

// Sends s_posts, as the phone would.
static void pack(void) {
  uint8_t *at = ((Relief *)s_body)->posts;
  for (int j = 0; j < POSTS; j++) {
    for (int i = 0; i < POSTS; i++) {
      int a = i ? s_posts[j][i - 1] : 0, b = j ? s_posts[j - 1][i] : 0, guess = a + b;
      if (i && j) {
        int c = s_posts[j - 1][i - 1], least = a < b ? a : b, most = a < b ? b : a;
        guess = c >= most ? least : c <= least ? most : guess - c;
      }
      int off = s_posts[j][i] - guess;
      uint32_t v = off < 0 ? -off * 2 - 1 : off * 2;
      for (; v > 127; v >>= 7) *at++ = v | 128;
      *at++ = v;
    }
  }
  s_size = at - s_body;
}

static int band(int x, int y) {
  double u = (x + 148) / 4.0, v = (y + 148) / 4.0;
  int i = floor(u), j = floor(v);
  double p = u - i, q = v - j;
  double top = s_posts[j][i] * (1 - p) + s_posts[j][i + 1] * p, low = s_posts[j + 1][i] * (1 - p) + s_posts[j + 1][i + 1] * p;
  return floor((top * (1 - q) + low * q) / 64);
}

// Whether contours at a pixel are under 3 pixels apart, going by the posts round it.
static bool steep(int x, int y) {
  int i = (x + 148) / 4, j = (y + 148) / 4, a = s_posts[j][i], b = s_posts[j][i + 1], c = s_posts[j + 1][i], d = s_posts[j + 1][i + 1];
  return abs(a - b) > 85 || abs(a - c) > 85 || abs(b - d) > 85 || abs(c - d) > 85;
}

// `cliffs`: whether some of it is too steep for all contours.
static void ground_shape(bool cliffs) {
  flash_erase();
  relief_take(s_body, s_size);
  MapView at = relief_view(18, -18), past = relief_view(19, 0), other = relief_view(0, 0);
  CHECK(relief_has(&at, 12), "it lacks a view 18 pixels off");
  CHECK(!relief_has(&past, 12) && !relief_has(&at, 16), "it has what it lacks");
  other.level++;
  CHECK(!relief_has(&other, 12), "it has another level");
  unpack();
  static const int8_t MOVES[][2] = { { 0, 0 }, { 18, 18 }, { -18, -18 }, { 5, -7 } };
  for (int m = 0; m < 4; m++) {
    int dx = MOVES[m][0], dy = MOVES[m][1], bad = 0, on = 0, left_out = 0;
    lines(dx, dy);
    CHECK(cliffs ? s_kept < 0 : s_kept > 0, "expected %s", cliffs ? "posts" : "packed contours");
    for (int y = 0; y < SCREEN; y++) {
      for (int x = 0; x < SCREEN; x++) {
        int u = x - MIDDLE + dx, v = y - MIDDLE + dy;
        int here = band(u, v), left = x ? band(u - 1, v) : here, up = y ? band(u, v - 1) : here;
        int want = here / 5 != left / 5 || here / 5 != up / 5 ? LINE | HEAVY : here != left || here != up ? LINE : 0;
        if (want == LINE && steep(x - MIDDLE + dx, y - MIDDLE + dy)) want = 0, left_out++;
        uint32_t bit = 1u << (x & 31);
        int got = (s_marks[y].line[x >> 5] & bit ? LINE : 0) | (s_marks[y].heavy[x >> 5] & bit ? HEAVY : 0);
        bad += got != want;
        on += want != 0;
      }
    }
    CHECK(!bad, "%d pixels are wrong, moved by %d, %d", bad, dx, dy);
    CHECK(on > 2000 && (left_out > 500) == cliffs, "%d pixels of lines, %d left out", on, left_out);
  }
}

// Whatever comes or stays in flash, nothing is read or written out of place.
static void damage(void) {
  static uint8_t body[MOST + 1];
  srand(3);
  for (int i = 0; i < 300; i++) {
    int size = i % 3 ? s_size : rand() % (s_size + 1);
    memcpy(body, s_body, s_size);
    for (int k = rand() % 40; k; k--) body[sizeof(Relief) + rand() % (s_size - sizeof(Relief))] = rand();
    flash_erase();
    relief_take(body, size);
    MapView view = relief_view(rand() % 37 - 18, rand() % 37 - 18);
    if (!relief_has(&view, 12)) continue;
    relief_lines(s_marks, &view);
  }
  memset(body, 255, sizeof body);
  flash_erase();
  relief_take(body, MOST + 1);
  CHECK(!s_relief, "it took too much");
  relief_open();
  CHECK(!s_relief, "it kept too much");
}

// After power that goes at any moment there is the whole of it, or nothing.
static void power(void) {
  static uint8_t other[MOST];
  long free = g_free;
  memcpy(other, s_body, s_size);
  ((Relief *)other)->apart = 16;
  other[s_size - 1] ^= 1;
  volatile int kept = 0, lost = 0;
  for (volatile int writes = 0; writes < 30; writes++) {
    flash_erase();
    relief_take(s_body, s_size);
    g_flash.writes_left = writes;
    if (!setjmp(g_flash.cut)) relief_take(other, s_size - 1);
    g_flash.writes_left = -1;
    relief_close();
    relief_open();
    MapView view = relief_view(0, 0);
    if (relief_has(&view, 12)) CHECK(!writes && s_length == s_size && !memcmp(s_relief, s_body, s_size), "%d writes: the first is not whole", writes);
    else if (relief_has(&view, 16)) {
      kept++;
      CHECK(s_length == s_size - 1 && !memcmp(s_relief, other, s_length), "%d writes: the other is not whole", writes);
    } else {
      lost++;
    }
  }
  CHECK(kept && lost, "kept %d times, lost %d", kept, lost);
  relief_close();
  SAME(g_free, free);

  // No room in flash: it is there until the face closes.
  flash_erase();
  g_flash.most = 2000;
  relief_take(s_body, s_size);
  MapView view = relief_view(0, 0);
  CHECK(relief_has(&view, 12), "it is not there");
  relief_close();
  relief_open();
  CHECK(!relief_has(&view, 12), "it is there in part");
  relief_close();
  // Nor in memory.
  g_free = 1000;
  relief_take(s_body, s_size);
  CHECK(!relief_has(&view, 12), "there was no room for it");
  g_free = free;
}

// --- The faces

static bool dark(uint8_t c) { return c == GColorBlack.argb || c == GColorBulgarianRose.argb || c == GColorDarkGray.argb; }

static void on_topo(const MapView *view, const Large *large, const char *clock) {
  static uint8_t bare[SCREEN * SCREEN];
  Ink ink = ink_begin(NULL, 0, SCREEN);
  Theme theme;
  topo_theme(theme);
  map_draw(&ink, view, theme);
  memcpy(bare, ink.pixels, sizeof bare);
  large_draw(&ink, view, large, clock, NULL);
  Seen s = seen(large, clock);
  int figure = 0, changed = 0, touching = 0;
  for (int y = 0; y < SCREEN; y++) {
    int from, to;
    ink_span(y, &from, &to);
    for (int x = from; x < to; x++) {
      uint8_t got = ink.pixels[y * SCREEN + x], was = bare[y * SCREEN + x], zone = s.zones[y][x];
      if (zone >= ZONE_FIGURE) figure += got != GColorBlack.argb;
      else if (zone == ZONE_RIM || zone == ZONE_CLEAR_RIM) touching += dark(got), changed += got != was && !dark(was);
      else changed += got != was;
    }
  }
  CHECK(!figure, "%s: %d pixels of figures are not black", clock, figure);
  CHECK(!changed, "%s: %d pixels of the map are not its own", clock, changed);
  CHECK(!touching, "%s: %d dark pixels touch a figure", clock, touching);
}

static int s_ends, s_across;  // lines that come to a figure, and those that go on in it
static int s_sea;             // blue pixels

// Whether there is water within two pixels.
static bool at_water(const uint8_t *p) {
  for (int k = 0; k < 25; k++) {
    if (p[(k / 5 - 2) * SCREEN + k % 5 - 2] == GColorPictonBlue.argb) return true;
  }
  return false;
}

static void on_contours(const MapView *view, const Large *large, const char *clock, bool shaped) {
  Ink ink = ink_begin(NULL, 0, SCREEN);
  long free = g_free;
  large_draw(&ink, view, large, clock, NULL);
  SAME(g_free, free);
  Seen s = seen(large, clock);
  int odd = 0, blue = 0, white = 0, dotted = 0, inside = 0, sea = 0, bare = 0, lines = 0;
  for (int y = 1; y < SCREEN - 1; y++) {
    int from, to, under, under_end;
    ink_span(y, &from, &to);
    ink_span(y + 1, &under, &under_end);
    for (int x = from + 1; x < to - 1; x++) {
      const uint8_t *p = &ink.pixels[y * SCREEN + x];
      int zone = s.zones[y][x];
      bool figure = zone >= ZONE_FIGURE, line = *p == (figure ? GColorWhite.argb : GColorBlack.argb);
      odd += *p != GColorBlack.argb && *p != GColorWhite.argb && *p != GColorPictonBlue.argb;
      blue += figure && *p == GColorPictonBlue.argb;
      // Only a shore comes near the colon.
      dotted += line && (zone == ZONE_DOT || zone == ZONE_CLEAR || zone == ZONE_CLEAR_RIM) && !(s.ring[y][x] && at_water(p));
      white += figure && line;
      lines += !figure && line;
      sea += !figure && *p == GColorPictonBlue.argb;
      bare += !figure && s.zones[y][x + 1] < ZONE_FIGURE && (*p ^ p[1]) == (GColorWhite.argb ^ GColorPictonBlue.argb);
      bare += !figure && x >= under && x < under_end && s.zones[y + 1][x] < ZONE_FIGURE && (*p ^ p[SCREEN]) == (GColorWhite.argb ^ GColorPictonBlue.argb);
      inside += figure;
      if (zone != ZONE_RIM || !line) continue;
      s_ends += shaped;
      for (int k = 0; k < 25; k++) {
        int v = y + k / 5 - 2, u = x + k % 5 - 2;
        if (v < 0 || v >= SCREEN || u < 0 || u >= SCREEN) continue;
        if (s.zones[v][u] >= ZONE_FIGURE && ink.pixels[v * SCREEN + u] == GColorWhite.argb) {
          s_across += shaped;
          break;
        }
      }
    }
  }
  CHECK(!odd, "%s: %d pixels of other colours", clock, odd);
  CHECK(!blue, "%s: %d blue pixels in figures", clock, blue);
  CHECK(!dotted, "%s: %d pixels of lines in holes or the colon", clock, dotted);
  CHECK(!bare, "%s: water and land meet with no line at %d pixels", clock, bare);
  CHECK(lines > 100, "%s: only %d pixels of lines", clock, lines);
  s_sea += sea;
  if (shaped) CHECK(white > inside / 80 && white < inside / 4, "%s: %d of %d pixels in figures are lines", clock, white, inside);
}

static void faces(const char *map, bool sea) {
  static const char *const CLOCKS[] = { "10:08", "07:35", "7:35", "23:59", "18:46", "00:00", "4:44" };
  flash_erase();
  ground_load(map);
  relief_take(s_body, s_size);
  store_open(320, 6000);
  s_ends = s_across = s_sea = 0;
  CHECK(map_open(0, MAP_BLOCKS), "no room for the picture");
  MapView view = relief_view(0, 0);
  for (int shaped = 1; shaped >= 0; shaped--) {
    TileKey keys[MAP_TILES];
    ground_bring(&view);
    SAME(map_missing(&view, keys), 0);
    while (map_fill(&view, MAP_TILES, true) == MAP_MORE) {}
    for (unsigned c = 0; c < ARRAY_LENGTH(CLOCKS); c++) {
      for (int style = 0; style < 4; style++) {
        const Large *large = &STYLES[style];
        if (large->white) ((Relief *)s_relief)->apart = large_apart(large);
        if (large->white) on_contours(&view, large, CLOCKS[c], shaped);
        else on_topo(&view, large, CLOCKS[c]);
      }
    }
    // Far from there it draws the map's own contours.
    view = ground_view(1);
  }
  CHECK(sea ? s_sea > 1000 : !s_sea, "%s: %d blue pixels", map, s_sea);
  // Not those that come to one at a slant and would run along its edge.
  CHECK(s_ends > 200 && s_across * 100 > s_ends * 75, "%d of %d lines go on in the figures", s_across, s_ends);
  map_close();
  store_close();
  relief_close();
}

int main(void) {
  g_resources[RESOURCE_ID_STACKED] = "golden/stacked.bin";
  g_resources[RESOURCE_ID_TALL] = "golden/tall.bin";
  flash_erase();
  FILE *f = fopen("golden/relief.bin", "rb");
  if (!f || (s_size = fread(s_body, 1, sizeof s_body, f)) < 5000) return 1;
  fclose(f);
  times();
  ground_shape(false);
  damage();
  power();
  faces("golden/city.bin", true);
  faces("golden/block.bin", false);

  // A cone on a plain that rises gently.
  for (int j = 0; j < POSTS; j++) {
    for (int i = 0; i < POSTS; i++) {
      int high = 5000 - 200 * sqrt((i - 30) * (i - 30) + (j - 40) * (j - 40));
      s_posts[j][i] = 400 + 9 * i + 7 * j + (high > 0 ? high : 0);
    }
  }
  pack();
  ground_shape(true);
  relief_close();
  return DONE();
}
