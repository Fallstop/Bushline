#pragma once
#include <stdint.h>

// Memory for a piece of work that ends before any other starts: a tile being
// decoded, or a line of text being drawn.
#define SCRATCH_WORDS 896
extern uint32_t g_scratch[SCRATCH_WORDS];
