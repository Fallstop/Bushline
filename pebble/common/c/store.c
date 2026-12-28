#include "slots.h"
#include <pebble.h>

#define KEY_EDITION 99
#define KEY_APP_EDITION 97  // of what the phone app draws
#define IN_MEMORY 20
#define SPARE 1500  // of the heap, for the system: opening a screen with none left ends the app

typedef struct {
  TileKey key;
  uint8_t *data;
  uint16_t from, length;  // the part of the tile that is here: all of it, or its labels
  uint16_t used;
  bool held, waiting;
} Page;

static Page s_pages[IN_MEMORY];
static int s_bytes, s_budget;
static uint16_t s_tick;  // of uses

void store_open(int slots, int bytes) {
  s_budget = bytes;
  slots_open(slots);
}

static Page *find_page(TileKey key) {
  for (int i = 0; i < IN_MEMORY; i++) {
    if (s_pages[i].held && s_pages[i].key == key) return &s_pages[i];
  }
  return NULL;
}

static void write_page(Page *p) {
  p->waiting = false;
  slot_write(p->key, p->data, p->length, false);
}

static void drop(Page *p) {
  if (p->waiting) write_page(p);
  free(p->data);
  s_bytes -= p->length;
  *p = (Page) { 0 };
}

// Where a tile's labels start: after its length and its coded pixels.
static int labels_from(const uint8_t *data, int length) {
  int from = length < 2 ? length : 2 + (data[0] | data[1] << 8);
  return from < length ? from : length;
}

static void trim(Page *p) {
  if (p->waiting) write_page(p);
  int from = labels_from(p->data, p->length), n = p->length - from;
  uint8_t *labels = malloc(n + 1);
  if (!labels || !from) {
    free(labels);
    drop(p);
    return;
  }
  memcpy(labels, p->data + from, n);
  free(p->data);
  s_bytes -= from;
  p->data = labels;
  p->from = from;
  p->length = n;
}

// A page of `length` bytes. To make room, whole tiles lose all but their labels
// first, those used longest ago before others.
static Page *add_page(TileKey key, int from, int length) {
  while (true) {
    Page *empty = NULL, *oldest = NULL, *whole = NULL;
    for (Page *p = s_pages; p < s_pages + IN_MEMORY; p++) {
      if (!p->held) {
        empty = p;
        continue;
      }
      uint16_t age = s_tick - p->used;
      if (!oldest || age > (uint16_t)(s_tick - oldest->used)) oldest = p;
      if (!p->from && p->length && (!whole || age > (uint16_t)(s_tick - whole->used))) whole = p;
    }
    uint8_t *data = empty && ((s_bytes + length <= s_budget && heap_bytes_free() > (size_t)length + SPARE) || !oldest) ? malloc(length + 1) : NULL;
    if (data) {
      *empty = (Page) { .key = key, .data = data, .from = from, .length = length, .used = ++s_tick, .held = true };
      s_bytes += length;
      return empty;
    }
    if (!oldest) return NULL;
    if (empty && whole) trim(whole);
    else drop(oldest);
  }
}

// Brings a tile, or its labels, from flash.
static Page *load(TileKey key, bool labels) {
  Slot *slot = slot_find(key);
  if (!slot) return NULL;
  int from = 0;
  bool good = true;
  if (labels && slot->length >= 2) {
    uint8_t coded[2];
    good = slot_read(slot, 0, sizeof coded, coded);
    from = labels_from(coded, slot->length);
  }
  Page *p = add_page(key, from, slot->length - from);
  if (!p) return NULL;
  // Making room for it can have changed what is where.
  slot = slot_find(key);
  if (!slot || !good || !slot_read(slot, from, slot->length - from, p->data)) {
    if (slot) slot_unlist(slot);
    drop(p);
    return NULL;
  }
  slot_used(key, true);
  return p;
}

static void use(Page *p) {
  p->used = ++s_tick;
  slot_used(p->key, false);
}

const uint8_t *store_get(TileKey key, int *length) {
  Page *p = find_page(key);
  if (p && p->from) drop(p), p = NULL;
  if (!p) p = load(key, false);
  if (!p) return NULL;
  use(p);
  *length = p->length;
  return p->data;
}

const uint8_t *store_labels(TileKey key, int *length) {
  Page *p = find_page(key);
  if (!p) p = load(key, true);
  if (!p) return NULL;
  use(p);
  int from = p->from ? 0 : labels_from(p->data, p->length);
  *length = p->length - from;
  return p->data + from;
}

bool store_has(TileKey key) {
  const Page *p = find_page(key);
  return slot_find(key) || (p && !p->from);
}

bool store_fresh(TileKey key) {
  const Page *p = find_page(key);
  const Slot *s = slot_find(key);
  return s && s->old ? p && p->waiting : store_has(key);
}

bool store_put(TileKey key, const uint8_t *data, int length, bool keep) {
  // What is to be kept goes straight to flash, for it is not what is being looked at.
  if (keep && !slot_write(key, data, length, true)) return false;
  Page *p = find_page(key);
  if (p) p->waiting = false, drop(p);
  if (keep) return true;
  p = add_page(key, 0, length);
  if (!p) return slot_write(key, data, length, false);
  memcpy(p->data, data, length);
  p->waiting = true;
  return true;
}

int store_keep(const TileKey *keys, int count) {
  int here = 0, left = store_keeps();
  slots_let_go(keys, count);
  for (int i = 0; i < count; i++) {
    Page *p = find_page(keys[i]);
    if (p && !p->from && (p->waiting || !slot_find(keys[i]))) write_page(p);
    here += slot_keep(keys[i], &left);
  }
  return here;
}

void store_spare(void) {
  for (Page *p = s_pages; p < s_pages + IN_MEMORY; p++) drop(p);
}

bool store_edition(uint32_t edition, bool app) {
  uint32_t key = app ? KEY_APP_EDITION : KEY_EDITION, last = persist_read_int(key);
  if (!edition || edition == last) return false;
  // Of the first one we hear of, the tiles that are here are as good as any.
  if (last) {
    // Written first, for what waits is of the last edition.
    store_spare();
    slots_old();
  }
  // Last, so that no old tile is ever taken for a new one.
  persist_write_int(key, edition);
  return last;
}

bool store_settle(void) {
  Page *next = NULL;
  int waiting = 0;
  for (Page *p = s_pages; p < s_pages + IN_MEMORY; p++) {
    if (!p->waiting) continue;
    waiting++;
    if (!next || (uint16_t)(s_tick - p->used) > (uint16_t)(s_tick - next->used)) next = p;
  }
  if (next) write_page(next);
  if (waiting <= 1) slots_save();
  return waiting > 1;
}

void store_close(void) {
  while (store_settle()) {}
  slots_close();
  store_spare();
}
