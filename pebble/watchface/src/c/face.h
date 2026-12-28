#pragma once
#include "common/geo.h"
#include "common/map.h"

typedef enum { LAYOUT_FADED, LAYOUT_RULED, LAYOUT_HANDS, LAYOUT_TOPO_STACKED, LAYOUT_TOPO_TALL, LAYOUT_WHITE_STACKED, LAYOUT_WHITE_TALL } Layout;
typedef enum { LINE_PLACE, LINE_HEIGHT, LINE_GRID, LINE_SUN, LINE_STEPS, LINE_NONE } Line;

// What the wearer chose, as the phone sends it.
typedef struct {
  uint8_t layout, level, line;  // no line with LAYOUT_TOPO_STACKED or those after it
  uint8_t often;  // minutes between fixes while walking
} Settings;

typedef struct {
  Fix fix;  // time 0: never had one; east 0: outside New Zealand
  int32_t lat_e5, lon_e5;
} Place;

// What the face shows. main.c keeps it.
typedef struct {
  Settings settings;
  Place place;
  const char *trouble;  // why there is no place, or no new one, or NULL
  bool old;             // the wearer has likely moved since
  int visible;          // rows not covered by Quick View
  int32_t steps;        // today, or NO_STEPS
} Face;

void face_open(void);
void face_close(void);
// Whether a fix is from cell towers, and can be in the wrong valley.
static inline bool face_rough(const Fix *fix) { return fix->accuracy > 250; }
// The part of the map a place needs. False if there is no map of it.
bool face_view(const Face *face, const Place *place, MapView *view);
// How far apart the contours of its own are that this layout wants for a view, and lacks. 0 if it does not.
int face_contours(const Face *face, const MapView *view);
// `all`: more than the minute has changed. If not, only what tells the time is drawn again.
void face_draw(GContext *ctx, const Face *face, bool all);
