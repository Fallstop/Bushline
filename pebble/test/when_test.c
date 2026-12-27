#include "../watchface/src/c/when.c"
#include "check.h"
#include <stdio.h>
#include <stdlib.h>

// Days of a wearer, minute by minute, against what the watchface asks of the phone.

typedef struct {
  int from, to;     // minutes after midnight
  int steps;        // a minute while on foot
  int every, spell; // on foot for `spell` minutes of every `every`; 0: all of them
  int kmh;          // how fast the ground goes by; 0: the same place all the while
  int looks;        // an hour
} Part;

typedef struct {
  int asked, good;       // questions, and those that need the phone's GPS
  int wrong, looks;      // looks that found the place over 500 m out and shown as sure, 10 s after
  int nagged;            // looks that were told the place is old when it was right
  double worst;          // metres a sure place was out, at a look
} Day;

// `cheap_works`: the phone's quick answer is where it is. In the bush it is not.
static Day live(const Part *parts, int count, bool cheap_works, bool counted) {
  When w = { 0 };
  Day day = { 0 };
  int32_t steps = 0;
  double at = 0, shown = 0;
  srand(1);
  for (int m = 0; m < 1440; m++) {
    const Part *p = NULL;
    for (int i = 0; i < count; i++) if (m >= parts[i].from && m < parts[i].to) p = &parts[i];
    if (!p) continue;
    if (!p->every || m % p->every < p->spell) steps += p->steps;
    at += p->kmh * 1000 / 60.0;
    bool look = rand() % 60 < p->looks;
    uint32_t now = 1000000 + m * 60;
    if (when_to_ask(&w, now, counted ? steps : NO_STEPS, look, 10)) {
      bool again;
      do {
        when_asked(&w, now);
        day.asked++;
        day.good += w.doubt;
        double found = cheap_works || w.doubt ? at : shown;
        again = when_answered(&w, now, counted ? steps : NO_STEPS, found - shown > 30 ? found - shown : 0);
        shown = found;
      } while (again);
    }
    if (!look) continue;
    day.looks++;
    bool wrong = at - shown > 500, old = when_old(&w, now, counted ? steps : NO_STEPS);
    day.wrong += wrong && !old;
    day.nagged += !wrong && old;
    if (!old && at - shown > day.worst) day.worst = at - shown;
  }
  return day;
}

static Day report(const char *name, const Part *parts, int count, bool cheap, bool counted) {
  Day d = live(parts, count, cheap, counted);
  printf("%-28s asked %3d, by GPS %3d; looks %3d, wrong %2d and by %4.1f km at worst, needlessly old %2d\n", name, d.asked, d.good, d.looks, d.wrong, d.worst / 1000, d.nagged);
  return d;
}

#define LIVE(name, parts, cheap, counted) report(name, parts, sizeof parts / sizeof *parts, cheap, counted)

int main(void) {
  static const Part desk[] = { { 420, 1380, 90, 45, 2, 0, 6 } };
  static const Part commute[] = {
    { 420, 480, 60, 10, 2, 0, 6 }, { 480, 485, 100, 0, 0, 5, 6 }, { 485, 525, 0, 0, 0, 50, 6 }, { 525, 530, 100, 0, 0, 5, 6 },
    { 530, 1020, 90, 45, 2, 0, 6 }, { 1020, 1025, 100, 0, 0, 5, 6 }, { 1025, 1065, 0, 0, 0, 50, 6 }, { 1065, 1380, 60, 30, 2, 0, 6 },
  };
  static const Part drive[] = { { 420, 540, 90, 45, 2, 0, 6 }, { 540, 600, 0, 0, 0, 80, 6 }, { 600, 610, 40, 0, 0, 3, 6 }, { 610, 670, 0, 0, 0, 80, 6 }, { 670, 720, 60, 15, 2, 0, 6 } };
  static const Part tramp[] = { { 420, 480, 40, 10, 2, 0, 6 }, { 480, 720, 100, 0, 0, 3, 6 }, { 720, 765, 0, 0, 0, 0, 6 }, { 765, 990, 100, 0, 0, 3, 6 }, { 990, 1320, 30, 20, 2, 0, 6 } };
  Day d = LIVE("desk", desk, true, true);
  CHECK(d.asked <= 40 && d.good <= 4, "a day at a desk asks %d times", d.asked);
  CHECK(!d.wrong, "wrong %d times", d.wrong);
  d = LIVE("commute", commute, true, true);
  CHECK(d.asked <= 50 && d.wrong <= 3, "a commuter asks %d times and is shown the wrong place %d times", d.asked, d.wrong);
  d = LIVE("two hours in a car", drive, true, true);
  CHECK(d.asked <= 25 && d.wrong <= 5, "two hours in a car ask %d times and show the wrong place %d times", d.asked, d.wrong);
  d = LIVE("tramp", tramp, true, true);
  CHECK(d.asked <= 90 && !d.wrong, "a tramper asks %d times, wrong %d", d.asked, d.wrong);
  d = LIVE("tramp, no signal", tramp, false, true);
  CHECK(d.asked <= 90 && !d.wrong, "with no signal %d times, wrong %d", d.asked, d.wrong);
  LIVE("desk, steps not allowed", desk, true, false);
  LIVE("tramp, steps not allowed", tramp, true, false);

  When w = { .asked = 1000, .answered = 1000, .steps = 9000 };
  CHECK(!when_old(&w, 1000 + 19 * 60, 12000), "old too soon");
  CHECK(when_old(&w, 1000 + 21 * 60, 12000), "walked on and not old");
  CHECK(when_old(&w, 1000 + 21 * 60, 200), "steps begin again at midnight");
  CHECK(!when_old(&w, 1000 + 60 * 60, 9050), "sat still and old");
  CHECK(when_to_ask(&(When) { 0 }, 1000000, 0, true, 10), "never asked at first");

  when_asked(&w, 1000 + 60 * 60);
  CHECK(!when_old(&w, 1001 + 60 * 60, 9050), "old before the phone could answer");
  CHECK(when_old(&w, 1010 + 60 * 60, 9050), "no answer, and the last one still taken as sure");

  w = (When) { .stayed = 2 };
  when_asked(&w, 10000);
  CHECK(when_answered(&w, 10001, 700, 0), "walked 700 steps and believed we had not moved");
  when_asked(&w, 10001);
  when_answered(&w, 10003, 700, 690);
  for (int s = 4; s < 40; s++) when_answered(&w, 10000 + s, 700, 0);
  CHECK(!w.stayed && !w.riding, "36 more fixes for one question count as having stayed");
  CHECK(when_to_ask(&w, 10001 + 600, 900, false, 10), "walked on and not asked");

  // After a spell at a desk, a car at 80 km/h and a look every 10 minutes.
  w = (When) { .asked = 1000, .answered = 1000, .steps = 3000, .stayed = STAYED_MOST };
  int late = 0, unseen = 0;
  for (int m = 1; m <= 120; m++) {
    uint32_t now = 1000 + m * 60;
    bool look = m % 10 == 0;
    if (when_to_ask(&w, now, 3000, look, 10)) {
      unseen += !look;
      when_asked(&w, now);
      when_answered(&w, now, 3000, (now - w.answered) * 80 / 3.6);
    }
    int minutes = (now - w.answered) / 60;
    if (look && !when_old(&w, now, 3000) && minutes > late) late = minutes;
  }
  CHECK(late < LOOKING_MOST, "in a car a place of %d minutes ago was shown as sure", late);
  CHECK(!unseen, "in a car the phone was asked %d times with nobody looking", unseen);
  CHECK(when_old(&w, w.answered + OLD_RIDING * 60, 3000), "on the road, and not old");
  return DONE();
}
