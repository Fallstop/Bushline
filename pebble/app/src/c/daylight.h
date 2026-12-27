#pragma once
#include <stdbool.h>

// Sunset, dark, and when to turn back.
void daylight_push(void);
// Whether whoever goes on will be back too near dark, or after it.
bool daylight_turn_now(void);
