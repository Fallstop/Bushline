#pragma once
#include "common/words.h"
#include <pebble.h>

#define A_DAY (14 * 3600)  // seconds of walking: when more are left, a time of day says nothing

// The time of day it is at `then`, on the wearer's clock.
char *when_clock(char *to, int room, time_t then);
// The same with no "am" or "pm", for where there is no room and no doubt.
char *when_bare(char *to, int room, time_t then);
