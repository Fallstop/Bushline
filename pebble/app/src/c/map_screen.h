#pragma once
#include "common/map.h"
#include <stdbool.h>

// The app's first screen: the map, and a panel of figures when there is a walk.

void map_screen_open(void);
void map_screen_close(void);
// Gives back the memory of its picture, until the map is looked at anew.
void map_screen_spare(void);
// Whether the map is being moved, so that slow work can wait.
bool map_screen_moving(void);
// Whether the map was moved away from the walker, and what is in the middle of it if so.
bool map_screen_moved(int32_t *e, int32_t *n);
// Comes back to the map with a place in the middle of it.
void map_screen_show(int32_t e, int32_t n, const char *name);
// Comes back to the map with the walker in the middle.
void map_screen_here(void);
// Comes back to the map for the buttons to move it, along the route if there is one.
void map_screen_look(void);
