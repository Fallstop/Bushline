#pragma once
#include <stdbool.h>
#include <stdint.h>

// Every figure the watch shows, worded as the phone app words it. Each writes to
// `to`, which has `room` bytes (WORDS_ROOM is enough for any), and returns it.
#define WORDS_ROOM 24

char *words_distance(char *to, int room, uint32_t metres);         // "268 m" "7.36 km" "18.8 km"
char *words_distance_coarse(char *to, int room, uint32_t metres);  // rounded down to 10 m, then 50 m: for what changes on the move
char *words_height(char *to, int room, int metres);                // "1,110 m": to 10 m from 100 m up
char *words_climb(char *to, int room, int metres);                 // "1,106 m"
char *words_walk(char *to, int room, int minutes);                 // "10 min" "45 min" "7½ h" "24 h": as a track sign would
char *words_elapsed(char *to, int room, uint32_t seconds);         // "20 s" "42 min" "3 h 5 min"
char *words_age(char *to, int room, uint32_t seconds);             // "45 s ago" "4 min ago" "3 h ago" "2 days ago"
char *words_clock(char *to, int room, int minutes_after_midnight, bool is_24h);  // "14:05" "2:05 pm"
char *words_bearing(char *to, int room, int32_t angle);            // "025° NE", from a clockwise trig angle
const char *words_point(int32_t angle);                            // "NE"

char *words_sheet(char *to, int room, int32_t e, int32_t n);       // "BQ31 487 279", or "" off the sheets
char *words_latitude(char *to, int room, int32_t lat_e5);          // "41.28650° S"
char *words_longitude(char *to, int room, int32_t lon_e5);         // "174.77620° E"
