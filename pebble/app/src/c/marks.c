#include "marks.h"
#include "app.h"
#include "bytes.h"
#include "map_screen.h"
#include "walk.h"
#include "when.h"

#define PER_RECORD 8
#define ROUGH 100  // metres of accuracy: a worse position would not bring one back
#define FULL "No room: remove a mark"
#define SIZE (PER_RECORD * sizeof(Mark))

static Mark *s_marks;  // the newest first, and what is over of the last record with no time
static int s_count;

_Static_assert(sizeof(Mark) == 32, "eight marks to a record");

static int record(int i) { return KEY_MARKS * 1000 + i; }

static bool save(void) {
  bool kept = true;
  for (int i = 0; i * PER_RECORD < MARKS; i++) {
    if (i * PER_RECORD >= s_count) persist_delete(record(i));
    else if (persist_write_data(record(i), s_marks + i * PER_RECORD, SIZE) != SIZE) kept = false;
  }
  return kept;
}

// Room for one more. Few people have many, so it is taken a record at a time.
static bool grow(void) {
  if (s_count % PER_RECORD) return true;
  Mark *more = realloc(s_marks, s_count * sizeof(Mark) + SIZE);
  if (!more) return false;
  s_marks = more;
  memset(s_marks + s_count, 0, SIZE);
  return true;
}

void marks_open(void) {
  for (int i = 0; i * PER_RECORD == s_count && persist_exists(record(i)) && grow(); i++) {
    persist_read_data(record(i), s_marks + s_count, SIZE);
    for (int k = 0; k < PER_RECORD && s_marks[s_count].time; k++) s_count++;
  }
}

int marks_count(void) { return s_count; }
const Mark *marks_get(int i) { return &s_marks[i]; }

char *marks_name(const Mark *mark, char *to, int room) {
  if (mark->name[0]) {
    snprintf(to, room, "%s", mark->name);
    return to;
  }
  time_t then = mark->time;
  struct tm *t = localtime(&then);
  int n = strftime(to, room, "%a ", t);
  when_clock(to + n, room - n, then);
  return to;
}

static void take_out(int i) {
  memmove(s_marks + i, s_marks + i + 1, (--s_count - i) * sizeof(Mark));
  s_marks[s_count].time = 0;
}

void marks_add(void) {
  const char *said = "Marked", *trouble = NULL;
  Mark mark = { .e = g_here.fix.e, .n = g_here.fix.n, .time = time(NULL), .height = g_here.fix.height };
  if (map_screen_moved(&mark.e, &mark.n)) mark.height = NO_HEIGHT;
  else if (!here_known()) trouble = "Cannot mark here";
  else if (here_stale()) trouble = "Too old to mark";
  else if (g_here.fix.accuracy > ROUGH) trouble = "Too rough to mark";
  if (!trouble && s_count == MARKS) {
    int i = MARKS - 1;
    while (i && s_marks[i].name[0]) i--;
    if (i) take_out(i);
    else trouble = FULL;
    said = "Marked, oldest is gone";
  }
  if (!trouble && !grow()) trouble = FULL;
  if (trouble) {
    walk_say(trouble, true);
    return;
  }
  memmove(s_marks + 1, s_marks, s_count++ * sizeof(Mark));
  s_marks[0] = mark;
  bool kept = save();
  walk_say(kept ? said : "Watch full: stay in app", !kept);
}

void marks_remove(int i) {
  take_out(i);
  save();
}

void marks_rename(int i, const char *name) {
  Reader from = reader((const uint8_t *)name, strlen(name));
  read_text(&from, strlen(name), s_marks[i].name, sizeof s_marks[i].name);
  save();
}
