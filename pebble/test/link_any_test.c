// The link with 20,000 phones. Whatever becomes of the app, a question is answered while the script lives.
#include "link/watch.h"

// What the two say to each other through the watch comes as it was said, or not at all.
static int s_lines[2], s_passed;
static uint32_t s_ever;  // what this app has answered at one time or another
static uint8_t s_word;   // the last that the script heard of the walk, or of how often to say where it is
static void line(int who) {
  uint8_t body[LINK_MOST + 1];
  int length = 1 + rand() % sizeof body;
  memset(body, s_lines[who]++, sizeof body);
  body[0] = who;
  phone_says(who ? &g_app : &g_script, rand() % 300, TELL_LINE, body, length);
}
static void hears(int who, uint8_t type, const uint8_t *body, int length) {
  if (type == ASK_HELLO) return;
  if (type == ASK_WALK || type == ASK_WHERE) s_word = *body;
  if (type != ASK_LINE) return phone_says(who ? &g_app : &g_script, 20, type | 0x80, body, length);
  s_passed++;
  bool same = length <= LINK_MOST && body[0] == !who && s_ever >> ASK_LINE & 1;
  for (int i = 2; i < length; i++) same &= body[i] == body[1];
  CHECK(same, "a line of %d bytes from %d", length, body[0]);
  if (rand() % 2) line(who);
}
static void script_hears(uint8_t type, const uint8_t *body, int length) { hears(0, type, body, length); }
static void app_hears(uint8_t type, const uint8_t *body, int length) { hears(1, type, body, length); }

int main(void) {
  g_script_hears = script_hears;
  g_app_hears = app_hears;
  int alone = 0, could = 0, refused = 0, worst = 0, asked = 0, spread[4] = { 0 }, lacked = 0, twice = 0, late = 0;
  for (unsigned seed = 1; seed <= 20000; seed++) {
    srand(seed);
    Side app = APP, script = SCRIPT;
    app.there = rand() % 5;
    app.shy = rand() % 2;
    app.ready = rand() % 1500;
    app.ack = 5 + rand() % 200;
    app.answer = 10 + rand() % 3000;
    app.next = rand() % 500;
    app.lacks = rand() % 3 ? rand() & 255 : 0;
    app.answers = (rand() % 4 ? DRAWS | ALONE : ALONE) | (rand() % 3 ? LIBRARY : 0);
    script.ready = 100 + rand() % 1500;
    script.answer = 20 + rand() % 3000;
    script.ack = 5 + rand() % 100;
    script.lacks = rand() % 4 ? 0 : rand() & 255;
    s_ever = app.answers;
    open(script, app, rand() % 2);
    int first[2] = { 0 }, level[2] = { 0 };
    bool well = app.there;  // all the time
    for (int i = 0; i < 8; i++) {
      if (rand() % 4 == 0) {
        if (g_app.dead) phone_starts(&g_app);
        else phone_dies(&g_app);
      }
      if (rand() % 6 == 0) g_app.mute = !g_app.mute;
      if (g_app.dead || g_app.mute) well = false;
      if (rand() % 6 == 0) g_app.lacks = rand() & 255;
      if (rand() % 6 == 0 && app.there && !g_app.dead) {
        g_app.answers = ALONE | (rand() % 2 ? DRAWS : 0) | (rand() % 2 ? ROUTE(ROUTE_BACK) : 0) | (rand() % 3 ? LIBRARY : 0);
        s_ever |= g_app.answers;
        phone_ready(&g_app, 0);
      }
      // One question may take the place of another, or cross it.
      int keep = rand() % 3 == 0, sorry = s_sorry[keep ? ASK_KEEP : ASK_TILES], times;
      uint8_t type = keep ? ASK_KEEP : ASK_TILES;
      first[keep] = seed % 7000 + i * 20;
      level[keep] = rand() % 8;
      ask(type, level[keep], first[keep], 16);
      if (rand() % 4 == 0) link_send(ASK_LIST, "a", 1);
      if (rand() % 4 == 0) link_send(ASK_ROUTE, "a", 1);
      if (rand() % 8 == 0) link_knock();
      if (rand() % 3 == 0) line(0);
      if (rand() % 3 == 0 && app.there && !g_app.dead && !g_app.mute) line(1);
      // What the script alone is told gets there, however much the two say and whatever the app was asked before.
      if (rand() % 4 == 0) {
        static uint8_t word;
        word++;
        link_send(rand() % 2 ? ASK_WALK : ASK_WHERE, &word, 1);
        int from = g_now;
        for (; s_word != word && g_now - from < 30000; run(20)) {
          if (rand() % 20 == 0) line(rand() % 2);
        }
        CHECK(s_word == word, "phone %u: the script has not heard of the walk", seed);
        if (g_now - from > late) late = g_now - from;
      }
      // The app alone is asked this, and there is always a word on it: from it, or that there is none.
      if (rand() % 2) {
        static const uint8_t ROUTES[] = { ROUTE_PHONE, ROUTE_BACK, ROUTE_YOURS, ROUTE_RECORDED };
        uint8_t about = rand() % 3 ? rand() % 2 ? ASK_PHONE : ASK_ROUTE : ASK_LIST, body[5] = { about == ASK_LIST ? LIST_YOURS : ROUTES[rand() % 4] };
        int said = s_theirs[about] + s_refused[about], theirs = s_theirs[about];
        bool can = well && link_app() && link_by_app(about == ASK_PHONE ? ASK_PHONE : (about == ASK_ROUTE ? ROUTE_BIT : LIST_BIT) + body[0]);
        link_send(about | BY_APP, body, 5);
        if (rand() % 2) {
          over(about | BY_APP, 25000);
          CHECK(s_theirs[about] + s_refused[about] > said, "phone %u: no word on %d", seed, about);
          CHECK(!can || s_theirs[about] > theirs, "phone %u: the app is well, and has not answered %d", seed, about);
          could += can;
          alone++;
        }
      }
      if (rand() % 3 == 0) {
        run(rand() % 800);
        continue;
      }
      int took = over(type, 40000);
      bool lacks = script.lacks >> level[keep] & 1, told = s_sorry[type] > sorry;
      // The script's word on the last question can pass for one on this, whose tiles come all the same.
      if (!lacks && told) run(4000);
      int here = came(level[keep], first[keep], 16, &times, NULL);
      CHECK(here == 16 || (lacks && told), "phone %u: %d of 16 tiles", seed, here);
      lacked += here < 16;
      twice += times - here;
      if (took > worst) worst = took;
      asked++;
      spread[took < 1000 ? 0 : took < 4000 ? 1 : took < 10000 ? 2 : 3]++;
      if (rand() % 3 == 0) {
        for (int k = rand() % 4; k; k--) line(rand() % 2);
        run(rand() % 9000);
      }
    }
    run(20000);
    CHECK(!link_waits(ASK_LIST) && !link_waits(ASK_ROUTE), "phone %u: no list", seed);
    CHECK(!link_waits(ASK_PHONE | BY_APP) && !link_waits(ASK_ROUTE | BY_APP) && !link_waits(ASK_LIST | BY_APP), "phone %u: the app is still asked", seed);
    CHECK(!g_script.asked[ASK_PHONE], "phone %u: the script was asked for the app's walk", seed);
    refused += s_refused[ASK_PHONE] + s_refused[ASK_ROUTE] + s_refused[ASK_LIST];
    close(NULL);
  }
  printf("20000 phones: %d questions, %d that nobody could answer whole, the slowest over after %d ms; "
    "%d in 1 s, %d in 4, %d in 10, %d later; %d tiles came twice\n", asked, lacked, worst, spread[0], spread[1], spread[2], spread[3], twice);
  printf("  %d questions for the app alone waited for, %d of an app that was well; %d of all without its answer\n", alone, could, refused);
  printf("  %d of %d lines passed on, and word of the walk heard after %d ms at the latest\n", s_passed, s_lines[0] + s_lines[1], late);
  return DONE();
}
