#pragma once
#include <stdint.h>

// A class's colours in a two by two cell of pixels, [row * 2 + column], as GColor8.
typedef uint8_t Theme[16][4];

// The same colours as toporender/blood/watchbuild/draw/theme.blood, which says how they were chosen.
extern const Theme THEME_DAY;
// The map as a pale ground for something drawn over it.
extern const Theme THEME_FAINT;
