#pragma once
#include <pebble.h>

// Talks with the phone script. Both ways a message is a type and a body
// (docs/formats.md, "Messages"). One is sent at a time, and what is waiting is
// sent again when the phone script comes back.

typedef enum {
  LINK_AWAY,   // no phone, or no script on it yet
  LINK_THERE,
} LinkState;

typedef void (*LinkTake)(uint8_t type, const uint8_t *body, int length);

// `inbox` is the longest body to expect; the phone is told what it became.
// `change` is called when the state does.
void link_open(int inbox, LinkTake take, void (*change)(void));
void link_close(void);
LinkState link_state(void);

// Queues a message. One of the same type still waiting is replaced.
void link_send(uint8_t type, const void *body, int length);
void link_forget(uint8_t type);
