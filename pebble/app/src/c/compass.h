#pragma once
#include <stdint.h>

// The compass, on its own or pointing at a place. `name` NULL for on its own.
void compass_push(const char *name, int32_t e, int32_t n);
