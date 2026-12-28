#include "store.h"
#include <pebble.h>

// Flash is a log that is searched from the last record used, so a tile's
// records are written together and read in order, and nothing is looked up that
// the directory does not list. A tile's first record starts with its key: after
// a power cut the directory can be older than what it lists (docs/watch.md).
#define VALUE PERSIST_DATA_MAX_LENGTH
#define CHUNKS 12
#define HEAD ((int)sizeof(TileKey))
#define LONGEST (VALUE * CHUNKS - HEAD)
#define RECORD_HEAD 12  // the log's own, for each record
#define KEY_EDITION 99
#define KEY_DIRECTORY 100
#define KEY_TILES 1000
#define IN_MEMORY 20
#define SPARE 1500      // of the heap, for the system: opening a screen with none left ends the app
#define TOO_LITTLE 2000  // to be worth filling: a large tile

typedef struct {
  uint32_t key : 29, listed : 1, keep : 1, old : 1;  // old: of the last edition of the map
  uint16_t length : 12, chunks : 4;  // of what flash holds, listed or not
  uint16_t used;
} Slot;

#define PER_RECORD ((int)(VALUE / sizeof(Slot)))

typedef struct {
  TileKey key;
  uint8_t *data;
  uint16_t from, length;  // the part of the tile that is here: all of it, or its labels
  uint16_t used;
  bool held, waiting;
} Page;

static Slot *s_slots;
static int s_slot_count;
static uint32_t s_unsaved, s_aged;  // directory records that differ from flash, and those that do only in `used`
static bool s_full;                 // a tile to keep did not fit
static Page s_pages[IN_MEMORY];
static int s_bytes, s_budget;
static uint16_t s_clock, s_tick;  // of loads from flash, and of uses in memory

static int chunks_of(int length) { return (length + HEAD + VALUE - 1) / VALUE; }
static int flash_of(int length) { return length + HEAD + chunks_of(length) * RECORD_HEAD; }
static int record_key(const Slot *s) { return KEY_TILES + (s - s_slots) * CHUNKS; }
static uint32_t record_of(const Slot *s) { return 1u << ((s - s_slots) / PER_RECORD); }

void store_open(int slots, int bytes) {
  s_budget = bytes;
  s_slots = malloc(slots * sizeof(Slot));
  s_slot_count = s_slots ? slots : 0;
  if (!s_slots) return;
  memset(s_slots, 0, slots * sizeof(Slot));
  for (int i = 0; i < slots; i += PER_RECORD) {
    int n = slots - i < PER_RECORD ? slots - i : PER_RECORD;
    persist_read_data(KEY_DIRECTORY + i / PER_RECORD, s_slots + i, n * sizeof(Slot));
  }
  bool any = false;
  for (int i = 0; i < slots; i++) {
    Slot *s = &s_slots[i];
    if (s->chunks > CHUNKS) s->chunks = CHUNKS;
    if (!s->chunks || s->length > LONGEST || (s->listed && s->chunks != chunks_of(s->length))) s->listed = false;
    if (!s->listed) s->keep = s->old = false;
    else if (!any || (int16_t)(s->used - s_clock) > 0) s_clock = s->used, any = true;
  }
}

static Slot *find_slot(TileKey key) {
  for (int i = 0; i < s_slot_count; i++) {
    if (s_slots[i].listed && s_slots[i].key == key) return &s_slots[i];
  }
  return NULL;
}

static Page *find_page(TileKey key) {
  for (int i = 0; i < IN_MEMORY; i++) {
    if (s_pages[i].held && s_pages[i].key == key) return &s_pages[i];
  }
  return NULL;
}

static void save_directory(void) {
  for (int r = 0; r * PER_RECORD < s_slot_count; r++) {
    if (!(s_unsaved & 1u << r)) continue;
    int left = s_slot_count - r * PER_RECORD, n = (left < PER_RECORD ? left : PER_RECORD) * sizeof(Slot);
    persist_write_data(KEY_DIRECTORY + r, s_slots + r * PER_RECORD, n);
  }
  s_unsaved = 0;
}

static void unlist(Slot *s) {
  s->listed = s->keep = s->old = false;
  s_unsaved |= record_of(s);
}

// --- Flash

static int flash_used(const Slot *but, bool kept) {
  int sum = 0;
  for (Slot *s = s_slots; s < s_slots + s_slot_count; s++) {
    if (s != but && s->chunks && (s->keep || !kept)) sum += flash_of(s->length);
  }
  return sum;
}

int store_keeps(void) { return s_slot_count * STORE_EACH / 5 * 4; }
int store_room(void) {
  int room = store_keeps() - flash_used(NULL, true);
  return s_full || room < TOO_LITTLE ? 0 : room;
}

// What to write over: what is no longer listed, or else what was used longest ago.
static Slot *victim(const Slot *but) {
  Slot *found = NULL;
  for (Slot *s = s_slots; s < s_slots + s_slot_count; s++) {
    if (s == but || !s->chunks || s->keep) continue;
    if (!s->listed) return s;
    if (!found || (uint16_t)(s_clock - s->used) > (uint16_t)(s_clock - found->used)) found = s;
  }
  return found;
}

static void erase(Slot *s, int from) {
  while (s->chunks > from) persist_delete(record_key(s) + --s->chunks);
  s_unsaved |= record_of(s);
}

static bool write_tile(TileKey key, const uint8_t *data, int length, bool keep) {
  Slot *slot = find_slot(key), *was = NULL;
  int need = flash_of(length), most = s_slot_count * STORE_EACH;
  keep |= slot && slot->keep;
  if (slot && slot->old) {
    // It goes when the new one is in, elsewhere: a power cut would leave half of each under one
    // key. If that will not go in, it stays, and is not to be asked for for ever.
    was = slot;
    was->old = false;
    s_unsaved |= record_of(was);
  }
  if (length > LONGEST || (keep && need > store_keeps() - flash_used(slot, true))) return false;
  if (was) slot = NULL;
  if (!slot && flash_used(NULL, false) + need <= most) {
    for (int i = 0; i < s_slot_count && !slot; i++) {
      if (!s_slots[i].chunks) slot = &s_slots[i];
    }
  }
  if (!slot) slot = victim(was);
  if (!slot) return false;
  unlist(slot);
  while (flash_used(slot, false) + need > most) {
    Slot *s = victim(slot);
    if (!s) return false;
    unlist(s);
    erase(s, 0);
  }
  int chunks = chunks_of(length);
  uint8_t first[VALUE];
  memcpy(first, &key, HEAD);
  memcpy(first + HEAD, data, length < VALUE - HEAD ? length : VALUE - HEAD);
  for (int c = 0; c < chunks; c++) {
    int n = length + HEAD - c * VALUE < VALUE ? length + HEAD - c * VALUE : VALUE;
    if (persist_write_data(record_key(slot) + c, c ? data + c * VALUE - HEAD : first, n) != n) return false;
    if (slot->chunks <= c) slot->chunks = c + 1;
  }
  erase(slot, chunks);
  if (was) unlist(was);
  *slot = (Slot) { .key = key, .listed = true, .keep = keep, .length = length, .chunks = chunks, .used = ++s_clock };
  return true;
}

// The tile from a byte of it to its end. False if flash has something else there.
static bool read_tile(const Slot *s, int from, uint8_t *to) {
  uint8_t chunk[VALUE];
  TileKey key = s->key;
  int end = s->length + HEAD;
  for (int at = (from + HEAD) / VALUE * VALUE; at < end; at += VALUE) {
    int n = end - at < VALUE ? end - at : VALUE, skip = from + HEAD > at ? from + HEAD - at : 0;
    if (persist_read_data(record_key(s) + at / VALUE, chunk, n) != n) return false;
    if (!at && memcmp(chunk, &key, HEAD)) return false;
    memcpy(to, chunk + skip, n - skip);
    to += n - skip;
  }
  return true;
}

// --- Memory

static void write_page(Page *p) {
  p->waiting = false;
  write_tile(p->key, p->data, p->length, false);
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
  Slot *slot = find_slot(key);
  if (!slot) return NULL;
  int from = 0;
  bool good = true;
  if (labels && slot->length >= 2) {
    uint8_t head[HEAD + 2];
    good = persist_read_data(record_key(slot), head, sizeof head) == (int)sizeof head && !memcmp(head, &key, HEAD);
    from = labels_from(head + HEAD, slot->length);
  }
  Page *p = add_page(key, from, slot->length - from);
  if (!p) return NULL;
  // Making room for it can have changed what is where.
  slot = find_slot(key);
  if (!slot || !good || !read_tile(slot, from, p->data)) {
    if (slot) unlist(slot);
    drop(p);
    return NULL;
  }
  s_clock++;
  return p;
}

// What is in use stays in flash too.
static void use(Page *p) {
  p->used = ++s_tick;
  Slot *s = find_slot(p->key);
  if (!s || s->used == s_clock) return;
  s->used = s_clock;
  s_aged |= record_of(s);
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
  return find_slot(key) || (p && !p->from);
}

bool store_fresh(TileKey key) {
  const Page *p = find_page(key);
  const Slot *s = find_slot(key);
  return s && s->old ? p && p->waiting : store_has(key);
}

bool store_kept(TileKey key) {
  const Slot *s = find_slot(key);
  return s && s->keep;
}

bool store_put(TileKey key, const uint8_t *data, int length, bool keep) {
  // What is to be kept goes straight to flash, for it is not what is being looked at.
  if (keep && !write_tile(key, data, length, true)) {
    s_full = true;
    return false;
  }
  Page *p = find_page(key);
  if (p) p->waiting = false, drop(p);
  if (keep) return true;
  p = add_page(key, 0, length);
  if (!p) return write_tile(key, data, length, false);
  memcpy(p->data, data, length);
  p->waiting = true;
  return true;
}

int store_keep(const TileKey *keys, int count) {
  int here = 0, left = store_keeps();
  s_full = false;
  for (Slot *s = s_slots; s < s_slots + s_slot_count; s++) {
    if (!s->keep) continue;
    int i = 0;
    while (i < count && keys[i] != s->key) i++;
    if (i < count) continue;
    s->keep = false;
    s_unsaved |= record_of(s);
  }
  for (int i = 0; i < count; i++) {
    Page *p = find_page(keys[i]);
    if (p && !p->from && (p->waiting || !find_slot(keys[i]))) write_page(p);
    Slot *s = find_slot(keys[i]);
    if (!s) continue;
    left -= flash_of(s->length);
    s_full |= left < 0;
    here += s->keep || left >= 0;
    if (s->keep || left < 0) continue;
    s->keep = true;
    s_unsaved |= record_of(s);
  }
  return here;
}

void store_spare(void) {
  for (Page *p = s_pages; p < s_pages + IN_MEMORY; p++) drop(p);
}

bool store_edition(uint32_t edition) {
  if (!edition || edition == (uint32_t)persist_read_int(KEY_EDITION)) return false;
  // Written first, for what waits is of the last edition.
  store_spare();
  for (Slot *s = s_slots; s < s_slots + s_slot_count; s++) s->old = s->listed;
  s_unsaved = UINT32_MAX;
  s_full = false;
  save_directory();
  // Last, so that no old tile is ever taken for a new one.
  persist_write_int(KEY_EDITION, edition);
  return true;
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
  if (waiting <= 1) save_directory();
  return waiting > 1;
}

void store_close(void) {
  while (store_settle()) {}
  s_unsaved |= s_aged;
  save_directory();
  s_aged = 0;
  store_spare();
  free(s_slots);
  s_slots = NULL;
  s_slot_count = 0;
}
