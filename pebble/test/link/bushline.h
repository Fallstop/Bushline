#pragma once
// All of the watch app that has to do with walks, and a phone whose Bushline records one and follows a route.
#define walk_fix walk_take  // sim.h has another
#include "app.h"
// Both have these.
#define s phone_s
#define save phone_save
#include "../../app/src/c/phone.c"
#undef save
#undef phone_open
// What route.c gives is of the machine's own memory.
#undef malloc
#undef calloc
#undef free
#include "../../app/src/c/walk.c"
#undef walk_fix
#include "../sim.h"
#include <sys/mman.h>
#include <sys/wait.h>
#include <unistd.h>

bool daylight_turn_now(void) { return false; }
void map_screen_open(void) {}
static int s_spared;
void map_screen_spare(void) { s_spared++; }
// But for a test that has preview.c.
__attribute__((weak)) void route_show(const uint8_t *body, int length) {}

static char s_said[400];  // everything it said, with a ! after what was urgent
static void say(const char *how) {
  const char *notice = walk_notice();
  strcat(strcat(strcat(s_said, s_said[0] ? ", " : ""), notice ? notice : "a pulse"), how);
}
void vibes_double_pulse(void) { say("!"); }
void vibes_short_pulse(void) { say(""); }
#define SAID(want) do { READS(s_said, want); s_said[0] = 0; } while (0)

// --- Bushline on the phone

static const Side APP = { .there = true, .ack = 45, .ready = 600, .answer = 40, .next = 60,
  .answers = 1u << ASK_PHONE | 1u << (ROUTE_BIT + ROUTE_PHONE) };
#define STARTED 1699990000u
static Told s_walk;
static const char *s_plan;     // the name of its route
static int s_long = 40;        // and its points
static bool s_refuses;         // to do what the watch asks
static bool s_spoilt;          // its route does not open
static bool s_lost;            // or cannot be had

static int route(uint8_t *blob, const char *name) {
  static Line line;
  static uint8_t whole[9000];
  line.count = 0;
  for (int i = 0; i < s_long; i++) line_add(&line, 1500000 + i * 40, 5250000 + (i & 1) * 40, 300);
  int length = route_encode(&line, NULL, 0, NULL, 0, whole), had = 3 + whole[2], n = strlen(name);
  memcpy(blob, whole, 2);
  blob[2] = n;
  memcpy(blob + 3, name, n);
  memcpy(blob + 3 + n, whole + had, length - had);
  return length - had + 3 + n;
}

static void tell_walk(int after) { phone_says(&g_app, after, TELL_PHONE, &s_walk, sizeof s_walk); }

static void hears(uint8_t type, const uint8_t *body, int length) {
  static uint8_t answer[9000];
  uint32_t id = 0;
  if (length >= 5) memcpy(&id, body + 1, 4);
  if (type == ASK_HELLO) {
    tell_walk(g_app.ready + 20);
  } else if (type == ASK_PHONE) {
    SAME(length, 5);
    if (s_refuses && body[0]) return phone_says(&g_app, 20, TELL_SORRY, (uint8_t[]) { type, SORRY_ON_PHONE }, 2);
    if (id && id == s_walk.started && s_walk.state != PHONE_STOPPED) {
      if (body[0] == PHONE_PAUSE) s_walk.state = PHONE_PAUSED;
      if (body[0] == PHONE_CARRY_ON) s_walk.state = PHONE_RECORDS;
      if (body[0] == PHONE_END) s_walk = (Told) { 0 };
    }
    tell_walk(20);
  } else if (type == ASK_ROUTE) {
    CHECK(length == 5, "of %d bytes", length);
    if (body[0] == ROUTE_BACK) return phone_says(&g_app, 20, TELL_ROUTE, body, 5);
    if (s_lost || id != s_walk.route) return phone_says(&g_app, 20, TELL_SORRY, (uint8_t[]) { type, SORRY_GONE }, 2);
    memcpy(answer, body, 5);
    int n = route(answer + 5, s_plan);
    phone_says(&g_app, 20, TELL_ROUTE, answer, 5 + (s_spoilt ? 60 : n));
  }
}

static void records(uint8_t state, uint32_t metres) {
  s_walk.state = state;
  s_walk.started = state ? STARTED : 0;
  s_walk.metres = metres;
}
static void follows(uint32_t id, const char *name) {
  s_walk.route = id;
  s_walk.flags = id != 0;
  s_plan = name;
}

// --- The watch

// Each opening of the app is a process of its own, and has what the last one left in flash.
enum { KEYS = 200 };
static struct { int length; uint8_t bytes[PERSIST_DATA_MAX_LENGTH]; } *s_left;

static void opens(void (*what)(void)) {
  fflush(stdout);
  if (fork()) {
    int status;
    wait(&status);
    s_failed += status != 0;
    return;
  }
  s_failed = 0;
  g_app_hears = hears;
  flash_erase();
  for (int key = 0; key < KEYS; key++) {
    if (s_left[key].length > 0) persist_write_data(key, s_left[key].bytes, s_left[key].length);
  }
  what();
  finish();
  for (int key = 0; key < KEYS; key++) s_left[key].length = persist_read_data(key, s_left[key].bytes, sizeof s_left[key].bytes);
  fflush(stdout);
  _exit(s_failed != 0);
}

static void start(void) {
  phone_open(SCRIPT, APP);
  init();
  run(2000);
}

// The phone does something, and says so.
static void now(void) {
  tell_walk(0);
  run(1000);
}

static const char *followed(void) { return walk_following() ? walk_state()->route->name : ""; }

// A route that the walker picks here, as preview.c has it.
static void pick(const char *name) {
  static uint8_t blob[9000];
  if (!walk_follow(blob, route(blob, name))) abort();
  phone_left();
}

static void minute(void) {
  time_t t = time(NULL);
  on_minute(localtime(&t), 0);
}
