#include "places.h"
#include <pebble.h>

// Huts do not move, so an old list of them is still a help with no phone.

#define KEY_KEPT_HEAD 120
#define KEY_KEPT_BODY 121
#define PIECE 256
#define KEPT_MOST (18 * PIECE)

typedef struct {
  uint32_t time;
  uint16_t length;
} Head;

uint8_t *kept_read(int *length, uint32_t *time) {
  Head head;
  if (persist_read_data(KEY_KEPT_HEAD, &head, sizeof head) != sizeof head || head.length > KEPT_MOST) return NULL;
  uint8_t *body = malloc(head.length);
  if (!body) return NULL;
  for (int at = 0; at < head.length; at += PIECE) {
    int n = head.length - at < PIECE ? head.length - at : PIECE;
    if (persist_read_data(KEY_KEPT_BODY + at / PIECE, body + at, n) == n) continue;
    free(body);
    return NULL;
  }
  *length = head.length;
  *time = head.time;
  return body;
}

void kept_write(const uint8_t *body, int length) {
  if (length > KEPT_MOST) return;
  // Without its head a list half written is not read.
  persist_delete(KEY_KEPT_HEAD);
  for (int at = 0; at < length; at += PIECE) {
    int n = length - at < PIECE ? length - at : PIECE;
    if (persist_write_data(KEY_KEPT_BODY + at / PIECE, body + at, n) != n) return;
  }
  Head head = { time(NULL), length };
  persist_write_data(KEY_KEPT_HEAD, &head, sizeof head);
}
