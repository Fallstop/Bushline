#include "map.h"
#include "cells.h"
#include "scratch.h"
#include "tile.h"
#include "trig.h"

#define NORTH 8192000
#define TILE_CELLS (TILE_SIZE / CELL)
#define ROW_WORDS (TILE_CELLS * CELL_WORDS)
#define SPARE 6000  // of memory, to hold the priors

static uint32_t *s_row;  // the classes of a tile's row of cells, while it is decoded
static uint32_t s_priors;
static uint8_t *s_held;  // the priors, while several tiles are decoded
static int s_level = NO_LEVEL;
static int32_t s_left, s_top;  // the first cells in g_cells, counted from the grid's corner

int32_t map_x(int level, int32_t e) { return e >> (level + 2); }
int32_t map_y(int level, int32_t n) { return (NORTH - n) >> (level + 2); }
int32_t map_east(int level, int32_t x) { return (x << (level + 2)) + map_metres(level) / 2; }
int32_t map_north(int level, int32_t y) { return NORTH - (y << (level + 2)) - map_metres(level) / 2; }

bool map_open(uint32_t priors_resource, int blocks) {
  s_priors = priors_resource;
  store_spare();
  s_row = malloc(ROW_WORDS * 4);
  s_level = NO_LEVEL;
  if (s_row && cells_open(blocks)) return true;
  map_close();
  return false;
}

void map_close(void) {
  cells_close();
  free(s_row);
  s_row = NULL;
  s_level = NO_LEVEL;
}

void map_spare(void) { cells_spare(); }

void map_old(void) {
  for (Cell *cell = (Cell *)g_cells; cell < (Cell *)g_cells + CELLS * CELLS; cell++) {
    if (*cell) *cell |= CELL_ROUGH;
  }
}

// Before there is a place the view is off the corner of the grid, and cells are below 0.
static inline int wrap(int32_t cell) {
  int at = cell % CELLS;
  return at < 0 ? at + CELLS : at;
}

static inline bool in_picture(int32_t col, int32_t row) {
  return (uint32_t)(col - s_left) < CELLS && (uint32_t)(row - s_top) < CELLS;
}

static void move_to(const MapView *view) {
  int32_t col = (view->x - MIDDLE) >> CELL_BITS, row = (view->y - MIDDLE) >> CELL_BITS;
  bool all = view->level != s_level;
  if (!all && col == s_left && row == s_top) return;
  for (int32_t r = row; r < row + CELLS; r++) {
    for (int32_t c = col; c < col + CELLS; c++) {
      Cell *cell = &g_cells[wrap(r)][wrap(c)];
      // There may be room now for what there was none for.
      if (all || (*cell & ~CELL_ROUGH) == CELL_FULL || !in_picture(c, r)) *cell = 0;
    }
  }
  s_left = col;
  s_top = row;
  s_level = view->level;
}

// Whether any of a square of the ground can be seen.
static bool in_view(const MapView *view, int32_t x, int32_t y, int size) {
  int32_t left = x - view->x, top = y - view->y;
  if (view->turn) {
    // By its middle, and how far its corners are from that.
    int32_t across = left + size / 2, down = top + size / 2, reach = size * 23 / 32;
    int32_t sy = (down * (cos_lookup(view->turn) >> 4) - across * (sin_lookup(view->turn) >> 4)) >> 12;
    if (sy + reach <= view->top - MIDDLE || sy - reach >= view->bottom - MIDDLE) return false;
  } else if (top + size <= view->top - MIDDLE || top >= view->bottom - MIDDLE) {
    return false;
  }
  int32_t dx = left > 0 ? left : left + size < 0 ? left + size : 0;
  int32_t dy = top > 0 ? top : top + size < 0 ? top + size : 0;
  return dx * dx + dy * dy < MIDDLE * MIDDLE;
}

static void drop_unseen(const MapView *view) {
  for (int32_t r = s_top; r < s_top + CELLS; r++) {
    for (int32_t c = s_left; c < s_left + CELLS; c++) {
      if (!in_view(view, c << CELL_BITS, r << CELL_BITS, CELL)) g_cells[wrap(r)][wrap(c)] = 0;
    }
  }
}

int map_tiles(const MapView *view, TileKey keys[MAP_TILES]) {
  int32_t away[MAP_TILES];
  int count = 0;
  for (int32_t ty = (view->y - MIDDLE) >> TILE_BITS; ty <= (view->y + MIDDLE) >> TILE_BITS; ty++) {
    for (int32_t tx = (view->x - MIDDLE) >> TILE_BITS; tx <= (view->x + MIDDLE) >> TILE_BITS; tx++) {
      if (tx < 0 || ty < 0 || !in_view(view, tx << TILE_BITS, ty << TILE_BITS, TILE_SIZE)) continue;
      int32_t dx = (tx << TILE_BITS) + TILE_SIZE / 2 - view->x;
      int32_t dy = (ty << TILE_BITS) + TILE_SIZE / 2 - view->y + MIDDLE - (view->top + view->bottom) / 2;
      int32_t d = dx * dx + dy * dy;
      int at = count++;
      for (; at > 0 && away[at - 1] > d; at--) {
        away[at] = away[at - 1];
        keys[at] = keys[at - 1];
      }
      away[at] = d;
      keys[at] = tile_key(view->level, tx, ty);
    }
  }
  return count;
}

int map_missing(const MapView *view, TileKey keys[MAP_TILES]) {
  int count = map_tiles(view, keys), missing = 0;
  for (int i = 0; i < count; i++) {
    if (!store_fresh(keys[i])) keys[missing++] = keys[i];
  }
  return missing;
}

typedef struct {
  const MapView *view;
  int32_t col, row;          // the tile's first cell
  uint8_t rows[TILE_CELLS];  // which of its cells to draw, a bit each
  uint16_t seen[TILE_CELLS]; // the classes in each of the row being decoded, a bit each
  int last;                  // the last row of pixels that is needed
  int shift, from_x, from_y; // enlarged: where in the coarser tile
  bool rough;                // there can be a better tile than this
} Job;

static void keep_cell(const Job *job, int r, int c) {
  Cell *cell = &g_cells[wrap(job->row + r)][wrap(job->col + c)];
  uint32_t *classes = s_row + c * CELL_WORDS, seen = job->seen[c];
  if (cell_put(cell, classes, seen, job->rough)) return;
  drop_unseen(job->view);
  if (cell_put(cell, classes, seen, job->rough)) return;
  seen = cell_plain(classes);
  if (!cell_put(cell, classes, seen, job->rough)) *cell = CELL_FULL;
}

__attribute__((optimize("O2"))) static void draw_row(Job *job, int y, const uint8_t *classes) {
  int r = y >> CELL_BITS, cells = job->rows[r];
  if (!cells) return;
  uint32_t *to = s_row + (y & (CELL - 1)) * 2;
  for (int c = 0; c < TILE_CELLS; c++, to += CELL_WORDS, classes += CELL) {
    if (!(cells & 1 << c)) continue;
    uint32_t seen = 0;
    for (int half = 0; half < 2; half++) {
      uint32_t word = 0;
      for (int x = 7; x >= 0; x--) {
        int class = classes[half * 8 + x];
        word = word << 4 | class;
        seen |= 1 << class;
      }
      to[half] = word;
    }
    job->seen[c] |= seen;
  }
  if ((y & (CELL - 1)) != CELL - 1) return;
  for (int c = 0; c < TILE_CELLS; c++) {
    if (cells & 1 << c) keep_cell(job, r, c);
  }
  memset(job->seen, 0, sizeof job->seen);
}

static bool take_row(void *context, int y, const uint8_t *classes) {
  Job *job = context;
  if (!job->shift) {
    draw_row(job, y, classes);
    return y < job->last;
  }
  int first = (y - job->from_y) << job->shift;
  if (first < 0) return true;
  uint8_t wide[TILE_SIZE];
  for (int x = 0; x < TILE_SIZE; x++) wide[x] = classes[job->from_x + (x >> job->shift)];
  for (int i = 0; i < 1 << job->shift; i++) draw_row(job, first + i, wide);
  return first + (1 << job->shift) <= job->last;
}

// Whether there is nothing of a cell yet, or only a rough one and a better can be had.
static bool wants(Cell cell, bool rough) { return !cell || (!rough && cell & CELL_ROUGH); }

// Draws the cells of a tile that are in view and can be better than they are. `more`: others may follow at once.
static bool draw_tile(const MapView *view, TileKey key, bool more) {
  int level = tile_level(key), up = 0;
  while (up + level < LEVELS && !store_has(tile_key(level + up, tile_x(key) >> up, tile_y(key) >> up))) up++;
  if (up + level >= LEVELS || up > 3) return false;
  bool rough = up || !store_fresh(key);

  Job job = { .view = view, .col = tile_x(key) * TILE_CELLS, .row = tile_y(key) * TILE_CELLS, .last = -1, .shift = up, .rough = rough };
  for (int r = 0; r < TILE_CELLS; r++) {
    for (int c = 0; c < TILE_CELLS; c++) {
      int32_t col = job.col + c, row = job.row + r;
      if (!in_picture(col, row) || !wants(g_cells[wrap(row)][wrap(col)], rough) || !in_view(view, col << CELL_BITS, row << CELL_BITS, CELL)) continue;
      job.rows[r] |= 1 << c;
      job.last = r * CELL + CELL - 1;
    }
  }
  if (job.last < 0) return false;

  int length;
  const uint8_t *data = store_get(tile_key(level + up, tile_x(key) >> up, tile_y(key) >> up), &length);
  if (!data) return false;
  int part = TILE_SIZE >> up;
  job.from_x = (tile_x(key) & ((1 << up) - 1)) * part;
  job.from_y = (tile_y(key) & ((1 << up) - 1)) * part;
  if (length < 2) {
    uint8_t sea[TILE_SIZE];
    memset(sea, CLASS_WATER, TILE_SIZE);
    for (int y = 0; y < TILE_SIZE; y++) draw_row(&job, y, sea);
  } else {
    int coded = data[0] | data[1] << 8;
    uint8_t *priors = s_held;
    if (!priors) {
      if (more && heap_bytes_free() > SPARE) priors = s_held = malloc(TILE_CONTEXTS);
      if (!priors) priors = (uint8_t *)g_scratch + sizeof g_scratch - TILE_CONTEXTS;
      resource_load(resource_get_handle(s_priors), priors, TILE_CONTEXTS);
    }
    tile_decode(priors, data + 2, coded < length - 2 ? coded : length - 2, take_row, &job);
  }
  return true;
}

MapState map_fill(const MapView *view, int tiles, bool now) {
  TileKey keys[MAP_TILES];
  if (!s_row) return MAP_DONE;
  int count = map_tiles(view, keys);
  if (view->level != s_level && s_level != NO_LEVEL && !now) {
    for (int i = 0; i < count; i++) {
      if (!store_has(keys[i])) return MAP_WAITING;
    }
  }
  move_to(view);
  for (int i = 0; i < count && tiles > 0; i++) tiles -= draw_tile(view, keys[i], tiles > 1);
  free(s_held);
  s_held = NULL;
  return tiles > 0 ? MAP_DONE : MAP_MORE;
}

CellLook map_cell(int level, int32_t col, int32_t row) {
  // The view can have moved since the picture was filled.
  return cell_look(level == s_level && in_picture(col, row) ? g_cells[wrap(row)][wrap(col)] : 0);
}

// Cell by cell. It does not matter what is written beside the disc, but it does where a row ends and the next one starts.
__attribute__((optimize("O2"))) static void draw_straight(const Ink *ink, const MapView *view, const Theme theme) {
  if (ink->top >= ink->bottom) return;
  int32_t left = view->x - MIDDLE, over = view->y - MIDDLE;
  CellPaint paint = { .colours = 0 };
  for (int32_t row = (over + ink->top) >> CELL_BITS; row << CELL_BITS < over + ink->bottom; row++) {
    int top = (row << CELL_BITS) - over, from, to;
    int first = top < ink->top ? ink->top : top, end = top + CELL > ink->bottom ? ink->bottom : top + CELL;
    // The disc is widest at the row nearest its middle.
    ink_span(first > MIDDLE ? first : end <= MIDDLE ? end - 1 : MIDDLE, &from, &to);
    for (int32_t col = (left + from) >> CELL_BITS; col << CELL_BITS < left + to; col++) {
      int side = (col << CELL_BITS) - left;
      uint8_t *pixels = ink->pixels + first * SCREEN + side, line[CELL];
      CellLook look = map_cell(view->level, col, row);
      if (side >= 0 && side + CELL <= SCREEN) {
        cell_draw(&look, &paint, theme, first - top, end - top, pixels, SCREEN);
        continue;
      }
      int skip = side < 0 ? -side : 0, count = side < 0 ? CELL + side : SCREEN - side;
      for (int y = first - top; y < end - top; y++, pixels += SCREEN) {
        cell_draw(&look, &paint, theme, y, y + 1, line, 0);
        memcpy(pixels + skip, line + skip, count);
      }
    }
  }
}

// Turned, enlarged, or drawn from the picture of another level: the nearest pixel of the picture for each of the screen.
__attribute__((optimize("O2"))) static void draw_turned(const Ink *ink, const MapView *view, const Theme theme) {
  int up = view->level - s_level;
  int32_t sin = sin_lookup(view->turn), cos = cos_lookup(view->turn);
  // One pixel of the screen in the picture, in 1/65536: right is (cos, sin), down is (-sin, cos).
  int32_t right_x = up >= 0 ? cos << up : cos >> -up, right_y = up >= 0 ? sin << up : sin >> -up;
  if (view->zoom) right_x = right_x * 256 / view->zoom, right_y = right_y * 256 / view->zoom;
  int32_t mid_x = up >= 0 ? view->x << up : view->x >> -up, mid_y = up >= 0 ? view->y << up : view->y >> -up;
  int32_t base_x = mid_x - (s_left << CELL_BITS), base_y = mid_y - (s_top << CELL_BITS);
  int first_x = wrap(s_left), first_y = wrap(s_top);
  for (int y = ink->top; y < ink->bottom; y++) {
    int from, to;
    ink_span(y, &from, &to);
    int32_t dx = from - MIDDLE, dy = y - MIDDLE;
    uint32_t u = ((uint32_t)base_x << 16) + dx * right_x - dy * right_y + (1 << 15);
    uint32_t v = ((uint32_t)base_y << 16) + dx * right_y + dy * right_x + (1 << 15);
    uint8_t *out = ink->pixels + y * SCREEN;
    int phase = (y & 1) * 2;
    uint32_t held = SIDE * SIDE;
    CellLook look;
    for (int x = from; x < to; x++, u += right_x, v += right_y) {
      uint32_t px = u >> 16, py = v >> 16;
      if (px >= SIDE || py >= SIDE) {
        out[x] = theme[CLASS_PAPER][0];
        continue;
      }
      uint32_t col = px >> CELL_BITS, row = py >> CELL_BITS;
      if (row * CELLS + col != held) {
        held = row * CELLS + col;
        look = cell_look(g_cells[(row + first_y) % CELLS][(col + first_x) % CELLS]);
      }
      out[x] = theme[cell_class(&look, px & (CELL - 1), py & (CELL - 1))][phase + (x & 1)];
    }
  }
}

void map_draw(const Ink *ink, const MapView *view, const Theme theme) {
  if (s_level == NO_LEVEL || !s_row) {
    for (int y = ink->top; y < ink->bottom; y++) ink_fill(ink->pixels + y * SCREEN, SCREEN, (GColor) { .argb = theme[CLASS_PAPER][0] });
  } else if (view->turn || view->zoom || view->level != s_level) {
    draw_turned(ink, view, theme);
  } else {
    draw_straight(ink, view, theme);
  }
}

void map_point(const MapView *view, int32_t e, int32_t n, int32_t *x, int32_t *y) {
  int32_t dx = map_x(view->level, e) - view->x, dy = map_y(view->level, n) - view->y;
  if (view->turn) {
    int32_t sin = sin_lookup(view->turn), cos = cos_lookup(view->turn);
    int32_t across = (int32_t)(((int64_t)dx * cos + (int64_t)dy * sin) >> 16);
    dy = (int32_t)(((int64_t)dy * cos - (int64_t)dx * sin) >> 16);
    dx = across;
  }
  if (view->zoom) dx = dx * view->zoom / 256, dy = dy * view->zoom / 256;
  *x = MIDDLE + dx;
  *y = MIDDLE + dy;
}

void map_place(const MapView *view, int x, int y, int32_t *e, int32_t *n) {
  int32_t dx = x - MIDDLE, dy = y - MIDDLE;
  if (view->turn) {
    int32_t sin = sin_lookup(view->turn), cos = cos_lookup(view->turn);
    int32_t across = (dx * cos - dy * sin) >> 16;
    dy = (dx * sin + dy * cos) >> 16;
    dx = across;
  }
  *e = map_east(view->level, view->x + dx);
  *n = map_north(view->level, view->y + dy);
}
