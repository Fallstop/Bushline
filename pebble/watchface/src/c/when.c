#include "when.h"

#define WALKED 110         // steps that make a move worth asking about
#define SURELY 440         // and that no phone should have missed
#define STAYED_MOST 4      // each time we had stayed doubles what it takes to ask again, up to this often
#define LOOKING_MINUTES 5  // a look may ask this often
#define LOOKING_MOST 20    // and this often at least: in a car there are no steps
#define FAR 1000           // metres more than the steps can have been
#define OLD_MINUTES 20
#define OLD_RIDING 5
#define OLD_ANYWAY 180
#define ANSWER_SECONDS 5   // that a phone takes at the most to tell what it knows

static int32_t walked(const When *w, int32_t steps) {
  if (steps < 0) return 0;
  // Steps start again at midnight.
  return steps < w->steps ? steps : steps - w->steps;
}

bool when_to_ask(const When *w, uint32_t now, int32_t steps, bool looking, int often) {
  int minutes = (now - w->asked) / 60, wait = often;
  int32_t moved = walked(w, steps);
  if (steps < 0) {
    wait = 2 * often << w->stayed;
  } else if (!looking && moved < WALKED << w->stayed) {
    return false;
  }
  if (looking) {
    int look = moved >= WALKED ? LOOKING_MINUTES : LOOKING_MINUTES << w->stayed;
    if (look > LOOKING_MOST) look = LOOKING_MOST;
    if (steps >= 0 || look < wait) wait = look;
  }
  return minutes >= wait;
}

void when_asked(When *w, uint32_t now) { w->asked = now; }

bool when_answered(When *w, uint32_t now, int32_t steps, uint32_t metres) {
  // GPS answers one question many times. Only the first says that we had stayed.
  bool first = w->answered < w->asked;
  int32_t on_foot = walked(w, steps);
  if (!metres && !w->doubt && on_foot >= SURELY) {
    w->doubt = true;
    return true;
  }
  if (metres) w->stayed = 0;
  else if (first && w->stayed < STAYED_MOST) w->stayed++;
  w->riding = metres > FAR + 2u * on_foot || (w->riding && !first);
  if (!metres) w->doubt = false;
  w->answered = now;
  w->steps = steps;
  return false;
}

bool when_old(const When *w, uint32_t now, int32_t steps) {
  int minutes = (now - w->answered) / 60;
  if (minutes >= (w->riding ? OLD_RIDING : OLD_ANYWAY)) return true;
  bool unanswered = w->asked > w->answered && now - w->asked >= ANSWER_SECONDS;
  return minutes >= OLD_MINUTES && (unanswered || walked(w, steps) >= WALKED << w->stayed);
}
