#include "phone.h"
#include "ask.h"
#include "map_screen.h"
#include "walk.h"

#define QUIET 30  // seconds without a word of a walk, and the app is asked for one: it may be gone
#define NAME 40   // bytes of a route's name at the most, as docs/formats.md has it

// The body of TELL_PHONE.
typedef struct __attribute__((packed)) {
  uint8_t state, flags;
  uint32_t started, metres, route;
} Told;

// The body of ASK_ROUTE, where from and which, and what its answer begins with. ASK_PHONE has what to do, and to which walk.
typedef struct __attribute__((packed)) {
  uint8_t what;
  uint32_t id;
} Named;

static struct {
  Told told;
  uint32_t heard;   // when that was
  Named wanted;     // the route last asked for
  bool live;        // nothing says that it is no longer so
  bool missed;      // its route could not be had, and is not asked for again until it has another or has been away
  bool planned;     // the walker has asked for the phone's route
  uint8_t asked;    // what the walker wants done with the walk, until it is
} s;

// In flash, as KEY_PHONE.
static struct {
  uint32_t stopped;  // the walk that is known to have stopped by itself
  uint32_t route;    // the phone's, once it has been here
  uint32_t walk;     // that it was for. The same route on another walk begins anew
  bool followed;     // what the watch follows, if anything, is that route
  char name[NAME + 1];
} s_kept;

static void save(void) { persist_write_data(KEY_PHONE, &s_kept, sizeof s_kept); }

void phone_open(void) { persist_read_data(KEY_PHONE, &s_kept, sizeof s_kept); }

// --- Its route

static void ask_route(void);

static void came(void *context, const uint8_t *body, int length, const char *trouble) {
  const uint8_t *blob = body + sizeof s.wanted;
  if (!trouble) {
    length -= sizeof s.wanted;
    // The answer to an earlier question can cross this one on its way.
    if (length < 3 + NAME || blob[2] > NAME || memcmp(body, &s.wanted, sizeof s.wanted)) {
      ask_route();
      return;
    }
    s_kept.route = s.wanted.id;
    s_kept.walk = s.told.started;
    memcpy(s_kept.name, blob + 3, NAME);
    s_kept.name[blob[2]] = 0;
    if (s.planned || s_kept.followed || !walk_following()) {
      // The picture of the map has the memory that a route takes.
      map_screen_spare();
      s_kept.followed = walk_follow(blob, length);
      if (!s_kept.followed) walk_say("No room to follow it", true);
    }
    save();
  } else if (s.planned) {
    walk_say(trouble, true);
  }
  s.planned = false;
  s.missed = trouble;
  // The phone may have taken another meanwhile.
  if (s.told.route && s.told.route != s.wanted.id) ask_route();
}

static void ask_route(void) {
  // It may be this one that is on its way, or a way back that the walker waits for.
  if (link_waits(ASK_ROUTE | BY_APP)) return;
  s.wanted = (Named) { ROUTE_PHONE, s.told.route };
  ask(ASK_ROUTE | BY_APP, &s.wanted, sizeof s.wanted, came, &s);
}

const char *phone_plan(void) {
  if (!s.live || !s.told.route || (s_kept.followed && walk_following())) return NULL;
  return s.told.route == s_kept.route ? s_kept.name : "";
}

void phone_follow(void) {
  s.planned = true;
  ask_route();
}

void phone_left(void) {
  s.planned = s_kept.followed = false;
  save();
}

// --- Its walk

static void done(void *context, const uint8_t *body, int length, const char *trouble) {
  static const char *const WORDS[] = { [PHONE_PAUSE] = "Paused", [PHONE_CARRY_ON] = "Recording", [PHONE_END] = "Walk kept" };
  uint8_t asked = s.asked;
  s.asked = 0;
  if (!asked) return;
  if (trouble) walk_say(trouble, true);
  else if (s.told.state == PHONE_STOPPED - asked) walk_say(WORDS[asked], false);
}

void phone_do(uint8_t what) {
  Named body = { what, what ? s.told.started : 0 };
  s.asked = what;
  ask(ASK_PHONE | BY_APP, &body, sizeof body, done, &s);
}

static bool under_way(void) { return s.told.state == PHONE_RECORDS || s.told.state == PHONE_PAUSED; }

bool phone_told(const uint8_t *body, int length) {
  const Told *now = (const Told *)body;
  if (length < (int)sizeof *now) return false;
  bool same = now->started == s.told.started, news = now->state != s.told.state;
  if (!s.live || now->route != s.told.route) s.missed = false;
  s.told = *now;
  s.heard = time(NULL);
  s.live = true;
  uint8_t state = s.told.state;
  uint32_t route = s.told.route, stopped = state == PHONE_STOPPED ? s.told.started : 0;
  if (same && news && state == PHONE_PAUSED && !s.asked && !walk_recording()) walk_say("Paused on the phone", false);
  if (stopped != s_kept.stopped) {
    s_kept.stopped = stopped;
    save();
    if (stopped) walk_say("Phone stopped recording", true);
  }
  // The watch follows what the phone does, but for a route that the walker chose here. Each new one is asked
  // for, if only for its name.
  if (route) {
    if ((route != s_kept.route || s.told.started != s_kept.walk) && !s.missed) ask_route();
  } else if (s_kept.route && !stopped) {
    // Who walks on after the phone has let them down still needs the way.
    if (s_kept.followed) walk_stop_following();
    s_kept.route = s_kept.followed = 0;
    save();
  }
  app_tell(EVENT_WALK);
  // A word that crosses the question is no answer to it. Pausing leads to state 2, carrying on to 1, and ending to 0.
  return !same || !under_way() || !s.asked || state == PHONE_STOPPED - s.asked;
}

void phone_gone(void) {
  s.live = false;
  app_tell(EVENT_WALK);
}

void phone_minute(void) {
  if (!under_way() || time(NULL) - s.heard < QUIET || link_waits(ASK_PHONE | BY_APP)) return;
  // Of a walk that is paused an app that was only slow has nothing to say by itself.
  if (s.live) phone_do(PHONE_SAY);
  else link_knock();
}

const WalkShown *walk_shown(void) {
  static WalkShown shown;
  const Track *track = walk_track();
  if (track) shown = (WalkShown) { 0, walk_paused(), track->totals.started, track_metres(track), 0 };
  else if (under_way()) shown = (WalkShown) { BY_APP, s.told.state == PHONE_PAUSED, s.told.started, s.told.metres, s.live ? 0 : s.heard };
  else return NULL;
  return &shown;
}

void walk_shown_pause(bool pause) {
  if (walk_recording()) walk_pause(pause);
  else phone_do(pause ? PHONE_PAUSE : PHONE_CARRY_ON);
}
