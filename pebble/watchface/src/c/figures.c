#include "figures.h"
#include "common/scratch.h"

typedef struct {
  uint16_t at;
  uint8_t width, height;
  int8_t left, top;  // from the pen, and from the middle of the line
  uint8_t advance, split;
} Figure;

static int place(char c) { return c == ':' ? 10 : c - '0'; }

__attribute__((optimize("O2"))) static void line(ResHandle handle, const Figure *table, const char *text, int y, FigureTake take, void (*done)(void *context), void *context) {
  // By what is seen of them, not by the room the font gives them.
  int wide = 0, from = table[place(text[0])].left, to = 0;
  for (const char *c = text; *c; c++) {
    const Figure *f = &table[place(*c)];
    to = wide + f->left + f->width;
    wide += f->advance;
  }
  int pen = MIDDLE - (from + to) / 2;
  for (const char *c = text; *c; c++) {
    const Figure *f = &table[place(*c)];
    int length = *c == ':' ? FIGURE_BYTES : f[1].at - f->at;
    if (length > FIGURE_BYTES) return;
    int size = resource_load_byte_range(handle, f->at, (uint8_t *)g_scratch, length);
    const uint8_t *run = (const uint8_t *)g_scratch, *end = run + size;
    for (int r = 0; r < f->height; r++) {
      for (int x = 0; x < f->width && run < end; run++) {
        int count = *run & 31;
        if (*run >> 5) take(context, pen + f->left + x, y + f->top + r, count, *run >> 5, *c == ':' ? -1 : f->split && r >= f->split);
        x += count;
      }
    }
    if (done) done(context);
    pen += f->advance;
  }
}

void figures_each(uint32_t resource, const char *text, int y, const char *lower, FigureTake take, void (*done)(void *context), void *context) {
  static ResHandle handle;
  static uint32_t last;
  if (last != resource) {
    handle = resource_get_handle(resource);
    last = resource;
  }
  Figure table[11];
  if (resource_load_byte_range(handle, 0, (uint8_t *)table, sizeof table) != sizeof table) return;
  line(handle, table, text, y, take, done, context);
  if (lower) line(handle, table, lower, SCREEN - y, take, done, context);
}
