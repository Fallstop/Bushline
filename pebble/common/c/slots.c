#include "slots.h"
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
#define KEY_DIRECTORY 100
#define KEY_TILES 1000
#define TOO_LITTLE 2000  // to be worth filling: a large tile
#define PER_RECORD ((int)(VALUE / sizeof(Slot)))

static Slot *s_slots;
static int s_slot_count;
static uint32_t s_unsaved, s_aged;  // directory records that differ from flash, and those that do only in `used`
static bool s_full;                 // a tile to keep did not fit
static uint16_t s_clock;            // of loads

static int chunks_of(int length) { return (length + HEAD + VALUE - 1) / VALUE; }
static int flash_of(int length) { return length + HEAD + chunks_of(length) * RECORD_HEAD; }
static int record_key(const Slot *s) { return KEY_TILES + (s - s_slots) * CHUNKS; }
static uint32_t record_of(const Slot *s) { return 1u << ((s - s_slots) / PER_RECORD); }

void slots_open(int slots) {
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

Slot *slot_find(TileKey key) {
  for (int i = 0; i < s_slot_count; i++) {
    if (s_slots[i].listed && s_slots[i].key == key) return &s_slots[i];
  }
  return NULL;
}

void slots_save(void) {
  for (int r = 0; r * PER_RECORD < s_slot_count; r++) {
    if (!(s_unsaved & 1u << r)) continue;
    int left = s_slot_count - r * PER_RECORD, n = (left < PER_RECORD ? left : PER_RECORD) * sizeof(Slot);
    persist_write_data(KEY_DIRECTORY + r, s_slots + r * PER_RECORD, n);
  }
  s_unsaved = 0;
}

void slot_unlist(Slot *s) {
  s->listed = s->keep = s->old = false;
  s_unsaved |= record_of(s);
}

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

static bool put(TileKey key, const uint8_t *data, int length, bool keep) {
  Slot *slot = slot_find(key), *was = NULL;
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
  slot_unlist(slot);
  while (flash_used(slot, false) + need > most) {
    Slot *s = victim(slot);
    if (!s) return false;
    slot_unlist(s);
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
  if (was) slot_unlist(was);
  *slot = (Slot) { .key = key, .listed = true, .keep = keep, .length = length, .chunks = chunks, .used = ++s_clock };
  return true;
}

bool slot_write(TileKey key, const uint8_t *data, int length, bool keep) {
  bool in = put(key, data, length, keep);
  s_full |= keep && !in;
  return in;
}

bool slot_read(const Slot *s, int from, int length, uint8_t *to) {
  uint8_t chunk[VALUE];
  TileKey key = s->key;
  int end = from + length + HEAD;
  for (int at = (from + HEAD) / VALUE * VALUE; at < end; at += VALUE) {
    int n = end - at < VALUE ? end - at : VALUE, skip = from + HEAD > at ? from + HEAD - at : 0;
    if (persist_read_data(record_key(s) + at / VALUE, chunk, n) != n) return false;
    if (!at && memcmp(chunk, &key, HEAD)) return false;
    memcpy(to, chunk + skip, n - skip);
    to += n - skip;
  }
  return true;
}

void slot_used(TileKey key, bool loaded) {
  Slot *s = slot_find(key);
  s_clock += loaded;
  if (!s || s->used == s_clock) return;
  s->used = s_clock;
  s_aged |= record_of(s);
}

// --- What is kept

bool store_kept(TileKey key) {
  const Slot *s = slot_find(key);
  return s && s->keep;
}

void slots_let_go(const TileKey *keys, int count) {
  s_full = false;
  for (Slot *s = s_slots; s < s_slots + s_slot_count; s++) {
    if (!s->keep) continue;
    int i = 0;
    while (i < count && keys[i] != s->key) i++;
    if (i < count) continue;
    s->keep = false;
    s_unsaved |= record_of(s);
  }
}

bool slot_keep(TileKey key, int *left) {
  Slot *s = slot_find(key);
  if (!s) return false;
  *left -= flash_of(s->length);
  s_full |= *left < 0;
  if (!s->keep && *left >= 0) {
    s->keep = true;
    s_unsaved |= record_of(s);
  }
  return s->keep;
}

void slots_old(void) {
  for (Slot *s = s_slots; s < s_slots + s_slot_count; s++) s->old = s->listed;
  s_unsaved = UINT32_MAX;
  s_full = false;
  slots_save();
}

void slots_close(void) {
  s_unsaved |= s_aged;
  slots_save();
  s_aged = 0;
  free(s_slots);
  s_slots = NULL;
  s_slot_count = 0;
}
