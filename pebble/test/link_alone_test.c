// The link with what Bushline's app alone is asked: there is a word on it soon, and the script never hears of it.
#include "link/watch.h"

static const uint8_t SAY[5] = { PHONE_SAY }, PLAN[5] = { ROUTE_PHONE, 1 }, BACK[5] = { ROUTE_BACK, 1 }, GUIDE[5] = { ROUTE_WALK, 1 };
#define PHONE (ASK_PHONE | BY_APP)
#define THEIRS (ASK_ROUTE | BY_APP)
#define LISTS (ASK_LIST | BY_APP)
static void refuse(uint8_t type, const uint8_t *body, int length) {
  if (type != ASK_HELLO) phone_says(&g_app, 20, TELL_SORRY, (uint8_t[]) { type, SORRY_ON_PHONE }, 2);
}

static void no_app(void) {
  open(SCRIPT, NONE, false);
  run(1500);
  int sent = s_sending_turn;
  link_send(PHONE, SAY, 5);
  link_send(THEIRS, PLAN, 5);
  CHECK(s_refused[ASK_PHONE] == 1 && s_refused[ASK_ROUTE] == 1 && s_why == SORRY_NO_ANSWER, "it is told at once");
  run(20000);
  CHECK(s_sending_turn == sent && !g_script.asked[ASK_PHONE] && !g_script.asked[ASK_ROUTE], "and nobody is asked");
  close("no app to ask");
}

static void each_its_own(void) {
  open(SCRIPT, APP, true);
  link_send(PHONE, SAY, 5);
  CHECK(link_waits(PHONE), "it is hoped for");
  over(PHONE, 1000);
  // A route of the phone's and one of the script's are two questions.
  link_send(ASK_ROUTE, GUIDE, 5);
  link_send(THEIRS, PLAN, 5);
  ask(ASK_TILES, 2, 0, 8);
  CHECK(link_waits(ASK_ROUTE) && link_waits(THEIRS), "both");
  run(1000);
  CHECK(s_theirs[ASK_PHONE] == 1 && s_theirs[ASK_ROUTE] == 1 && s_took[ASK_ROUTE] == 1, "each its own");
  SAME(came(2, 0, 8, NULL, NULL), 8);
  CHECK(g_script.asked[ASK_ROUTE] == 1 && g_app.asked[ASK_ROUTE] == 1 && !g_script.asked[ASK_PHONE], "and once");
  // It gives a way back only during its walk.
  link_send(THEIRS, BACK, 5);
  CHECK(s_refused[ASK_ROUTE] == 1 && s_why == SORRY_NO_ANSWER, "not now");
  g_app.answers |= ROUTE(ROUTE_BACK);
  phone_ready(&g_app, 0);
  run(1);
  link_send(THEIRS, BACK, 5);
  over(THEIRS, 1000);
  SAME(s_theirs[ASK_ROUTE], 2);
  g_app_hears = refuse;
  link_send(PHONE, SAY, 5);
  over(PHONE, 1000);
  CHECK(s_refused[ASK_PHONE] == 1 && s_why == SORRY_ON_PHONE, "its own word: %d", s_why);
  g_app_hears = NULL;
  close("app alone");
}

// Your own routes and walks: the app is asked for its list and the script for what that lacks, and each gives its own.
static void both_lists(void) {
  static const uint8_t YOURS[9] = { LIST_YOURS, 1 }, NEAR[9] = { LIST_STAYS }, SAVED[5] = { ROUTE_YOURS, 1 };
  open(SCRIPT, APP, true);
  run(1500);
  link_send(LISTS, YOURS, 9);
  CHECK(s_refused[ASK_LIST] == 1 && !g_app.asked[ASK_LIST], "an app with no Library is not asked");
  g_app.answers |= LIBRARY;
  phone_ready(&g_app, 0);
  run(1);
  link_send(LISTS, NEAR, 9);
  CHECK(s_refused[ASK_LIST] == 2 && !g_app.asked[ASK_LIST], "and never for huts");
  link_send(LISTS, YOURS, 9);
  link_send(ASK_LIST, YOURS, 9);
  link_send(THEIRS, SAVED, 5);
  link_send(ASK_ROUTE, SAVED, 5);
  CHECK(link_waits(LISTS) && link_waits(ASK_LIST) && link_waits(THEIRS) && link_waits(ASK_ROUTE), "four questions");
  run(1000);
  CHECK(s_theirs[ASK_LIST] == 1 && s_took[ASK_LIST] == 1 && s_theirs[ASK_ROUTE] == 1 && s_took[ASK_ROUTE] == 1, "each its own");
  CHECK(g_app.asked[ASK_LIST] == 1 && g_script.asked[ASK_LIST] == 1 && g_app.asked[ASK_ROUTE] == 1 && g_script.asked[ASK_ROUTE] == 1, "and once");
  // Silent, then dead, and there again: the script's is not touched by that.
  for (int dead = 0; dead < 2; dead++) {
    int refused = s_refused[ASK_LIST], took = s_took[ASK_LIST];
    if (dead) phone_dies(&g_app);
    else g_app.mute = true;
    link_send(LISTS, YOURS, 9);
    link_send(ASK_LIST, YOURS, 9);
    run(1000);
    SAME(s_took[ASK_LIST], took + 1);
    over(LISTS, SILENT + 500);
    CHECK(s_refused[ASK_LIST] == refused + 1 && !link_by_app(LIST_BIT + LIST_YOURS), "it is told");
    g_app.mute = false;
    if (dead) phone_starts(&g_app);
    else link_knock();
    run(1000);
    link_send(LISTS, YOURS, 9);
    over(LISTS, 1000);
    SAME(s_refused[ASK_LIST], refused + 1);
  }
  close("two lists");
}

// Its answer can be here before the word that it heard the question. It owes nothing then.
static void answers_at_once(void) {
  static const uint8_t YOURS[9] = { LIST_YOURS, 1 }, SAVED[5] = { ROUTE_YOURS, 1 };
  open(SCRIPT, APP, true);
  run(1500);
  g_app.answers |= LIBRARY;
  phone_ready(&g_app, 0);
  run(1);
  g_app.answer = 0;
  g_app.ack = g_script.ack = 300;
  link_send(LISTS, YOURS, 9);
  link_send(THEIRS, SAVED, 5);
  ask(ASK_TILES, 2, 0, 1);
  run(2 * SILENT);
  CHECK(s_theirs[ASK_LIST] == 1 && s_theirs[ASK_ROUTE] == 1 && link_app(), "it is not taken for silent");
  close("app answers at once");
}

// It goes while it owes an answer, or before the question.
static void the_app_goes(void) {
  for (int dead = 0; dead < 2; dead++) {
    open(SCRIPT, APP, true);
    run(1500);
    g_app.ack = 10;
    if (dead) phone_dies(&g_app);
    else g_app.mute = true;
    link_send(PHONE, SAY, 5);
    link_send(THEIRS, PLAN, 5);
    int took = over(PHONE, SILENT + 500);
    CHECK(s_refused[ASK_PHONE] == 1 && s_refused[ASK_ROUTE] == 1 && s_why == SORRY_NO_ANSWER && !link_app(), "both are told");
    CHECK(!g_script.asked[ASK_PHONE] && !g_script.asked[ASK_ROUTE], "the script is not asked");
    printf("  %s app: told after %d ms\n", dead ? "a dead" : "a silent", took);
    g_app.mute = false;
    if (dead) phone_starts(&g_app);
    else link_knock();
    run(1000);
    CHECK(link_app(), "it is there again");
    link_send(PHONE, SAY, 5);
    over(PHONE, 1000);
    SAME(s_theirs[ASK_PHONE], dead ? 1 : 2);
    close(dead ? "app is dead" : "app is silent");
  }
}

int main(void) {
  no_app();
  each_its_own();
  both_lists();
  answers_at_once();
  the_app_goes();
  return DONE();
}
