#pragma once
#include <pebble.h>

// Spots the wearer marked. When there are too many the oldest without a name gives way.

#define MARKS 24
#define MARK_NAME 16

typedef struct {
  int32_t e, n;
  uint32_t time;
  int16_t height;  // or NO_HEIGHT
  char name[MARK_NAME + 2];  // empty until the wearer gives it one
} Mark;  // 32 bytes

void marks_open(void);
int marks_count(void);
const Mark *marks_get(int i);  // the newest first
// Its name, or the day and time of it: "Sat 14:05".
char *marks_name(const Mark *mark, char *to, int room);
// Marks where we are and says so, or why it cannot.
void marks_add(void);
void marks_remove(int i);
void marks_rename(int i, const char *name);
