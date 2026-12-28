#include "relief.h"
#include "common/scratch.h"

#define POSTS 75       // a side
#define SPACING 4      // pixels between them
#define SPARE (SPACING * (POSTS - 1) / 2 - MIDDLE)  // how far a view can lie from where they were asked for
#define PART 64        // of the way from one contour to the next, which is what a height counts
#define EVERY 5        // contours to a heavy one
#define STEEP (PART * SPACING / 3)  // between two posts: contours under 3 pixels apart. Then only heavy ones are drawn

#define KEY_HEAD 10    // its length; and up from there what it is, a record each
#define RECORD PERSIST_DATA_MAX_LENGTH
#define MOST 8160

typedef struct __attribute__((packed)) {
  uint8_t level;
  int32_t x, y;  // pixel of the level in the middle
  uint8_t apart;
  uint8_t posts[];
} Relief;

static Relief *s_relief;
static int s_length;

void relief_open(void) {
  int length = persist_read_int(KEY_HEAD);
  if (length <= (int)sizeof(Relief) || length > MOST || !(s_relief = malloc(length))) return;
  for (int at = 0; at < length; at += RECORD) {
    int size = length - at < RECORD ? length - at : RECORD;
    if (persist_read_data(KEY_HEAD + 1 + at / RECORD, (uint8_t *)s_relief + at, size) != size) {
      relief_close();
      return;
    }
  }
  s_length = length;
}

void relief_close(void) {
  free(s_relief);
  s_relief = NULL;
  s_length = 0;
}

bool relief_has(const MapView *view, int apart) {
  return s_relief && s_relief->level == view->level && s_relief->apart == apart &&
      abs((int)(s_relief->x - view->x)) <= SPARE && abs((int)(s_relief->y - view->y)) <= SPARE;
}

void relief_take(const uint8_t *body, int length) {
  relief_close();
  if (length <= (int)sizeof(Relief) || length > MOST || !(s_relief = malloc(length))) return;
  memcpy(s_relief, body, length);
  s_length = length;
  // Whole or not at all, should the power go.
  persist_delete(KEY_HEAD);
  for (int at = 0; at < length; at += RECORD) {
    int size = length - at < RECORD ? length - at : RECORD;
    if (persist_write_data(KEY_HEAD + 1 + at / RECORD, body + at, size) != size) return;
  }
  persist_write_int(KEY_HEAD, length);
}

typedef struct {
  const uint8_t *at, *end;
  uint16_t rows[2][POSTS];  // the last two, the later one in rows[last]
  uint8_t last;
} Posts;

static int next(Posts *p) {
  uint32_t v = 0;
  for (int shift = 0; p->at < p->end && shift < 21; shift += 7) {
    uint8_t b = *p->at++;
    v |= (uint32_t)(b & 127) << shift;
    if (b < 128) break;
  }
  return (int)(v >> 1) ^ -(int)(v & 1);
}

static void read_row(Posts *p, bool first) {
  const uint16_t *over = p->rows[p->last];
  uint16_t *row = p->rows[p->last ^= 1];
  for (int i = 0; i < POSTS; i++) {
    int a = i ? row[i - 1] : 0, b = first ? 0 : over[i], guess = a + b;
    if (i && !first) {
      int c = over[i - 1], least = a < b ? a : b, most = a < b ? b : a;
      guess = c >= most ? least : c <= least ? most : guess - c;
    }
    row[i] = guess + next(p);
  }
}

// Whether the ground is steep between each post and the next, from one row of them to the other.
static void find_steep(bool steep[POSTS], const uint16_t *upper, const uint16_t *lower) {
  bool down = abs(lower[0] - upper[0]) > STEEP;
  for (int i = 0; i < POSTS - 1; i++) {
    bool next = abs(lower[i + 1] - upper[i + 1]) > STEEP;
    steep[i] = down || next || abs(upper[i + 1] - upper[i]) > STEEP || abs(lower[i + 1] - lower[i]) > STEEP;
    down = next;
  }
}

__attribute__((optimize("O2"))) void relief_lines(const Ink *ink, const MapView *view, uint8_t line, uint8_t heavy) {
  struct {
    Posts posts;
    uint16_t down[POSTS];      // at the row of pixels, SPACING times over. The phone keeps heights under 1 << 14
    uint16_t above[SCREEN];    // the band of each pixel in the row before
    bool steep[POSTS];
  } *w = (void *)g_scratch;
  _Static_assert(sizeof *w <= sizeof g_scratch, "room for the rows");
  w->posts = (Posts) { .at = s_relief->posts, .end = (const uint8_t *)s_relief + s_length };
  read_row(&w->posts, true);
  int have = 0, left = view->x - s_relief->x + SPARE, top = view->y - s_relief->y + SPARE;
  for (int y = 0; y < SCREEN; y++) {
    int row = (top + y) / SPACING, part = (top + y) % SPACING;
    for (; have <= row; have++) read_row(&w->posts, false);
    const uint16_t *lower = w->posts.rows[w->posts.last], *upper = w->posts.rows[w->posts.last ^ 1];
    if (!y || !part) find_steep(w->steep, upper, lower);
    for (int i = 0; i < POSTS; i++) w->down[i] = upper[i] * (SPACING - part) + lower[i] * part;

    int from, to, before = -1;
    ink_span(y, &from, &to);
    uint8_t *out = ink->pixels + y * SCREEN;
    for (int x = 0; x < SCREEN; x++) {
      int col = (left + x) / SPACING, across = (left + x) % SPACING;
      int band = (w->down[col] * (SPACING - across) + w->down[col + 1] * across) / (SPACING * SPACING * PART);
      int over = y ? w->above[x] : band;
      if (before < 0) before = band;
      if ((band != before || band != over) && x >= from && x < to) {
        if (band / EVERY != before / EVERY || band / EVERY != over / EVERY) out[x] |= line | heavy;
        else if (!w->steep[col]) out[x] |= line;
      }
      w->above[x] = before = band;
    }
  }
}
