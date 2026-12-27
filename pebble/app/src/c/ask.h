#pragma once
#include <stdbool.h>
#include <stdint.h>

// A question to the phone that a screen waits on. It always ends: with an
// answer, or with a word on why there is none.

// `trouble` is NULL with an answer, or else what to tell the wearer. The body
// is good only during the call.
typedef void (*AskDone)(void *context, const uint8_t *body, int length, const char *trouble);

// One question of a type at a time: a new one takes the place of the last.
void ask(uint8_t type, const void *body, int length, AskDone done, void *context);
// Call this when the screen closes: nothing more is told to `context`.
void ask_cancel(void *context);

// For app.c.
bool ask_take(uint8_t type, const uint8_t *body, int length);
