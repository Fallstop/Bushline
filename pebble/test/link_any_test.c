// The link with 20,000 phones. Whatever becomes of the app, a question is answered while the script lives.
#include "link/watch.h"

int main(void) {
  int alone = 0, could = 0, refused = 0, worst = 0, asked = 0, spread[4] = { 0 }, lacked = 0, twice = 0;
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
    app.answers = rand() % 4 ? DRAWS | ALONE : ALONE;
    script.ready = 100 + rand() % 1500;
    script.answer = 20 + rand() % 3000;
    script.ack = 5 + rand() % 100;
    script.lacks = rand() % 4 ? 0 : rand() & 255;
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
        g_app.answers = ALONE | (rand() % 2 ? DRAWS : 0) | (rand() % 2 ? ROUTE(ROUTE_BACK) : 0);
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
      // The app alone is asked this, and there is always a word on it: from it, or that there is none.
      if (rand() % 2) {
        uint8_t about = rand() % 2 ? ASK_PHONE : ASK_ROUTE, body[5] = { rand() % 2 ? ROUTE_PHONE : ROUTE_BACK };
        int said = s_theirs[about] + s_refused[about], theirs = s_theirs[about];
        bool can = well && link_app() && link_by_app(about == ASK_ROUTE ? ROUTE_BIT + body[0] : ASK_PHONE);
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
      if (rand() % 3 == 0) run(rand() % 9000);
    }
    run(20000);
    CHECK(!link_waits(ASK_LIST) && !link_waits(ASK_ROUTE), "phone %u: no list", seed);
    CHECK(!link_waits(ASK_PHONE | BY_APP) && !link_waits(ASK_ROUTE | BY_APP), "phone %u: the app is still asked", seed);
    CHECK(!g_script.asked[ASK_PHONE], "phone %u: the script was asked for the app's walk", seed);
    refused += s_refused[ASK_PHONE] + s_refused[ASK_ROUTE];
    close(NULL);
  }
  printf("20000 phones: %d questions, %d that nobody could answer whole, the slowest over after %d ms; "
    "%d in 1 s, %d in 4, %d in 10, %d later; %d tiles came twice\n", asked, lacked, worst, spread[0], spread[1], spread[2], spread[3], twice);
  printf("  %d questions for the app alone waited for, %d of an app that was well; %d of all without its answer\n", alone, could, refused);
  return DONE();
}
