#include "when.h"

char *when_clock(char *to, int room, time_t then) {
  struct tm *t = localtime(&then);
  return words_clock(to, room, t->tm_hour * 60 + t->tm_min, clock_is_24h_style());
}

char *when_bare(char *to, int room, time_t then) {
  char *half = strchr(when_clock(to, room, then), ' ');
  if (half) *half = 0;
  return to;
}
