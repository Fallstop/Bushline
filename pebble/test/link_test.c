// The link with a phone that has a script and, perhaps, Bushline's app (link/phone.h): who is asked, and that
// all of an answer comes, whatever becomes of the app.
#include "link/watch.h"

// Asks for eight tiles, which are to come once each, from `whom`.
static int eight(uint8_t type, int first, int whom, int most) {
  int times, by;
  ask(type, 2, first, 8);
  int took = over(type, most);
  SAME(came(2, first, 8, &times, &by), 8);
  SAME(times, 8);
  SAME(by, whom);
  return took;
}

// --- Who is there

static void the_script_alone(void) {
  open(SCRIPT, NONE, false);
  link_send(ASK_LIST, "a", 1);
  eight(ASK_TILES, 0, BY_SCRIPT, 1500);
  run(60000);
  CHECK(!link_by_app(ASK_TILES) && link_state() == LINK_THERE, "the script answers");
  CHECK(g_script.asked[ASK_LIST] == 1 && g_script.asked[ASK_TILES] == 1 && s_ready[0] == 1, "once");
  close("script alone");
}

static void the_app_too(void) {
  open(SCRIPT, APP, true);
  int first = eight(ASK_TILES, 0, BY_THE_APP, 2000);
  int next = eight(ASK_TILES, 100, BY_THE_APP, 1000);
  printf("  8 tiles %d ms after opening, and then after %d ms\n", first, next);
  link_send(ASK_LIST, "a", 1);
  link_send(ASK_ROUTE, "a", 1);
  run(1000);
  CHECK(s_took[ASK_LIST] == 1 && s_took[ASK_ROUTE] == 1 && !g_script.asked[ASK_TILES], "each its own");
  // Whatever it says that it answers.
  g_app.answers = UINT32_MAX;
  phone_ready(&g_app, 0);
  link_send(ASK_LIST, "a", 1);
  run(1000);
  CHECK(g_script.asked[ASK_LIST] == 2 && !g_app.asked[ASK_LIST], "a list is for the script");
  close("app as last time");

  open(SCRIPT, NONE, true);
  first = eight(ASK_TILES, 0, BY_SCRIPT, 3500);
  CHECK(first > HOPE, "it is hoped for: %d ms", first);
  close("app gone since");
  CHECK(!persist_read_int(KEY_ANSWERS), "and not again");

  Side slow = APP;
  slow.ready = 1500;
  open(SCRIPT, slow, false);
  eight(ASK_TILES, 0, BY_SCRIPT, 1500);
  run(2000);
  eight(ASK_TILES, 100, BY_THE_APP, 1000);
  close("app for the first time");

  slow.ready = 4000;
  open(SCRIPT, slow, true);
  int writes = g_flash.writes;
  run(6000);
  CHECK(link_by_app(ASK_TILES), "it is late, and there");
  close("app is late");
  CHECK(g_flash.writes == writes && persist_read_int(KEY_ANSWERS) == DRAWS, "nothing is written of that");

  open(NONE, APP, false);
  link_send(ASK_LIST, "a", 1);
  eight(ASK_TILES, 0, BY_THE_APP, 2000);
  CHECK(link_state() == LINK_THERE && link_waits(ASK_LIST), "the app does without a script, and the list waits for one");
  g_script = SCRIPT;
  phone_starts(&g_script);
  run(1000);
  SAME(s_took[ASK_LIST], 1);
  close("no script");

  open(NONE, APP, false);
  run(3000);
  int told = s_changes;
  phone_connect(false);
  CHECK(link_state() == LINK_AWAY && s_changes == told + 1, "that nobody is there is told");
  close("no script, and then no phone");

  // The word of the script that it is ready was lost, and the hello is due while the app is asked.
  Side unheard = SCRIPT;
  unheard.shy = true;
  open(unheard, APP, true);
  link_send(ASK_LIST, "a", 1);
  run(HELLO_AFTER - 10);
  ask(ASK_TILES, 2, 0, 8);
  run(1000);
  SAME(s_took[ASK_LIST], 1);
  close("the hello crosses a question");
}

// A message that nobody heard goes out again, though a position comes meanwhile.
static void a_lost_message(void) {
  open(SCRIPT, NONE, false);
  run(1000);
  g_script.dead = true;
  link_send(ASK_WHERE, "a", 1);
  phone_says(&g_script, 50, TELL_FIX, "a", 1);
  run(1000);
  g_script.dead = false;
  run(12000);
  SAME(g_script.asked[ASK_WHERE], 1);
  CHECK(!link_waits(ASK_WHERE), "and once");
  close("a lost message");
}

// --- The app goes, while tiles are owed

static void the_app_dies(void) {
  for (int ack = 10; ack <= 60; ack += 50) {
    open(SCRIPT, APP, true);
    eight(ASK_TILES, 0, BY_THE_APP, 2000);
    // Its refusal comes before or after the script's word.
    g_app.ack = ack;
    ask(ASK_KEEP, 2, 100, 16);
    run(180);
    int had = came(2, 100, 16, NULL, NULL), times, by;
    CHECK(had && had < 16, "half way: %d", had);
    phone_dies(&g_app);
    int took = over(ASK_KEEP, 9000);
    SAME(came(2, 100, 16, &times, &by), 16);
    CHECK(times == 16 && by == (BY_SCRIPT | BY_THE_APP), "only the rest is asked of the script");
    printf("  the script has given the rest after %d ms\n", took);
    eight(ASK_TILES, 200, BY_SCRIPT, 1000);
    phone_starts(&g_app);
    run(1000);
    eight(ASK_TILES, 300, BY_THE_APP, 1000);
    close(ack < 30 ? "app dies, its refusal first" : "app dies, the script's word first");
  }

  // One that comes back at once knows nothing of the question.
  open(SCRIPT, APP, true);
  eight(ASK_TILES, 0, BY_THE_APP, 2000);
  ask(ASK_KEEP, 2, 100, 16);
  run(180);
  phone_dies(&g_app);
  phone_starts(&g_app);
  over(ASK_KEEP, 1500);
  CHECK(came(2, 100, 16, NULL, NULL) == 16 && !g_script.asked[ASK_KEEP], "it is asked again");
  close("app starts anew");
}

static void a_silent_app(void) {
  open(SCRIPT, APP, true);
  eight(ASK_TILES, 0, BY_THE_APP, 2000);
  g_app.mute = true;
  int asked = g_app.asked[ASK_TILES];
  for (int i = 1; i < 8; i++) {
    eight(ASK_TILES, i * 100, BY_SCRIPT, 9000);
    phone_ready(&g_app, 0);
    run(100);
  }
  SAME(g_app.asked[ASK_TILES], asked + DOUBTS);
  CHECK(!link_by_app(ASK_TILES), "it is given up");
  close("app is mute");

  // One that was busy for a while is not lost to us.
  open(SCRIPT, APP, true);
  eight(ASK_TILES, 0, BY_THE_APP, 2000);
  g_app.answer = 9000;
  ask(ASK_TILES, 2, 100, 8);
  run(8000);
  SAME(came(2, 100, 8, NULL, NULL), 8);
  CHECK(!link_by_app(ASK_TILES), "the script meanwhile");
  g_app.answer = APP.answer;
  run(3000);
  eight(ASK_TILES, 200, BY_THE_APP, 1000);
  close("app is slow once");

  open(SCRIPT, APP, true);
  eight(ASK_TILES, 0, BY_THE_APP, 2000);
  phone_connect(false);
  ask(ASK_TILES, 2, 100, 8);
  run(60000);
  CHECK(link_state() == LINK_AWAY && !came(2, 100, 8, NULL, NULL), "nobody there");
  phone_connect(true);
  over(ASK_TILES, 6000);
  CHECK(came(2, 100, 8, NULL, NULL) == 8 && !g_script.asked[ASK_TILES], "the app again, and only it");
  close("the phone goes and comes");
}

// Each screen of new ground is a new question, and an app that is gone answers none of them.
static void dragging(void) {
  open(SCRIPT, APP, true);
  eight(ASK_TILES, 0, BY_THE_APP, 2000);
  g_app.ack = 60;
  phone_dies(&g_app);
  int from = g_now, first = 100;
  while (!g_script.tiles && g_now - from < 60000) {
    ask(ASK_TILES, 2, first += 100, 8);
    run(2000);
  }
  CHECK(g_now - from <= SILENT + 2000, "the script is asked only after %d ms", g_now - from);
  close("app dies as the map is dragged");
}

// --- The app lacks some

static void the_app_lacks_some(void) {
  Side near = APP;
  near.lacks = 1 << 2;
  open(SCRIPT, near, true);
  over(ASK_TILES, 10);
  run(1500);
  for (int i = 0; i < 6; i++) {
    int took = eight(ASK_TILES, i * 100, BY_SCRIPT, 1000);
    if (!i) printf("  8 tiles that the app lacks after %d ms\n", took);
    SAME(g_app.asked[ASK_TILES], i + 1);
    SAME(g_script.asked[ASK_TILES], i + 1);
  }
  CHECK(!s_sorry[ASK_TILES], "nothing failed");
  // Two levels in one question, as for the map and what is next to be wanted.
  uint8_t body[10] = { 2, 200, 2, 77, 0, 3, 200, 2, 77, 0 };
  link_send(ASK_TILES, body, sizeof body);
  over(ASK_TILES, 1000);
  CHECK(came(3, 712, 1, NULL, NULL) && came(2, 712, 1, NULL, NULL) && g_sent.length == 5 && g_sent.body[0] == 2, "only what is missing");
  close("app lacks a level");

  // With no signal only the script's word counts, and it is told once.
  Side off = SCRIPT;
  off.lacks = UINT32_MAX;
  open(off, near, true);
  run(1500);
  ask(ASK_KEEP, 2, 0, 8);
  over(ASK_KEEP, 1000);
  run(20000);
  CHECK(s_sorry[ASK_KEEP] == 1 && g_script.asked[ASK_KEEP] == 1 && g_app.asked[ASK_KEEP] == 1, "told %d times", s_sorry[ASK_KEEP]);
  close("nobody has it");

  // With no script the rest waits for one.
  Side late = SCRIPT;
  late.dead = true;
  open(late, near, true);
  run(1500);
  ask(ASK_TILES, 2, 0, 8);
  run(9000);
  CHECK(!s_sorry[ASK_TILES] && link_waits(ASK_TILES), "it waits");
  phone_starts(&g_script);
  over(ASK_TILES, 1000);
  SAME(came(2, 0, 8, NULL, NULL), 8);
  close("app lacks some and the script comes late");

  // One that has not said that it is there is asked, though the next hello was not due for a minute.
  late.shy = true;
  open(late, near, true);
  run(40000);
  g_script.dead = false;
  ask(ASK_TILES, 2, 0, 8);
  over(ASK_TILES, 1500);
  SAME(came(2, 0, 8, NULL, NULL), 8);
  close("app lacks some and the script has said nothing");
}

// A question can cross the word on the one before it.
static void crossing(void) {
  Side near = APP;
  near.lacks = 1 << 2;
  open(SCRIPT, near, true);
  run(1500);
  ask(ASK_TILES, 2, 0, 8);
  run(70);  // the app's word is on its way
  ask(ASK_TILES, 4, 100, 8);
  over(ASK_TILES, 1500);
  CHECK(came(4, 100, 8, NULL, NULL) == 8 && !s_sorry[ASK_TILES], "the app's word on the last question fails none");
  close("the app's word crosses a question");

  Side off = SCRIPT;
  off.lacks = UINT32_MAX;
  open(off, near, true);
  run(1500);
  g_app.answer = 400;
  ask(ASK_TILES, 2, 0, 8);
  while (!g_script.asked[ASK_TILES]) run(10);
  run(150);  // the script's word is on its way
  ask(ASK_TILES, 4, 100, 8);
  over(ASK_TILES, 1500);
  CHECK(came(4, 100, 8, NULL, NULL) == 8 && !s_sorry[ASK_TILES], "the script's word is not on what the app is asked");
  close("the script's word crosses a question");
}

// --- The bytes that the phone's app has in its tests too

static uint8_t s_golden[64];
static int golden(const char *name, uint8_t type) {
  static char text[2000];
  FILE *f = fopen("golden/link.json", "r");
  text[fread(text, 1, sizeof text - 1, f)] = 0;
  fclose(f);
  const char *at = strstr(text, name);
  unsigned is = 0, byte;
  int length = 0;
  CHECK(at && sscanf(strstr(at, "\"type\""), "\"type\": \"%2x", &is) == 1 && is == type, "%s", name);
  for (at = strstr(at, "\"hex\": \"") + 8; sscanf(at, "%2x", &byte) == 1; at += 2) s_golden[length++] = byte;
  return length;
}
static void on_raw(uint8_t type, const uint8_t *body, int length) {
  static const uint8_t FIRST[] = { 0, 0x4e, 9, 0x13, 0x18, 3, 0, 0xaa, 0xbb, 0xcc }, SECOND[] = { 3, 0x29, 1, 2, 3, 0, 0 };
  CHECK(type == TELL_TILES && length == sizeof FIRST + sizeof SECOND, "%x of %d bytes", type, length);
  CHECK(!memcmp(body, FIRST, sizeof FIRST) && !memcmp(body + sizeof FIRST, SECOND, sizeof SECOND), "the two tiles");
  link_came(body);
  link_came(body + sizeof FIRST);
}
static void golden_messages(void) {
  Side quiet = APP;
  quiet.mute = quiet.shy = true;
  quiet.answers = 0;
  open(SCRIPT, quiet, false);
  run(1500);
  s_raw = on_raw;
  int length = golden("app ready", TELL_READY | BY_APP);
  SAME(length, 9);
  phone_says(&g_app, 0, TELL_READY, s_golden, length);
  run(1);
  CHECK(link_by_app(ASK_TILES) && link_by_app(ASK_KEEP) && s_answers == 0x108, "it answers %x", (int)s_answers);
  for (int lacks = 0; lacks < 2; lacks++) {
    length = golden("ask the app", ASK_TILES | BY_APP);
    link_send(ASK_TILES, s_golden, length);
    CHECK(g_sent.type == (ASK_TILES | BY_APP) && g_sent.length == length && !memcmp(g_sent.body, s_golden, length), "the question");
    run(100);
    length = lacks ? golden("the app lacks", TELL_SORRY | BY_APP) : golden("the app's answer", TELL_TILES | BY_APP);
    phone_says(&g_app, 0, lacks ? TELL_SORRY : TELL_TILES, s_golden, length);
    run(1);
    if (!lacks) CHECK(!link_waits(ASK_TILES), "all of it is here");
  }
  SAME(g_sent.type, ASK_TILES);
  SAME(g_sent.length, 10);
  link_forget(ASK_TILES);
  s_raw = NULL;
  close("golden messages");

  // The longest message, to a phone that does not listen: phone.c looks whether it fits.
  static const uint8_t LONGEST[LINK_MOST];
  open(SCRIPT, NONE, false);
  link_send(ASK_CARD, LONGEST, sizeof LONGEST);
  run(1500);
  SAME(g_sent.length, LINK_MOST);
  close(NULL);
}

int main(void) {
  the_script_alone();
  the_app_too();
  a_lost_message();
  the_app_dies();
  a_silent_app();
  dragging();
  the_app_lacks_some();
  crossing();
  golden_messages();
  return DONE();
}
