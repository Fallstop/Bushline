#pragma once
#include <stdbool.h>
#include <stdint.h>
#include <string.h>

// Reading and writing message bodies. A read past the end gives 0 and sets `bad`.

typedef struct {
  const uint8_t *at, *end;
  bool bad;
} Reader;

static inline Reader reader(const uint8_t *body, int length) { return (Reader) { body, body + length, false }; }
static inline int reader_left(const Reader *r) { return r->end - r->at; }

static inline void read_raw(Reader *r, void *to, int n) {
  if (reader_left(r) < n) {
    r->bad = true;
    r->at = r->end;
    memset(to, 0, n);
    return;
  }
  memcpy(to, r->at, n);
  r->at += n;
}
static inline uint8_t read_u8(Reader *r) { uint8_t v; read_raw(r, &v, 1); return v; }
static inline uint16_t read_u16(Reader *r) { uint16_t v; read_raw(r, &v, 2); return v; }
static inline int16_t read_i16(Reader *r) { int16_t v; read_raw(r, &v, 2); return v; }
static inline uint32_t read_u32(Reader *r) { uint32_t v; read_raw(r, &v, 4); return v; }
static inline int32_t read_i32(Reader *r) { int32_t v; read_raw(r, &v, 4); return v; }

// Text of `n` bytes, cut to what `to` has room for at the start of a character.
static inline void read_text(Reader *r, int n, char *to, int room) {
  if (reader_left(r) < n) {
    r->bad = true;
    n = reader_left(r);
  }
  int take = n < room ? n : room - 1;
  while (take > 0 && take < n && (r->at[take] & 0xc0) == 0x80) take--;
  memcpy(to, r->at, take);
  to[take] = 0;
  r->at += n;
}
static inline void read_str(Reader *r, char *to, int room) { read_text(r, read_u8(r), to, room); }

typedef struct {
  uint8_t *at, *end;
} Writer;

static inline Writer writer(uint8_t *to, int room) { return (Writer) { to, to + room }; }
static inline void put_raw(Writer *w, const void *from, int n) {
  if (w->end - w->at < n) return;
  memcpy(w->at, from, n);
  w->at += n;
}
static inline void put_u8(Writer *w, uint8_t v) { put_raw(w, &v, 1); }
static inline void put_i32(Writer *w, int32_t v) { put_raw(w, &v, 4); }
static inline void put_str(Writer *w, const char *text) {
  int n = strlen(text);
  if (n > 255) n = 255;
  put_u8(w, n);
  put_raw(w, text, n);
}
