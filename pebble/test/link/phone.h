#pragma once
// A phone with a script and, perhaps, Bushline's app, for the watch's link to talk to. Both hear every message
// and both acknowledge it, and the watch goes by the first word of the two, as PebbleOS does. Time is made up.
#include "../../common/c/store.h"
#include <pebble.h>

typedef struct {
  bool there;       // the phone has it
  bool dead;        // for now. If it is the app the phone says no for it, and if it is the script nobody does
  bool mute;        // it acknowledges, and answers nothing
  bool shy;         // says that it is ready only when it hears something
  int ack, ready, answer, next;  // ms to each of these, and from one message of an answer to the next
  uint32_t answers; // of the app: the questions that it says it answers
  uint32_t lacks;   // the levels of the map that it cannot give, a bit for each
  bool half;        // it lacks only every other tile of those
  int asked[16];    // how often it was, by type
  int tiles;        // that it gave
} Side;
extern Side g_script, g_app;
enum { BY_SCRIPT = 1, BY_THE_APP };  // who made a tile, which its third byte tells

// Has the app do something else with what it alone is asked than send it back. It hears an ASK_HELLO when it says
// that it is ready. The same for the script, but for tiles.
extern void (*g_app_hears)(uint8_t type, const uint8_t *body, int length);
extern void (*g_script_hears)(uint8_t type, const uint8_t *body, int length);

extern int g_now;
void run(int ms);
// The watch's app opens beside this phone, at the time 0.
void phone_open(Side script, Side app);
void phone_connect(bool connected);
void phone_dies(Side *side);
void phone_starts(Side *side);
// Has it say something, or say again that it is ready.
void phone_says(Side *side, int after, uint8_t type, const void *body, int length);
void phone_ready(Side *side, int after);

// What the watch sent last.
typedef struct { uint8_t type, body[256]; int length; } Sent;
extern Sent g_sent;

// The bytes of a message that the phone's app has in its tests too, which are to be of this type. How many they are.
int phone_golden(const char *name, uint8_t type, uint8_t *to);

// A tile as either makes it, and how long it is. Some are open sea.
int tile_made(TileKey key, uint8_t by, uint8_t *to);
#define TILE_LONGEST 1400
