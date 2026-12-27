#include "labels.h"
#include "geo.h"
#include "tile.h"

#define BOXES 32
#define LINE 14
#define BELOW 7   // from the middle of a symbol to its name
#define CLEAR 11  // and of the walker

void labels_each(const MapView *view, LabelTake take, void *context) {
  TileKey keys[MAP_TILES];
  int count = map_tiles(view, keys);
  for (int i = 0; i < count; i++) {
    int length;
    const uint8_t *at = store_labels(keys[i], &length);
    if (!at) continue;
    const uint8_t *end = at + length;
    while (end - at >= 4) {
      Label l = { .x = (tile_x(keys[i]) << TILE_BITS) + at[0], .y = (tile_y(keys[i]) << TILE_BITS) + at[1], .kind = at[2] & 15, .size = at[2] >> 6, .height = NO_HEIGHT };
      int flags = at[2];
      at += 3;
      if (end - at < (flags & 0x10 ? 2 : 0) + (flags & 0x20 ? 4 : 0) + 1) break;
      if (flags & 0x10) {
        l.height = at[0] | at[1] << 8;
        at += 2;
      }
      if (flags & 0x20) {
        memcpy(&l.id, at, 4);
        at += 4;
      }
      if (end - at - 1 < at[0]) break;
      int n = at[0] < LABEL_ROOM ? at[0] : LABEL_ROOM - 1;
      memcpy(l.name, at + 1, n);
      at += 1 + at[0];
      if (!take(context, &l)) return;
    }
  }
}

typedef struct {
  const Ink *ink;
  const MapView *view;
  const Glyphs *plain, *strong;
  GRect taken[BOXES];
  int boxes;
} Page;

static bool meets(const Page *p, GRect a, int from) {
  for (int i = from; i < p->boxes; i++) {
    GRect b = p->taken[i];
    if (a.origin.x < b.origin.x + b.size.w && b.origin.x < a.origin.x + a.size.w && a.origin.y < b.origin.y + b.size.h && b.origin.y < a.origin.y + a.size.h) return true;
  }
  return false;
}

static void take_up(Page *p, GRect box) {
  if (p->boxes < BOXES) p->taken[p->boxes++] = box;
}

static bool on_disc(const Page *p, int x, int y) {
  int dx = x - MIDDLE, dy = y - MIDDLE;
  return y >= p->ink->top && y < p->ink->bottom && dx * dx + dy * dy < (MIDDLE - 3) * (MIDDLE - 3);
}

// Whether a name can go here whole.
static bool is_free(const Page *p, GRect box) {
  int right = box.origin.x + box.size.w, bottom = box.origin.y + box.size.h;
  return on_disc(p, box.origin.x, box.origin.y) && on_disc(p, right, box.origin.y) && on_disc(p, box.origin.x, bottom) && on_disc(p, right, bottom) && !meets(p, box, 0);
}

// Whether a route is under it.
static bool hides(const Page *p, GRect box) {
  for (int y = box.origin.y; y < box.origin.y + box.size.h; y += 2) {
    if (memchr(p->ink->pixels + y * SCREEN + box.origin.x, LABELS_YIELD.argb, box.size.w)) return true;
  }
  return false;
}

// The space to break a long name at, as the builder reckoned when it spaced them out.
static char *middle_space(char *name) {
  int n = 0, best = 0, length = 0;
  for (char *c = name; *c; c++) length += (*c & 0xc0) != 0x80;
  if (length <= 12) return NULL;
  char *found = NULL;
  for (char *c = name; *c; c++) {
    if (*c == '/') return c;
    n += (*c & 0xc0) != 0x80;
    if (*c == ' ' && (!found || abs(2 * n - 2 - length) < best)) {
      found = c;
      best = abs(2 * n - 2 - length);
    }
  }
  return found;
}

static const char *symbol(int kind) {
  switch (kind) {
    case LABEL_HUT: return "\ue000";
    case LABEL_CAMPSITE: return "\ue001";
    case LABEL_PEAK: return "\ue002";
    case LABEL_SADDLE: return "\ue003";
    case LABEL_SPOT: return "\ue004";
    case LABEL_WATERFALL: return "\ue009";
    case LABEL_SHELTER: return "\ue00a";
    default: return NULL;
  }
}

static bool is_stay(int kind) { return kind == LABEL_HUT || kind == LABEL_CAMPSITE || kind == LABEL_SHELTER; }

static bool to_screen(const Page *p, const Label *l, int32_t *x, int32_t *y) {
  map_point(p->view, map_east(p->view->level, l->x), map_north(p->view->level, l->y), x, y);
  return *x >= 0 && *x < SCREEN && on_disc(p, *x, *y);
}

static GRect around(int x, int y) { return GRect(x - 6, y - 6, 12, 12); }

// Huts and campsites are marked before any name, so that no name hides one. Nor does the walker.
static bool put_stay(void *context, const Label *l) {
  Page *p = context;
  int32_t x, y;
  if (!is_stay(l->kind) || !to_screen(p, l, &x, &y) || meets(p, around(x, y), 1)) return true;
  ink_text(p->ink, p->strong, symbol(l->kind), x, y, GColorBlack, 1, GColorWhite);
  take_up(p, around(x, y));
  return true;
}

static bool put_label(void *context, const Label *label) {
  Page *p = context;
  int32_t sx, sy;
  if (!to_screen(p, label, &sx, &sy)) return true;
  const char *mark = symbol(label->kind);
  bool water = label->kind == LABEL_LAKE || label->kind == LABEL_STREAM || label->kind == LABEL_WATERFALL;
  bool quiet = label->kind == LABEL_STREAM || label->kind == LABEL_GROUND || label->kind == LABEL_SPOT;
  const Glyphs *font = quiet ? p->plain : p->strong;
  GColor ink = water ? GColorDukeBlue : GColorBlack;

  Label l = *label;
  if (l.kind == LABEL_SPOT) snprintf(l.name, sizeof l.name, "%d", l.height);
  char *lines[2] = { l.name, middle_space(l.name) };
  if (lines[1]) *lines[1]++ = 0;
  int count = lines[1] ? 2 : 1, widest = glyphs_width(font, lines[0]);
  if (count == 2 && glyphs_width(font, lines[1]) > widest) widest = glyphs_width(font, lines[1]);
  GRect dot = around(sx, sy);
  if (is_stay(l.kind)) {
    int at = 0;
    while (at < p->boxes && !grect_equal(&p->taken[at], &dot)) at++;
    if (at == p->boxes) return true;
  } else if (mark && meets(p, dot, 1)) {
    return true;
  }
  // Under its symbol, where the builder left room for it, or else over it or beside it.
  int high = count * LINE;
  // One with no symbol is at its middle, or clear of what is there.
  int left = sx - widest / 2, middle = sy - high / 2, off = mark ? BELOW : CLEAR;
  const GPoint places[] = { { left, middle }, { left, sy + off }, { left, sy - off - high }, { sx + BELOW + 1, middle }, { sx - BELOW - 1 - widest, middle } };
  GRect box = GRect(0, 0, widest, high);
  bool fits = false;
  for (int pass = 0; pass < 2 && !fits; pass++) {
    for (int i = mark ? 1 : 0; i < (mark ? 5 : 3) && !fits; i++) {
      box.origin = places[i];
      fits = is_free(p, box) && (pass || !hides(p, box));
    }
  }
  // A place is worth marking even where its name does not fit. A bare spot is not.
  if (!fits && (!mark || l.kind == LABEL_SPOT)) return true;
  if (mark && !is_stay(l.kind)) {
    ink_text(p->ink, p->strong, mark, sx, sy, ink, 1, GColorWhite);
    take_up(p, dot);
  }
  if (!fits) return true;
  for (int i = 0; i < count; i++) {
    int x = box.origin.x + (widest - glyphs_width(font, lines[i])) / 2;
    ink_text(p->ink, font, lines[i], x, box.origin.y + (i + 1) * LINE - 3, ink, 1, GColorWhite);
  }
  take_up(p, box);
  return true;
}

void labels_draw(const Ink *ink, const MapView *view, const Glyphs *plain, const Glyphs *strong, const GRect *keep, int count) {
  Page page = { .ink = ink, .view = view, .plain = plain, .strong = strong };
  for (int i = 0; i < count; i++) take_up(&page, keep[i]);
  labels_each(view, put_stay, &page);
  labels_each(view, put_label, &page);
}

typedef struct {
  const MapView *view;
  int x, y;
  int32_t away;
  Label *found;
} Search;

static bool nearer(void *context, const Label *l) {
  Search *s = context;
  if (!l->id) return true;
  int32_t x, y;
  map_point(s->view, map_east(s->view->level, l->x), map_north(s->view->level, l->y), &x, &y);
  int32_t away = (x - s->x) * (x - s->x) + (y - s->y) * (y - s->y);
  if (away >= s->away) return true;
  s->away = away;
  *s->found = *l;
  return true;
}

bool labels_at(const MapView *view, int x, int y, Label *found) {
  Search s = { .view = view, .x = x, .y = y, .away = 24 * 24, .found = found };
  labels_each(view, nearer, &s);
  return s.away < 24 * 24;
}

typedef struct {
  int32_t x, y;
  int level;
  uint32_t kinds, away;
  Label *found;
} Hunt;

static bool closer(void *context, const Label *l) {
  Hunt *h = context;
  if (!(h->kinds & 1u << l->kind) || !l->name[0]) return true;
  uint32_t away = geo_length(l->x - h->x, l->y - h->y) * map_metres(h->level);
  if (away >= h->away) return true;
  h->away = away;
  *h->found = *l;
  h->found->x = map_east(h->level, l->x);
  h->found->y = map_north(h->level, l->y);
  return true;
}

uint32_t labels_near(int32_t e, int32_t n, uint32_t kinds, Label *found) {
  Hunt h = { .kinds = kinds, .away = LABELS_NONE, .found = found };
  // A wider look until nothing nearer can be out of view.
  for (int level = 1; level < LEVELS && h.away / MIDDLE >= (uint32_t)map_metres(level - 1); level++) {
    MapView view = { .level = level, .x = map_x(level, e), .y = map_y(level, n), .bottom = SCREEN };
    h.x = view.x;
    h.y = view.y;
    h.level = level;
    labels_each(&view, closer, &h);
  }
  return h.away;
}
