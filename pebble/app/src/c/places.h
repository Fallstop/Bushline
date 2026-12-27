#pragma once
#include "common/labels.h"
#include "place.h"

// Lists of places, and the card of one.

void places_near(void);  // huts, campsites and shelters, the nearest first
void walks_near(void);
void routes_push(void);  // your own routes and recorded walks
void find_place(void);   // by speaking its name, or by spelling it when that cannot be
void find_spell(const char *begun);  // `begun` are the letters there are already
// Each shows what is known of the place at once, and the rest when the phone answers.
void card_label(const Label *label, int level);  // one touched on the map
void card_show(const Place *place);              // one of a list, or a stop of a route

// For find.c: a list of what is called something like `words`, or, with none, ways to say what.
// `title` goes over it. `spelled`: letter by letter, so one more may follow.
void found_push(const char *words, const char *title, bool spelled);

// "7.35 km NE" from here to a place, or "Here". False, and empty, if either is not known.
bool place_away(const Place *place, char *to, int room);
// "Position 12 min ago" or "Position within 300 m", if one is not to be relied on. False, and empty, if it is.
bool place_doubt(char *to, int room);
#define AWAY_ROOM 32
// Adds to a line that is parted by commas.
void place_join(char *to, int room, const char *more);
// "Closed" or "Alert", or nothing.
const char *place_flag(uint8_t flags);

// A row of a list of places. The one chosen has two lines under the name, and one whole row over it
// and one under it, with the last of these lines only.
#define PLACE_ON 116
#define PLACE_OFF 62
// `by` is how far it is from the chosen row, which is `high`.
void place_row(GContext *ctx, int by, int high, const char *name, const char *first, const char *last, bool warn);

// The last list of huts, kept in flash as the phone sent it. NULL if there is none; free it.
uint8_t *kept_read(int *length, uint32_t *time);
void kept_write(const uint8_t *body, int length);
