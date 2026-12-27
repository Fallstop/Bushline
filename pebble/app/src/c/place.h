#pragma once
#include "bytes.h"

// A hut, campsite, shelter, walk or route, as the phone lists it (docs/formats.md).
typedef struct {
  uint32_t id;
  int32_t e, n;
  int16_t height;  // or NO_HEIGHT
  uint8_t kind;    // a LABEL_ kind, or a KIND_
  uint8_t flags;   // PLACE_
  char name[44];
  char note[60];
} Place;  // 120 bytes

static inline bool read_place(Reader *r, Place *p) {
  p->id = read_u32(r);
  p->kind = read_u8(r);
  p->flags = read_u8(r);
  p->e = read_i32(r);
  p->n = read_i32(r);
  p->height = read_i16(r);
  read_str(r, p->name, sizeof p->name);
  read_str(r, p->note, sizeof p->note);
  return !r->bad;
}
