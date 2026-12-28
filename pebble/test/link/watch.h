#pragma once
// A watch that mostly asks for tiles, for the tests of the link. It has all of link.c, whose state it sets back.
#include "../../common/c/link.c"
#include "../check.h"
#include "phone.h"

#define DRAWS (1u << ASK_TILES | 1u << ASK_KEEP)
#define ROUTE(from) (1u << (ROUTE_BIT + (from)))
#define ALONE (1u << ASK_PHONE | ROUTE(ROUTE_PHONE))  // what the app alone is asked, and always answers
#define LIBRARY (1u << ASK_LINE | 1u << (LIST_BIT + LIST_YOURS) | ROUTE(ROUTE_YOURS) | ROUTE(ROUTE_RECORDED))
#define INBOX 4101
static const Side NONE = { .there = false }, SCRIPT = { .there = true, .ack = 30, .ready = 500, .answer = 150, .next = 60 },
  APP = { .there = true, .ack = 45, .ready = 600, .answer = 40, .next = 60, .answers = DRAWS | ALONE };

static int s_ready[2], s_sorry[16], s_took[16], s_changes;
static int s_theirs[16], s_refused[16], s_why;  // of what the app alone is asked
static struct { TileKey key; uint8_t by; int at; } s_tiles[2000];
static int s_count;
static void (*s_raw)(uint8_t type, const uint8_t *body, int length);

static void take(uint8_t type, const uint8_t *body, int length) {
  if (type == TELL_READY || type == (TELL_READY | BY_APP)) {
    s_ready[type != TELL_READY]++;
    return;
  }
  if (type & BY_APP) {
    bool sorry = type == (TELL_SORRY | BY_APP);
    uint8_t about = sorry ? body[0] : type & 0x3f;
    CHECK(about == ASK_PHONE || about == ASK_ROUTE || about == ASK_LIST, "%x is told as the app's", type);
    (sorry ? s_refused : s_theirs)[about]++;
    if (sorry) s_why = body[1];
    link_forget(about | BY_APP);  // as whoever asked it does
    return;
  }
  if (s_raw) {
    s_raw(type, body, length);
    return;
  }
  if (type == TELL_SORRY) {
    s_sorry[body[0]]++;
    return;
  }
  CHECK(type != TELL_LINE, "that was for the app");
  s_took[type & 15]++;
  if (type != TELL_TILES && type != TELL_KEEP) return;
  for (int n; length > 0; body += 7 + n, length -= 7 + n) {
    static uint8_t right[TILE_LONGEST];
    n = body[5] | body[6] << 8;
    TileKey key = tile_key(body[0], body[1] | body[2] << 8, body[3] | body[4] << 8);
    CHECK(n == tile_made(key, body[9], right) && !memcmp(right, body + 7, n), "the wrong tile");
    link_came(body);
    s_tiles[s_count].key = key;
    s_tiles[s_count].at = g_now;
    s_tiles[s_count++].by = n ? body[9] : 0;
  }
}
static void change(void) { s_changes++; }

static void open(Side script, Side app, bool app_was_there) {
  flash_erase();
  if (app_was_there) persist_write_int(KEY_ANSWERS, DRAWS | ALONE);
  phone_open(script, app);
  memset(s_ready, 0, sizeof s_ready);
  memset(s_sorry, 0, sizeof s_sorry);
  memset(s_took, 0, sizeof s_took);
  memset(s_theirs, 0, sizeof s_theirs);
  memset(s_refused, 0, sizeof s_refused);
  s_changes = s_count = 0;
  // The watch's app starts from nothing.
  s_turn = s_sending_turn = s_sending = s_failures[0] = s_failures[1] = s_hellos = s_doubts = 0;
  s_state = LINK_AWAY;
  s_timer = s_silence = NULL;
  link_open(INBOX, take, change);
}

// Asks for some tiles in a row.
static void ask(uint8_t type, int level, int first, int count) {
  uint8_t body[80];
  for (int i = 0; i < count; i++) memcpy(body + i * 5, (uint8_t[]) { level, (first + i) & 255, (first + i) >> 8, 77, 0 }, 5);
  link_send(type, body, count * 5);
}

// How many of them came, how often, and from whom, as two bits.
static int came(int level, int first, int count, int *times, int *by) {
  int here = 0, all = 0, who = 0;
  for (int i = 0; i < count; i++) {
    int before = all;
    for (int k = 0; k < s_count; k++) {
      if (s_tiles[k].key != tile_key(level, first + i, 77)) continue;
      all++;
      who |= s_tiles[k].by;
    }
    here += all > before;
  }
  if (times) *times = all;
  if (by) *by = who;
  return here;
}

// Runs until the question is over. How long that took.
static int over(uint8_t type, int most) {
  int from = g_now;
  while (link_waits(type) && g_now - from < most) run(10);
  CHECK(!link_waits(type), "%d is not over after %d ms", type, most);
  return g_now - from;
}

static void close(const char *what) {
  if (what) printf("%s: ok after %d ms\n", what, g_now);
  link_close();
}
