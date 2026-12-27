#include "ink.h"
#include "scratch.h"
#pragma GCC optimize("O2")

typedef struct {
  uint16_t code, bits;  // bits: from the end of the table
  uint8_t width, height;
  int8_t left, top;     // of the first row, up from the line
  uint8_t advance, unused;
} Glyph;

struct Glyphs {
  uint8_t count, capital, above, below;
  Glyph list[];
};

#define WORDS 9  // one more than a full row needs
#define ROWS 80
#define BEFORE 8

Glyphs *glyphs_load(uint32_t resource) {
  ResHandle handle = resource_get_handle(resource);
  size_t size = resource_size(handle);
  Glyphs *g = malloc(size);
  if (g) resource_load(handle, (uint8_t *)g, size);
  return g;
}

int glyphs_height(const Glyphs *g) { return g->capital; }

// The next character, moving past it.
static uint32_t next(const char **text) {
  const uint8_t *s = (const uint8_t *)*text;
  uint32_t c = *s++;
  int more = c >= 0xf0 ? 3 : c >= 0xe0 ? 2 : c >= 0xc0 ? 1 : 0;
  if (more) c &= 0x3f >> more;
  for (; more && (*s & 0xc0) == 0x80; more--) c = c << 6 | (*s++ & 0x3f);
  *text = (const char *)s;
  return c;
}

static const Glyph *find(const Glyphs *g, uint32_t code) {
  int low = 0, high = g->count - 1;
  while (low <= high) {
    int at = (low + high) / 2;
    if (g->list[at].code == code) return &g->list[at];
    if (g->list[at].code < code) low = at + 1;
    else high = at - 1;
  }
  return NULL;
}

int glyphs_width(const Glyphs *g, const char *text) {
  int width = 0;
  while (*text) {
    const Glyph *glyph = find(g, next(&text));
    if (glyph) width += glyph->advance;
  }
  return width;
}

static void spread(uint32_t *to, const uint32_t *from, int reach) {
  for (int w = 0; w < WORDS; w++) {
    uint32_t v = from[w], before = w ? from[w - 1] : 0, after = w < WORDS - 1 ? from[w + 1] : 0;
    uint32_t all = v;
    for (int s = 1; s <= reach; s++) all |= v << s | before >> (32 - s) | v >> s | after << (32 - s);
    to[w] |= all;
  }
}

void ink_text(const Ink *ink, const Glyphs *g, const char *text, int x, int y, GColor colour, int reach, GColor halo) {
  uint32_t (*rows)[WORDS] = (uint32_t (*)[WORDS])g_scratch;
  _Static_assert(sizeof g_scratch >= ROWS * WORDS * 4, "room for a line of text");
  int above = g->above, height = above + g->below;
  if (height > ROWS || y - above - reach >= ink->bottom || y + g->below + reach <= ink->top) return;
  memset(rows, 0, height * sizeof rows[0]);
  const uint8_t *bits = (const uint8_t *)&g->list[g->count];
  // The picture starts a little before x, for a symbol lies on both sides of it, and on a pixel of the screen.
  int shift = reach + BEFORE, base = x - shift;
  if (base < 0) {
    shift += base;
    base = 0;
  }
  for (int pen = shift; *text;) {
    const Glyph *glyph = find(g, next(&text));
    if (!glyph) continue;
    int at = pen + glyph->left, stride = (glyph->width + 7) / 8;
    pen += glyph->advance;
    if (at < 0 || at + glyph->width > (WORDS - 1) * 32) continue;
    const uint8_t *from = bits + glyph->bits;
    for (int r = 0; r < glyph->height; r++, from += stride) {
      uint32_t *row = rows[above - glyph->top + r];
      for (int b = 0; b < stride; b++) {
        int to = at + b * 8, word = to >> 5, bit = to & 31;
        row[word] |= (uint32_t)from[b] << bit;
        if (bit > 24) row[word + 1] |= from[b] >> (32 - bit);
      }
    }
  }
  for (int r = -reach; r < height + reach; r++) {
    int line = y - above + r;
    if (line < ink->top || line >= ink->bottom) continue;
    uint32_t round[WORDS] = { 0 };
    for (int d = -reach; d <= reach; d++) {
      if (r + d < 0 || r + d >= height) continue;
      int across = reach > 1 && abs(d) == reach ? reach - 1 : reach;
      spread(round, rows[r + d], across);
    }
    uint8_t *to = ink->pixels + line * SCREEN + base;
    for (int w = 0; w < WORDS; w++) {
      uint32_t all = round[w], solid = r >= 0 && r < height ? rows[r][w] : 0;
      for (int b = w * 32; all; b++, all >>= 1, solid >>= 1) {
        if ((all & 1) && base + b < SCREEN) to[b] = solid & 1 ? colour.argb : halo.argb;
      }
    }
  }
}
