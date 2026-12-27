#pragma once
#include "map_look.h"
#include <pebble.h>

// The figures under the map while there is a walk.

#define PANEL_TOP 158

bool panel_shown(void);
void panel_draw(GContext *ctx, const Look *look);
