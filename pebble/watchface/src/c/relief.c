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
static int s_kept;  // bytes of lines that are in place of the posts; 0 before they are drawn, and -1 if there was no room

void relief_open(void) {
  if (s_relief) return;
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
  s_length = s_kept = 0;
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

static inline int next(Posts *p) {
  uint32_t v = 0;
  for (int shift = 0; p->at < p->end && shift < 21; shift += 7) {
    uint8_t b = *p->at++;
    v |= (uint32_t)(b & 127) << shift;
    if (b < 128) break;
  }
  return (int)(v >> 1) ^ -(int)(v & 1);
}

__attribute__((optimize("O2"))) static void read_row(Posts *p, bool first) {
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

// Between which contours the four pixels from one post to the next are, a byte each.
static inline uint32_t bands(int a, int b) {
  int step = b - a;
  a *= SPACING;
  return (a >> 10) | ((a + step) >> 10) << 8 | ((a + step * 2) >> 10) << 16 | (uint32_t)((a + step * 3) >> 10) << 24;
}

#pragma GCC optimize("O2")

// What is between a pixel and the one before it, or over it: nothing, a contour, or a heavy one.
static inline int weight(int a, int b, bool steep) {
  return a / EVERY != b / EVERY ? 2 : !steep && a != b;
}

static inline void plot(Marks *rows, int x, int y, int across, int down) {
  if ((unsigned)x >= SCREEN || (unsigned)y >= SCREEN) return;
  // Nothing is before the first pixel of the screen, wherever on the ground that is.
  int mark = (x ? across : 0) | (y ? down : 0);
  uint32_t bit = 1u << (x & 31);
  if (mark) rows[y].line[x >> 5] |= bit;
  if (mark & 2) rows[y].heavy[x >> 5] |= bit;
}

// Lines are kept a byte for each of their pixels, by squares of posts and then by rows in those. Its low five
// bits say how many are passed over before it, and the others are 3 * down + across - 1. 31 in the low bits
// is no pixel, but as many times 31 more to pass over as the others say, and one.
#define STRIP ((POSTS - 1) * SPACING * SPACING)

static void draw_kept(Marks *rows, int left, int top) {
  int at = 0;
  for (int i = 0; i < s_kept; i++) {
    int skip = s_relief->posts[i] & 31, what = (s_relief->posts[i] >> 5) + 1;
    if (skip == 31) {
      at += what * 31;
      continue;
    }
    at += skip;
    plot(rows, at % STRIP / 16 * 4 + (at & 3) - left, at / STRIP * 4 + (at >> 2 & 3) - top, what % 3, what / 3);
    at++;
  }
}

typedef struct {
  Posts posts;
  uint32_t above[POSTS];  // the bands of the last row of pixels
} Work;
_Static_assert(sizeof(Work) <= sizeof g_scratch, "room for the posts");
_Static_assert(MOST <= SCREEN * 32, "room for the lines");

// The first time the lines are found from the heights, and take their place in memory if they fit there. On
// steep ground they may not, and are found anew each time.
void relief_lines(Marks *rows, const MapView *view) {
  int left = view->x - s_relief->x + SPARE, top = view->y - s_relief->y + SPARE;
  if (s_kept > 0) {
    draw_kept(rows, left, top);
    return;
  }
  Work *w = (Work *)g_scratch;
  memset(w->above, 0, sizeof w->above);
  w->posts = (Posts) { .at = s_relief->posts, .end = (const uint8_t *)s_relief + s_length };
  read_row(&w->posts, true);
  int used = 0, at = 0, room = s_kept ? 0 : s_length - (int)sizeof(Relief);
#define KEEP(byte) ((uint8_t *)rows[used >> 5].other)[used & 31] = (byte), used++
  for (int j = 0; j < POSTS - 1; j++) {
    read_row(&w->posts, false);
    const uint16_t *lo = w->posts.rows[w->posts.last], *hi = w->posts.rows[w->posts.last ^ 1];
    uint32_t prev = 0;  // the bands of the last pixels of the square before, one for each of its rows
    for (int i = 0; i < POSTS - 1; i++) {
      int a = hi[i], b = hi[i + 1], c = lo[i], d = lo[i + 1];
      uint32_t over = w->above[i];
      // Most squares have no contour.
      if (((a ^ b) | (a ^ c) | (a ^ d)) < PART) {
        uint32_t same = (a / PART) * 0x01010101u;
        if (prev == same && over == same) continue;
      }
      bool steep = abs(a - b) > STEEP || abs(c - d) > STEEP || abs(a - c) > STEEP || abs(b - d) > STEEP;
      uint32_t last = 0;
      for (int k = 0; k < SPACING; k++) {
        uint32_t here = bands(a * (SPACING - k) + c * k, b * (SPACING - k) + d * k);
        uint32_t before = here << 8 | (prev >> k * 8 & 255);
        last |= here >> 24 << k * 8;
        for (uint32_t differ = (here ^ before) | (here ^ over); differ;) {
          int shift = __builtin_ctz(differ) & ~7, band = here >> shift & 255;
          differ &= ~(255u << shift);
          int across = weight(band, before >> shift & 255, steep), down = weight(band, over >> shift & 255, steep);
          if (!(across | down)) continue;
          plot(rows, i * SPACING + shift / 8 - left, j * SPACING + k - top, across, down);
          int pass = j * STRIP + (i * SPACING + k) * SPACING + shift / 8 - at;
          at += pass + 1;
          for (; pass >= 31 && used < room; pass -= pass / 31 > 8 ? 8 * 31 : pass / 31 * 31) KEEP(((pass / 31 > 8 ? 8 : pass / 31) - 1) << 5 | 31);
          if (used < room) KEEP((down * 3 + across - 1) << 5 | pass);
        }
        over = here;
      }
      prev = last;
      w->above[i] = over;
    }
  }
#undef KEEP
  s_kept = used < room ? used : -1;
  for (int i = 0; i < s_kept; i++) s_relief->posts[i] = ((uint8_t *)rows[i >> 5].other)[i & 31];
}
