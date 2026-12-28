#pragma once
#include "common/geo.h"
#include "common/link.h"
#include "common/messages.h"
#include <pebble.h>

// What every screen shares: where we are, and news of what has changed.

// Keys of what is kept in flash. The link and the tiles have theirs in common/c, from 97 up.
enum {
  KEY_HERE = 1,
  KEY_SETTINGS,
  KEY_FOLLOW,          // the follow's memory
  KEY_RECORDING,       // whether a recording goes on, and if it is paused
  KEY_MARKS,
  KEY_KEPT,            // areas kept for use with no signal
  KEY_PHONE,           // what is known of the phone's walk and its route
  KEY_ROUTE = 20,      // the followed route, in 256 byte pieces, to 35
  KEY_TRACK = 40,      // the recording's slots, to 66
  KEY_ENDED = 140,     // walks that ended, until the phone knows
};

// As the phone sends it.
typedef struct {
  Fix fix;  // time 0: never had one; east 0: off the map
  uint16_t speed;   // cm a second, 0xffff unknown
  uint16_t course;  // from true north, 65536 to the turn, 0xffff unknown
  int32_t lat_e5, lon_e5;
} Here;  // 28 bytes

extern Here g_here;
extern uint8_t g_trouble;  // a SORRY_ reason there is no new position, or 0

// Whether there is a place on the map to speak of.
bool here_known(void);
// Seconds since the fix.
int here_age(void);
// Too old to say "here" of.
#define STALE 90  // seconds
bool here_stale(void);
// Too poor to walk by: no route is followed and no walk recorded by such a one.
bool here_rough(void);
// Which of these it is: "4 min ago" or "within 300 m". False, and empty, for neither.
bool here_doubt(char *to, int room);
// "2.05 km NE", from here to a place, if here is known.
char *here_to(char *to, int room, int32_t e, int32_t n);
// The bearing we move along, from grid north, or -1 when standing still.
int32_t here_course(void);

typedef enum {
  EVENT_FIX,      // a new position, or trouble getting one
  EVENT_LINK,     // the phone came or went
  EVENT_TILES,    // tiles came, or will not
  EVENT_MINUTE,
  EVENT_WALK,     // following or recording started, stopped or changed
  EVENT_MESSAGE,  // any other message from the phone
} EventKind;

typedef struct {
  EventKind kind;
  uint8_t type;  // of the message
  const uint8_t *body;
  int length;
} Event;

typedef void (*Listener)(void *context, const Event *event);

// A screen listens while it is on show. Each `context` once.
void app_listen(Listener listener, void *context);
void app_unlisten(void *context);
void app_tell(EventKind kind);

// The wearer did something, so positions come fast for a while.
void app_poke(void);
// Whether that was lately, or the light is on.
bool app_awake(void);

// Has the phone look for the best position it can get, until told that it is wanted
// no more. It stops by itself once it has a good one, and then says nothing.
void app_look_hard(bool wanted);

typedef struct {
  uint8_t heading_up;
  uint8_t quiet;      // no buzz for stops reached
  uint8_t level;      // of the map, from 1; 0 for never set
  uint8_t taught;     // how often the map has said what holding a button does
} Settings;

extern Settings g_settings;
void settings_save(void);
