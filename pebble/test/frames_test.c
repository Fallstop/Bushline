#define RESOURCE_ID_STACKED 1
#define RESOURCE_ID_TALL 2
#include "../watchface/src/c/figures.c"
#include "../watchface/src/c/large.c"
#include "../watchface/src/c/relief.c"
#include "../watchface/src/c/marks.c"
#include "ground.h"

// What the large looks draw, pixel by pixel, is as it was: work on their speed must not show.
// After a change of looks that is meant: GOLDEN=1 ./run.sh frames

static const Large LOOKS[] = { { true, false }, { false, false }, { true, true }, { false, true } };
static const char *const CLOCKS[] = {
  "00:00", "01:17", "02:22", "03:45", "04:09", "05:58", "06:36", "07:20", "08:31", "09:44", "10:08", "11:11",
  "12:34", "13:57", "14:40", "15:03", "16:26", "17:49", "18:52", "19:15", "20:38", "21:01", "22:27", "23:59",
  "7:35", "7:36", "7:37", "7:40", "8:00", "8:01", "12:59", "1:00",
};
#define PLACES 6

static uint8_t s_body[8192];
static int s_size;

// The map alone, of a city and of hills; then with the relief, drawn from its middle and from its corners.
static MapView scene(int i) {
  static const int8_t OFF[PLACES][2] = { { 0, 0 }, { 0, 0 }, { 0, 0 }, { 18, -18 }, { -18, 7 }, { -5, 18 } };
  MapView view = ground_view(i & 1 ? 1 : 2);
  view.x += OFF[i][0] + i * 700;
  view.y += OFF[i][1] + i * 300;
  if (i < 2) return view;
  int32_t x = view.x - OFF[i][0], y = view.y - OFF[i][1];
  s_body[0] = view.level;
  memcpy(s_body + 1, &x, 4);
  memcpy(s_body + 5, &y, 4);
  return view;
}

static uint32_t hash(void) {
  uint32_t h = 2166136261u;
  for (int y = 0; y < SCREEN; y++) {
    int from, to;
    ink_span(y, &from, &to);
    for (int x = from; x < to; x++) h = (h ^ g_screen[y * SCREEN + x]) * 16777619u;
  }
  return h;
}

int main(void) {
  g_resources[RESOURCE_ID_STACKED] = "golden/stacked.bin";
  g_resources[RESOURCE_ID_TALL] = "golden/tall.bin";
  flash_erase();
  store_open(320, 6000);
  FILE *f = fopen("golden/relief.bin", "rb");
  if (!f || (s_size = fread(s_body, 1, sizeof s_body, f)) < 5000) return 1;
  fclose(f);
  bool make = getenv("GOLDEN");
  FILE *golden = fopen("golden/frames.txt", make ? "w" : "r");
  if (!golden) return 1;
  CHECK(map_open(0, MAP_BLOCKS), "no room for the picture");
  for (int p = 0; p < PLACES; p++) {
    TileKey keys[MAP_TILES];
    MapView view = scene(p);
    ground_load(p & 1 ? "golden/block.bin" : "golden/city.bin");
    ground_bring(&view);
    SAME(map_missing(&view, keys), 0);
    while (map_fill(&view, MAP_TILES, true) == MAP_MORE) {}
    for (int l = 0; l < (int)ARRAY_LENGTH(LOOKS); l++) {
      s_body[9] = large_apart(&LOOKS[l]);
      if (p > 1 && LOOKS[l].white) relief_take(s_body, s_size);
      for (int c = 0; c < (int)ARRAY_LENGTH(CLOCKS); c++) {
        Ink ink = ink_begin(NULL, 0, SCREEN);
        large_draw(&ink, &view, &LOOKS[l], CLOCKS[c], NULL);
        ink_end(NULL, &ink);
        unsigned want = 0, got = hash();
        if (make) fprintf(golden, "%08x\n", got);
        else CHECK(fscanf(golden, "%x", &want) == 1 && got == want, "place %d, look %d, %s is drawn differently", p, l, CLOCKS[c]);
        static uint8_t full[SCREEN * SCREEN];
        memcpy(full, g_screen, sizeof full);
        char same_hour[8];
        strcpy(same_hour, CLOCKS[c]);
        strcpy(strchr(same_hour, ':') + 1, strcmp(strchr(same_hour, ':'), ":11") ? "11" : "58");
        const char *from[] = { same_hour, "7:35", "20:49" };
        for (unsigned i = 0; i < ARRAY_LENGTH(from); i++) {
          ink = ink_begin(NULL, 0, SCREEN);
          large_draw(&ink, &view, &LOOKS[l], from[i], CLOCKS[c]);
          large_draw(&ink, &view, &LOOKS[l], CLOCKS[c], from[i]);
          ink_end(NULL, &ink);
          for (int y = 0; y < SCREEN; y++) {
            int left, right;
            ink_span(y, &left, &right);
            int at = y * SCREEN + left;
            CHECK(!memcmp(g_screen + at, full + at, right - left), "place %d, look %d, %s to %s differs on row %d", p, l, from[i], CLOCKS[c], y);
          }
        }
      }
    }
  }
  fclose(golden);
  relief_close();
  map_close();
  store_close();
  return DONE();
}
