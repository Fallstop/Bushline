#pragma once
#include <stdint.h>
#include <string.h>

// Bodies as the phone writes them.

typedef struct {
  uint8_t *at, *end;
} Writer;

static inline Writer writer(uint8_t *to, int room) { return (Writer) { to, to + room }; }
static inline void put_raw(Writer *w, const void *from, int n) {
  if (w->end - w->at < n) abort();
  memcpy(w->at, from, n);
  w->at += n;
}
static inline void put_u8(Writer *w, uint8_t v) { put_raw(w, &v, 1); }
static inline void put_i32(Writer *w, int32_t v) { put_raw(w, &v, 4); }
static inline void put_str(Writer *w, const char *text) {
  put_u8(w, strlen(text));
  put_raw(w, text, strlen(text));
}
