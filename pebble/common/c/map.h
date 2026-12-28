#pragma once
#include "cells.h"
#include "ink.h"
#include "store.h"
#include "theme.h"

// The ground under the screen. Tiles are decoded once into a picture of what is
// in view, so a move only draws what came into it.

#define LEVELS 8
#define NO_LEVEL -1
#define MAP_TILES 16  // the most a screen can touch

typedef struct {
  int level;      // 0 for 4 m a pixel, to 7 for 512 m
  int32_t x, y;   // pixel of that level in the middle of the screen
  int32_t turn;   // bearing that is up, as a trig angle; 0 is grid north
  int zoom;       // enlarged by so many 256ths, more than 256; or 0
  int top, bottom;  // rows of the screen the map covers
} MapView;

// Metres a pixel.
static inline int map_metres(int level) { return 4 << level; }
int32_t map_x(int level, int32_t e);
int32_t map_y(int level, int32_t n);
int32_t map_east(int level, int32_t x);
int32_t map_north(int level, int32_t y);

// How many blocks of 2 KB the picture needs at most: for the whole screen, and
// for its first 158 rows. Of 230 screens from all over the country, two took all of them.
#define MAP_BLOCKS 12
#define MAP_BLOCKS_ABOVE 9

// False if there is no room. Then nothing but paper is drawn. With room for only
// some of the blocks, shading goes first, and then some ground stays blank.
bool map_open(uint32_t priors_resource, int blocks);
void map_close(void);
// Gives back the memory that this picture has no use for. The next one takes it again.
void map_spare(void);

typedef enum {
  MAP_DONE,     // all that can be drawn is
  MAP_MORE,     // call again
  MAP_WAITING,  // tiles are missing, and what was there before is shown instead
} MapState;

// Draws up to `tiles` tiles into the picture. After a change of level the last
// picture stays, scaled, until every tile is here or `now` is set.
MapState map_fill(const MapView *view, int tiles, bool now);
// The tiles in view, the nearest to its middle first, and those of them to ask for: the
// store lacks them, or has them from an older map.
int map_tiles(const MapView *view, TileKey keys[MAP_TILES]);
int map_missing(const MapView *view, TileKey keys[MAP_TILES]);
// The picture is of an older map: each part of it stays until its new tile is here.
void map_old(void);

// A cell of the picture, by its place on the ground of that level.
CellLook map_cell(int level, int32_t col, int32_t row);
// What it writes beside the disc is of no matter.
void map_draw(const Ink *ink, const MapView *view, const Theme theme);

// Where a place is on the screen. It can be far outside.
void map_point(const MapView *view, int32_t e, int32_t n, int32_t *x, int32_t *y);
// The place under a pixel of the screen.
void map_place(const MapView *view, int x, int y, int32_t *e, int32_t *n);
