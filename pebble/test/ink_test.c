#include "../common/c/ink.h"
#include "check.h"

// Text and fills are drawn four pixels at a time. Here each pixel is held against what it should be by itself.

static uint32_t s_seed = 7;
static int some(int below) { return (s_seed = s_seed * 1103515245 + 12345) / 65536 % below; }

#define GLYPHS 6
#define ABOVE 30
#define BELOW 8

typedef struct {
  uint16_t code, bits;
  uint8_t width, height;
  int8_t left, top;
  uint8_t advance, unused;
} Glyph;

static struct {
  uint8_t count, capital, above, below;
  Glyph list[GLYPHS];
  uint8_t bits[GLYPHS * 38 * 5];
} s_font;

// The letters are noise, of all sizes.
static Glyphs *make_font(void) {
  s_font.count = GLYPHS;
  s_font.capital = 20;
  s_font.above = ABOVE;
  s_font.below = BELOW;
  int at = 0;
  for (int i = 0; i < GLYPHS; i++) {
    Glyph g = { .code = 'a' + i, .bits = at, .width = 1 + some(40), .height = 1 + some(38), .left = some(5) - 2 };
    g.top = ABOVE - some(ABOVE + BELOW - g.height + 1);
    g.advance = g.width + some(4);
    for (int r = 0; r < g.height; r++) {
      for (int c = 0; c < g.width; c++) {
        if (!some(3)) s_font.bits[at + r * ((g.width + 7) / 8) + c / 8] |= 1 << c % 8;
      }
    }
    at += g.height * ((g.width + 7) / 8);
    s_font.list[i] = g;
  }
  static char name[] = "/tmp/bushline-font-XXXXXX";
  FILE *f = fdopen(mkstemp(name), "wb");
  fwrite(&s_font, 1, sizeof s_font, f);
  fclose(f);
  g_resources[1] = name;
  Glyphs *font = glyphs_load(1);
  remove(name);
  return font;
}

// The letters by themselves, on a page with room round the screen.
#define ROOM 420
static bool s_solid[SCREEN + 2 * ROOM][SCREEN + 2 * ROOM];

static void set(const char *text, int x, int y, bool on) {
  for (; *text; text++) {
    const Glyph *g = &s_font.list[*text - 'a'];
    for (int r = 0; r < g->height; r++) {
      for (int c = 0; c < g->width; c++) {
        if (s_font.bits[g->bits + r * ((g->width + 7) / 8) + c / 8] >> c % 8 & 1) s_solid[ROOM + y - g->top + r][ROOM + x + g->left + c] = on;
      }
    }
    x += g->advance;
  }
}

static bool halo(int x, int y, int reach) {
  for (int dy = -reach; dy <= reach; dy++) {
    int across = reach > 1 && abs(dy) == reach ? reach - 1 : reach;
    for (int dx = -across; dx <= across; dx++) {
      if (s_solid[ROOM + y + dy][ROOM + x + dx]) return true;
    }
  }
  return false;
}

static void text(const Glyphs *font) {
  static uint8_t before[SCREEN * SCREEN];
  for (int i = 0; i < 400; i++) {
    char word[4] = "";
    for (int k = some(3); k >= 0; k--) word[k] = 'a' + some(GLYPHS);
    // A letter that starts left of the screen is left out, and so none does here.
    int x = 2 + some(SCREEN + 20), y = some(SCREEN + 60), reach = some(4);
    Ink ink = ink_begin(NULL, some(2) * some(200), SCREEN - some(2) * some(50));
    for (int p = 0; p < SCREEN * SCREEN; p++) g_screen[p] = before[p] = 0xc0 | some(60);
    set(word, x, y, true);
    ink_text(&ink, font, word, x, y, GColorBlack, reach, GColorWhite);
    int bad = 0;
    for (int v = 0; v < SCREEN; v++) {
      bool on = v >= ink.top && v < ink.bottom;
      for (int u = 0; u < SCREEN; u++) {
        uint8_t want = before[v * SCREEN + u];
        if (on && s_solid[ROOM + v][ROOM + u]) want = GColorBlack.argb;
        else if (on && halo(u, v, reach)) want = GColorWhite.argb;
        bad += g_screen[v * SCREEN + u] != want;
      }
    }
    CHECK(!bad, "%s at %d, %d with a halo of %d: %d pixels are wrong", word, x, y, reach, bad);
    set(word, x, y, false);
  }
}

static void fills(void) {
  for (int from = 0; from < 8; from++) {
    for (int count = 0; count < 70; count++) {
      uint8_t row[96] = { 0 };
      ink_fill(row + from, count, GColorWhite);
      for (int i = 0; i < 96; i++) SAME(row[i], i >= from && i < from + count ? 0xff : 0);
    }
  }
}

int main(void) {
  Glyphs *font = make_font();
  fills();
  text(font);
  free(font);
  return DONE();
}
