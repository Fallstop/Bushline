// What the script and Bushline's app say to each other through the watch: it passes that on as it is, and only when
// it has nothing of its own to say or to wait for.
#include "link/watch.h"

static struct { uint8_t body[256]; int length, times; } s_heard[2];  // by the script, and by the app
static void hears(int who, uint8_t type, const uint8_t *body, int length) {
  if (type == ASK_HELLO) return;
  if (type != ASK_LINE) return phone_says(who ? &g_app : &g_script, 20, type | 0x80, body, length);
  memcpy(s_heard[who].body, body, length);
  s_heard[who].length = length;
  s_heard[who].times++;
}
static void script_hears(uint8_t type, const uint8_t *body, int length) { hears(0, type, body, length); }
static void app_hears(uint8_t type, const uint8_t *body, int length) { hears(1, type, body, length); }

static void begin(void) {
  Side app = APP;
  app.answers |= LIBRARY;
  g_script_hears = script_hears;
  g_app_hears = app_hears;
  memset(s_heard, 0, sizeof s_heard);
  open(SCRIPT, app, true);
  run(1500);
}

// Has one of them say this much, and tells how often the other heard something of it before long.
static int say(int who, const void *body, int length) {
  int was = s_heard[!who].times;
  phone_says(who ? &g_app : &g_script, 0, TELL_LINE, body, length);
  run(200);
  return s_heard[!who].times - was;
}

static void as_it_is(void) {
  begin();
  uint8_t golden[64];
  int length = phone_golden("Bushline asks the script for a piece", TELL_LINE | BY_APP, golden);
  SAME(say(1, golden, length), 1);
  CHECK(s_heard[0].length == length && !memcmp(s_heard[0].body, golden, length) && g_sent.type == ASK_LINE, "to the script");
  length = phone_golden("the script offers one walk", TELL_LINE, golden);
  SAME(say(0, golden, length), 1);
  CHECK(s_heard[1].length == length && !memcmp(s_heard[1].body, golden, length) && g_sent.type == (ASK_LINE | BY_APP), "to the app");
  static uint8_t longest[LINK_MOST + 1] = { 1 };
  SAME(say(0, longest, LINK_MOST), 1);
  SAME(s_heard[1].length, LINK_MOST);
  SAME(say(0, longest, LINK_MOST + 1), 0);
  // No answer to that is owed, so nobody is taken for silent.
  g_app.mute = true;
  run(SILENT + 1000);
  CHECK(link_app() && !s_sorry[ASK_LINE], "it is still there");
  close("lines as they are");
}

static void not_now(void) {
  static const uint8_t PIECE[] = { 1, 2, 3, 4, 5, 6 };
  begin();
  // Something waits: tiles to come, a list, or what is on its way at this moment.
  g_app.next = 400;
  ask(ASK_KEEP, 2, 0, 16);
  run(100);
  CHECK(!say(0, PIECE, 6) && !say(1, PIECE, 6) && link_waits(ASK_KEEP), "not while tiles are to come");
  over(ASK_KEEP, 9000);
  SAME(came(2, 0, 16, NULL, NULL), 16);
  link_send(ASK_LIST, "a", 1);
  phone_says(&g_script, 0, TELL_LINE, PIECE, 6);
  run(1);
  CHECK(s_sending == ASK_LIST, "the list is on its way");
  over(ASK_LIST, 1000);
  run(200);
  SAME(s_heard[1].times, 0);
  phone_says(&g_script, 0, TELL_LINE, PIECE, 6);
  phone_says(&g_app, 1, TELL_LINE, PIECE, 6);
  run(200);
  CHECK(s_heard[1].times == 1 && !s_heard[0].times, "one at a time");

  // Tiles are asked for while one is on its way. They wait for that alone.
  phone_says(&g_script, 0, TELL_LINE, PIECE, 6);
  run(1);
  ask(ASK_TILES, 2, 100, 8);
  int took = over(ASK_TILES, 1000);
  ask(ASK_TILES, 2, 200, 8);
  int alone = over(ASK_TILES, 1000);
  printf("  8 tiles after %d ms, and with a line on its way after %d\n", alone, took);
  CHECK(took <= alone + 20 + SCRIPT.ack + 10 && came(2, 100, 8, NULL, NULL) == 8, "%d and %d ms", took, alone);

  g_app.answers &= ~(1u << ASK_LINE);
  phone_ready(&g_app, 0);
  run(1);
  CHECK(!say(0, PIECE, 6) && !say(1, PIECE, 6), "not with an app that does not speak so");
  close("lines when there is time");
}

static void one_goes(void) {
  static const uint8_t PIECE[] = { 1, 2, 3, 4, 5, 6 };
  begin();
  phone_dies(&g_app);
  g_app.ack = 10;
  // The system says each time that nobody took it. Nothing is said twice.
  for (int i = 0; i < 3; i++) SAME(say(0, PIECE, 6), 0);
  SAME(s_sending, 0);
  run(5000);
  int turn = g_sent.type;
  ask(ASK_TILES, 2, 0, 8);
  over(ASK_TILES, 3000);
  CHECK(came(2, 0, 8, NULL, NULL) == 8 && turn != ASK_TILES, "the script gives the tiles");
  phone_starts(&g_app);
  run(1000);
  SAME(say(0, PIECE, 6), 1);
  // The phone goes out of reach with one on its way.
  phone_says(&g_script, 0, TELL_LINE, PIECE, 6);
  run(1);
  phone_connect(false);
  run(500);
  phone_connect(true);
  phone_ready(&g_script, 100);
  phone_ready(&g_app, 100);
  run(500);
  SAME(say(0, PIECE, 6), 1);
  SAME(say(1, PIECE, 6), 1);
  close("lines when one goes");
}

// Bushline has died, and the script talks on: of where the watch is, and what it still wants to say to Bushline. The
// watch sees all the same that nobody takes what Bushline is asked for.
static void one_goes_unseen(void) {
  static const uint8_t PIECE[] = { 1, 2, 3, 4, 5, 6 };
  begin();
  phone_dies(&g_app);
  g_app.ack = 10;
  for (int i = 0; i < 20; i++) phone_says(&g_script, i * 500, i % 2 ? TELL_LINE : ASK_WHERE | 0x80, PIECE, 6);
  ask(ASK_TILES, 2, 0, 8);
  int took = over(ASK_TILES, 20000);
  CHECK(took < 3000 && came(2, 0, 8, NULL, NULL) == 8, "the script's tiles after %d ms", took);
  close("lines to nobody");
}

// 18 kB as the two do it: four pieces for each request, and each piece when the last is on its way. A map is drawn
// meanwhile.
static int s_at, s_from, s_pieces;
#define WHOLE 18000
static void piece(void) {
  static uint8_t body[209] = { 1 };
  if (s_pieces-- <= 0 || s_from >= WHOLE) return;
  memcpy(body + 5, &s_from, 4);
  s_from += 200;
  phone_says(&g_script, 5, TELL_LINE, body, 209);
}
static void request(void) {
  uint8_t body[10] = { 1 };
  memcpy(body + 5, &s_at, 4);
  body[9] = 4;
  phone_says(&g_app, 5, TELL_LINE, body, 10);
}
static void script_sends(uint8_t type, const uint8_t *body, int length) {
  if (type != ASK_LINE) return hears(0, type, body, length);
  memcpy(&s_from, body + 5, 4);
  s_pieces = body[9];
  piece();
}
static int s_wanted;
static void app_takes(uint8_t type, const uint8_t *body, int length) {
  if (type != ASK_LINE) return hears(1, type, body, length);
  int from;
  memcpy(&from, body + 5, 4);
  if (from != s_at) return;
  s_at += 200;
  if (s_at >= WHOLE) return;
  if (s_at >= s_wanted) s_wanted = s_at + 800, request();
  else piece();  // the script hears that the watch passed it on
}
static void a_walk(void) {
  for (int maps = 0; maps < 2; maps++) {
    begin();
    g_script_hears = script_sends;
    g_app_hears = app_takes;
    g_script.ack = g_app.ack = 5;  // each word is taken before there is one on it
    g_script.answer = g_app.answer = 10;
    s_at = 0, s_wanted = 800;
    int from = g_now, still = 0, was = 0, slowest = 0, asked = 0;
    request();
    while (s_at < WHOLE && g_now - from < 120000) {
      if (maps && (g_now - from) % 2000 == 0) {
        ask(ASK_TILES, 3, asked++ * 8, 8);
        int took = over(ASK_TILES, 3000);
        if (took > slowest) slowest = took;
      }
      run(10);
      // Whoever wants something says so again.
      still = s_at == was ? still + 10 : 0;
      was = s_at;
      if (still >= 1000) still = 0, s_wanted = s_at + 800, request();
    }
    CHECK(s_at >= WHOLE, "%d bytes", s_at);
    printf("  18 kB after %d ms%s", g_now - from, maps ? "" : "\n");
    if (maps) printf(" beside %d maps of 8 tiles, the slowest after %d ms\n", asked, slowest);
    SAME(came(3, 0, asked * 8, NULL, NULL), asked * 8);
    close(NULL);
  }
}

int main(void) {
  as_it_is();
  not_now();
  one_goes();
  one_goes_unseen();
  a_walk();
  return DONE();
}
