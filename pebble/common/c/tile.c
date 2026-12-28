#include "tile.h"
#include "scratch.h"
#include <string.h>

// The twin of toporender/crates/topo-watch/src/codec.rs, which explains the
// format. This one is written for speed: a screen is nine tiles or more.
#pragma GCC optimize("O2")

#define SPELL (384 * 4)
#define PAD 2

uint32_t g_scratch[SCRATCH_WORDS];
_Static_assert(sizeof g_scratch == TILE_CONTEXTS * 2, "room for the model, and priors that end with it");

typedef struct {
  uint32_t range, code;
  const uint8_t *at, *end;
} Decoder;

static inline __attribute__((always_inline)) int bit(Decoder *d, uint16_t *p) {
  uint32_t v = *p, chance = v >> 4;
  // Never 0: v starts at 128 or more, and from 31 it falls no further.
  uint32_t split = (d->range >> 12) * chance;
  int hit = d->code < split;
  if (hit) {
    d->range = split;
    *p = v + ((65535 - v) >> 5);
  } else {
    d->code -= split;
    d->range -= split;
    *p = v - (v >> 5);
  }
  while (d->range < 1u << 24) {
    d->range <<= 8;
    d->code = d->code << 8 | (d->at < d->end ? *d->at++ : 0);
  }
  return hit;
}

void tile_decode(const uint8_t *priors, const uint8_t *data, int length, TileRow row, void *context) {
  static uint8_t rows[3][TILE_SIZE + 2 * PAD];
  uint16_t *model = (uint16_t *)g_scratch;
  // Upwards: where the two overlap, each is read before it is written over.
  for (int i = 0; i < TILE_CONTEXTS; i++) model[i] = priors[i] << 8 | 128;
  memset(rows, CLASS_PAPER, sizeof rows);
  uint8_t *line = rows[0] + PAD, *up = rows[1] + PAD, *up2 = rows[2] + PAD;
  Decoder d = { .range = 0xffffffff, .at = data, .end = data + length };
  for (int i = 0; i < 4; i++) d.code = d.code << 8 | (d.at < d.end ? *d.at++ : 0);

  for (int y = 0; y < TILE_SIZE; y++) {
    line[-1] = line[-2] = up[-1] = up[0];
    up[TILE_SIZE] = up[TILE_SIZE - 1];
    int w = line[-1], ww = w, n = up[0], nw = n;
    for (int x = 0; x < TILE_SIZE; x++) {
      int ne = up[x + 1], nn = up2[x], v;
      if (n == w && nw == w && ne == w && ww == w && nn == w) {
        // Flat ground, most of any map: one guess, always in context 0.
        do {
          if (!bit(&d, model)) goto spell;
          line[x] = w;
          if (++x == TILE_SIZE) goto row_done;
          ne = up[x + 1];
          nn = up2[x];
        } while (ne == w && nn == w);
      }
      int shape = (n != w) + 2 * (nw == w ? 0 : nw == n ? 1 : 2) + 6 * (ne == w ? 0 : ne == n ? 1 : ne == nw ? 2 : 3)
          + 24 * (ww == w ? 0 : ww == n ? 1 : ww == nw ? 2 : 3) + 96 * (nn == w ? 0 : nn == n ? 1 : nn == ne ? 2 : 3);
      uint16_t *p = model + shape * 4;
      uint16_t *last = p + 3;
      uint32_t tried = 0;
#define GUESS(g)                                 \
      if (!(tried & 1u << (g))) {                \
        if (bit(&d, p)) { v = (g); goto found; } \
        if (p < last) p++;                       \
        tried |= 1u << (g);                      \
      }
      GUESS(w) GUESS(n) GUESS(ne) GUESS(nw) GUESS(ww) GUESS(nn)
#undef GUESS
    spell:
      v = 1;
      for (int k = 0; k < 4; k++) v = v * 2 + bit(&d, model + SPELL + w * 16 + v);
      v &= 15;
    found:
      line[x] = v;
      ww = w;
      w = v;
      nw = n;
      n = ne;
      continue;
    }
  row_done:
    if (!row(context, y, line)) return;
    uint8_t *spare = up2;
    up2 = up;
    up = line;
    line = spare;
  }
}
