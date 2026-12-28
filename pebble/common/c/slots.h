#pragma once
#include "store.h"

// The tiles that flash holds, for store.c: each in a slot, and a directory of the slots.

typedef struct {
  uint32_t key : 29, listed : 1, keep : 1, old : 1;  // old: of the last edition of the map
  uint16_t length : 12, chunks : 4;  // of what flash holds, listed or not
  uint16_t used;
} Slot;

void slots_open(int slots);
void slots_close(void);
// Writes what has changed in the directory.
void slots_save(void);
// Every tile is now of the last edition.
void slots_old(void);

Slot *slot_find(TileKey key);
void slot_unlist(Slot *s);
// Part of a tile. False if flash has something else there.
bool slot_read(const Slot *s, int from, int length, uint8_t *to);
bool slot_write(TileKey key, const uint8_t *data, int length, bool keep);
// `loaded`: from flash. What is in use in memory stays in flash too.
void slot_used(TileKey key, bool loaded);

// Holds no others than these.
void slots_let_go(const TileKey *keys, int count);
// Holds this one if it is within the `left` bytes, and takes it off them. Whether it is held.
bool slot_keep(TileKey key, int *left);
