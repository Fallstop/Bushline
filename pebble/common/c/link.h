#pragma once
#include "messages.h"
#include <pebble.h>

// Talks with the phone. Both ways a message is a type and a body (docs/formats.md, "Messages"). One is
// sent at a time, and what is waiting is sent again when the phone script comes back. Bushline's own app
// is asked first for what it says it answers, and the script for what the app lacks, and for all when the
// app is not there or falls silent. Such a question is kept until all of its answer is here.
//
// Some questions are for the app alone. They have BY_APP in their type, and never go to the script: if the app
// does not answer them, or no longer, a TELL_SORRY with SORRY_NO_ANSWER comes at once, also from within
// link_send. Whoever asks one forgets it when content with an answer. A LIST or a ROUTE of the app's and one of
// the script's are two questions, and both can be asked at once.
//
// With LINE the script and the app speak to each other. It is passed on here, unseen, when nothing else waits.

typedef enum {
  LINK_AWAY,   // no phone, or nobody on it who answers yet
  LINK_THERE,
} LinkState;

// What the app said has BY_APP in its type, but for tiles, of which it does not matter who gave them.
typedef void (*LinkTake)(uint8_t type, const uint8_t *body, int length);

// `inbox` is the longest body to expect; the phone is told what it became.
// `change` is called when the state does, and when the app is gone.
void link_open(int inbox, LinkTake take, void (*change)(void));
void link_close(void);
LinkState link_state(void);
// Whether the app is asked for this, or will be if it comes as it did last time: a type, or LIST_BIT or ROUTE_BIT
// and more.
bool link_by_app(uint8_t type);
// Whether it is there.
bool link_app(void);
// Asks it once how its walk is, though it is taken to be gone. If it says anything, it is there.
void link_knock(void);

// Queues a message, of LINK_MOST bytes at the most. One of the same type still waiting is replaced.
#define LINK_MOST 231
void link_send(uint8_t type, const void *body, int length);
void link_forget(uint8_t type);
// Whether one waits still, for the phone or for its answer.
bool link_waits(uint8_t type);
// A tile came, named as in the question: a level and two numbers. No question asks for it any more.
#define TILE_NAME 5
void link_came(const uint8_t *tile);
