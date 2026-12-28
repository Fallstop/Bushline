#include "pebble.h"
#include <math.h>
#undef malloc
#undef free

// --- Flash. Records follow one another. One written again is written anew at the end,
// and a search goes on from the record used last (subsys/settings/settings.c).

#define RECORDS 20000
#define HEAD 12
typedef struct {
  uint32_t key;
  int length;  // -1: overwritten or deleted
  int size;
  uint8_t data[PERSIST_DATA_MAX_LENGTH];
} Record;

Flash g_flash;
static Record s_log[RECORDS];
static int s_count, s_at, s_used, s_alloc;

void flash_erase(void) {
  g_flash = (Flash) { .most = 1 << 20, .writes_left = -1 };
  s_count = s_at = s_used = 0;
  s_alloc = 4096;
}

static Record *find(uint32_t key) {
  for (int i = 0; i < s_count; i++) {
    int at = (s_at + i) % s_count;
    g_flash.walked++;
    if (s_log[at].key != key || s_log[at].length < 0) continue;
    s_at = at;
    return &s_log[at];
  }
  return NULL;
}

static void rewrite(void) {
  int to = 0;
  s_used = 0;
  for (int i = 0; i < s_count; i++) {
    if (s_log[i].length < 0) continue;
    s_log[to++] = s_log[i];
    s_used += s_log[i].size;
  }
  s_count = to;
  s_at = 0;
  g_flash.rewrites++;
}

static int put(uint32_t key, const void *from, int size) {
  if (g_flash.most < 0) return -1;
  if (g_flash.writes_left == 0) longjmp(g_flash.cut, 1);
  if (g_flash.writes_left > 0) g_flash.writes_left--;
  g_flash.writes++;
  Record *old = find(key);
  if (size < 0 && !old) return -1;
  int all = HEAD + (size < 0 ? 0 : size);
  if (size >= 0 && g_flash.live + all > g_flash.most) return -1;
  if (s_used + all > s_alloc / 10 * 12) {
    while (g_flash.live + all > s_alloc / 10 * 12) s_alloc *= 2;
    rewrite();
    old = find(key);
  }
  if (old) {
    old->length = -1;
    g_flash.live -= old->size;
  }
  Record *r = &s_log[s_at = s_count++];
  *r = (Record) { .key = key, .length = size, .size = all };
  if (size > 0) memcpy(r->data, from, size);
  s_used += all;
  if (size >= 0) g_flash.live += all;
  g_flash.size = s_alloc / 10 * 12;
  return size < 0 ? 1 : size;
}

int persist_write_data(uint32_t key, const void *from, size_t size) { return put(key, from, size < 256 ? size : 256); }
int persist_write_int(uint32_t key, int32_t value) { return put(key, &value, 4); }
int persist_delete(uint32_t key) { return put(key, NULL, -1); }

int persist_read_data(uint32_t key, void *to, size_t size) {
  g_flash.reads++;
  Record *r = find(key);
  if (!r) return -1;
  int n = (int)size < r->length ? (int)size : r->length;
  memcpy(to, r->data, n);
  return n;
}

int32_t persist_read_int(uint32_t key) {
  int32_t value = 0;
  persist_read_data(key, &value, 4);
  return value;
}

void flash_spoil(uint32_t key, int at) {
  Record *r = find(key);
  if (r) r->data[at] ^= 0x55;
}

// --- Memory

long g_free = 1 << 30;

void *watch_malloc(size_t size) {
  if ((long)size + 4 > g_free) return NULL;
  size_t *p = malloc(size + 16);
  *p = size;
  g_free -= size + 4;
  return p + 2;
}

void *watch_calloc(size_t count, size_t size) {
  void *p = watch_malloc(count * size);
  return p ? memset(p, 0, count * size) : NULL;
}

void watch_free(void *p) {
  if (!p) return;
  size_t *from = (size_t *)p - 2;
  g_free += *from + 4;
  free(from);
}

// --- Resources

const char *g_resources[8];

size_t resource_size(ResHandle handle) {
  FILE *f = fopen(g_resources[handle], "rb");
  fseek(f, 0, SEEK_END);
  size_t size = ftell(f);
  fclose(f);
  return size;
}

size_t resource_load(ResHandle handle, uint8_t *to, size_t size) { return resource_load_byte_range(handle, 0, to, size); }

size_t resource_load_byte_range(ResHandle handle, uint32_t from, uint8_t *to, size_t size) {
  FILE *f = fopen(g_resources[handle], "rb");
  fseek(f, from, SEEK_SET);
  size_t got = fread(to, 1, size, f);
  fclose(f);
  return got;
}

// --- Drawing

uint8_t g_screen[260 * 260];

bool grect_equal(const GRect *a, const GRect *b) { return !memcmp(a, b, sizeof *a); }
GBitmap *graphics_capture_frame_buffer(GContext *ctx) { return (void)ctx, (GBitmap *)g_screen; }
void graphics_release_frame_buffer(GContext *ctx, GBitmap *held) { (void)ctx, (void)held; }

GBitmapDataRowInfo gbitmap_get_data_row_info(const GBitmap *b, int y) {
  (void)b;
  int half = sqrt(130 * 130 - (y - 129.5) * (y - 129.5)) + 0.5;
  return (GBitmapDataRowInfo) { .data = g_screen + y * 260, .min_x = 130 - half, .max_x = 129 + half };
}
