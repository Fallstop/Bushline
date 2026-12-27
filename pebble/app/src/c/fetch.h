#pragma once
#include "common/map.h"

// Asks the phone for the tiles of the map on screen. A request takes the place of
// the one before it, so each asks for all that is missing.

void fetch_view(const MapView *view);
// Whether tiles for the screen are on their way.
bool fetch_busy(void);
// A tile came.
void fetch_came(TileKey key);
// The phone could not get them.
void fetch_failed(void);
// The phone came or went: ask again when next wanted.
void fetch_reset(void);
// There is no map to show in the middle, and it will not soon come.
extern bool g_no_tiles;
// The last tiles asked for did not come, and none are likely to.
bool fetch_failing(void);

// Sends `count` keys, AT_ONCE at the most, as a request of a type.
#define AT_ONCE 16
void fetch_send(uint8_t type, const TileKey *keys, int count);
