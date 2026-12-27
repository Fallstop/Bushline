// The app's marks.c: what is kept, what gives way, and what is no place to mark.
#include "check.h"
#include "pebble.h"
#pragma GCC diagnostic ignored "-Wunused-parameter"
#undef malloc
#undef free

static time_t s_now = 1700000000;
static const char *s_said;
static bool persist_exists(uint32_t key) {
  uint8_t byte;
  return persist_read_data(key, &byte, 1) >= 0;
}
static bool clock_is_24h_style(void) { return true; }

#define time(to) s_now
#include "../app/src/c/marks.c"
#include "../app/src/c/when.c"

Here g_here;
bool here_known(void) { return g_here.fix.time && g_here.fix.e; }
bool here_stale(void) { return s_now - g_here.fix.time > 90; }
void walk_say(const char *text, bool urgent) { s_said = text; }
static int32_t s_moved;
bool map_screen_moved(int32_t *e, int32_t *n) {
  if (s_moved) *e = *n = s_moved;
  return s_moved;
}

static void mark(int32_t e) {
  s_now += 60;
  g_here.fix = (Fix) { .e = e, .n = 5000000, .time = s_now, .accuracy = 10 };
  marks_add();
}

static void reopen(int count) {
  free(s_marks);
  s_marks = NULL;
  s_count = 0;
  marks_open();
  SAME(marks_count(), count);
}

int main(void) {
  printf("marks\n");
  flash_erase();
  reopen(0);
  for (int i = 1; i <= MARKS; i++) {
    mark(1000000 + i);
    READS(s_said, "Marked");
    if (i % 5 == 0 || i % 8 == 0) reopen(i);
    for (int k = 0; k < i; k++) SAME(marks_get(k)->e, 1000000 + i - k);
  }
  // The oldest without a name gives way, and one with a name never does.
  for (int i = 0; i < MARKS; i++) if (i != 9) marks_rename(i, "Car");
  int32_t oldest = marks_get(MARKS - 1)->e, plain = marks_get(9)->e;
  mark(1100000);
  READS(s_said, "Marked, oldest is gone");
  SAME(marks_get(MARKS - 1)->e, oldest);
  for (int i = 0; i < MARKS; i++) CHECK(marks_get(i)->e != plain, "%d is still there", i);
  marks_rename(0, "Camp");
  mark(1200000);
  READS(s_said, "No room: remove a mark");
  SAME(marks_get(0)->e, 1100000);
  reopen(MARKS);
  // One fewer than fills a record: what the last one held must not come back.
  while (marks_count() > 8) marks_remove(3);
  reopen(8);
  marks_remove(0);
  reopen(7);

  s_now += 600;
  marks_add();
  READS(s_said, "Too old to mark");
  g_here.fix.time = s_now;
  g_here.fix.accuracy = 500;
  marks_add();
  READS(s_said, "Too rough to mark");
  g_here.fix.e = 0;
  marks_add();
  READS(s_said, "Cannot mark here");
  reopen(7);
  // A map that was moved is marked at its cross, wherever we are.
  s_moved = 1500000;
  marks_add();
  READS(s_said, "Marked");
  SAME(marks_get(0)->e, s_moved);
  SAME(marks_get(0)->height, NO_HEIGHT);
  reopen(8);
  free(s_marks);
  return DONE();
}
