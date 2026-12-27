#include "walk.h"
#include "app.h"
#include "common/words.h"
#include "daylight.h"
#include "record.h"

#define PIECE 256
#define ROUTE_PIECES 16
#define NOTICE_MS 8000
#define AWAY 120           // seconds without the app, and the line breaks
#define DAY 86400
#define ABANDONED DAY      // and it was not this walk that the app was opened for
#define LOST 5             // minutes without a position, and the walker is told
#define FORGOTTEN 300      // metres walked while paused, and the walker is told
#define AGAIN 300          // seconds, and one still off the route is told again
#define FURTHER 200        // if it is by this many metres more
#define WALKING 2          // metres a second: who leaves it faster has a ride
#define SET_OFF 100        // metres: a stop nearer the start is where we came from
#define PASSED 300         // metres: a stop further back was not passed just now
#define LEFT_BEHIND 1000   // metres from the end of a finished route, and it is let go

enum { NOT_RECORDING, RECORDING, PAUSED, REMINDED };  // the last: paused, and told that it still is

static Route *s_route;
static Follow s_follow;
static uint32_t s_followed;  // when its memory was last saved
static Track *s_track;
static uint8_t s_recording;
static uint16_t s_waited;    // minutes that the recording has gone without a position
static uint8_t s_strayed;    // fixes in a row far from where it was paused
static bool s_full;
static char s_notice[48];
static AppTimer *s_hush;
static bool s_warned_closed;
static uint32_t s_off_told;  // when the walker was last told of being off the route
static int32_t s_off_by;     // and by how much

const char *walk_notice(void) { return s_notice[0] ? s_notice : NULL; }

static void hush(void *context) {
  s_hush = NULL;
  s_notice[0] = 0;
  app_tell(EVENT_WALK);
}

void walk_say(const char *text, bool urgent) {
  snprintf(s_notice, sizeof s_notice, "%s", text);
  if (urgent) vibes_double_pulse();
  else if (!g_settings.quiet) vibes_short_pulse();
  if (s_hush) app_timer_cancel(s_hush);
  s_hush = app_timer_register(NOTICE_MS, hush, NULL);
  app_tell(EVENT_WALK);
}

static void check_kept(bool kept) {
  if (kept || s_full) return;
  s_full = true;
  walk_say("Watch full: stay in app", true);
}

// --- Following

bool walk_following(void) { return s_route != NULL; }
const Follow *walk_state(void) { return s_route ? &s_follow : NULL; }

static void forget_route(void) {
  free(s_route);
  s_route = NULL;
}

static void begin_follow(Route *route, const FollowMemory *saved) {
  s_route = route;
  follow_start(&s_follow, route, saved);
  if (here_known()) follow_look(&s_follow, &g_here.fix);
  s_warned_closed = false;
  s_off_told = time(NULL);
  s_off_by = s_follow.away;
}

static void save_follow(void) {
  if (!s_route) return;
  struct { FollowMemory memory; bool reversed; } saved = { s_follow.memory, s_route->reversed };
  check_kept(persist_write_data(KEY_FOLLOW, &saved, sizeof saved) == (int)sizeof saved);
  s_followed = time(NULL);
}

bool walk_follow(const uint8_t *blob, int length) {
  Route *route = route_load(blob, length);
  if (!route) return false;
  forget_route();
  begin_follow(route, NULL);
  s_full = false;
  persist_delete(KEY_FOLLOW);
  for (int i = 0; i * PIECE < length && !s_full; i++) {
    int n = length - i * PIECE < PIECE ? length - i * PIECE : PIECE;
    check_kept(persist_write_data(KEY_ROUTE + i, blob + i * PIECE, n) == n);
  }
  // Half a route is never to be taken for one.
  if (s_full) persist_delete(KEY_ROUTE);
  save_follow();
  if (here_known() && !here_stale()) follow_fix(&s_follow, &g_here.fix);
  app_poke();
  app_tell(EVENT_WALK);
  return true;
}

// Finished yesterday, or left for a week.
static bool is_over(const FollowMemory *m) {
  uint32_t last = m->arrived ? m->gain_time : m->reach_time ? m->reach_time : m->time;
  return last && (int32_t)(time(NULL) - last) > (m->arrived ? DAY : 7 * DAY);
}

static void resume_follow(void) {
  struct { FollowMemory memory; bool reversed; } saved;
  if (persist_read_data(KEY_FOLLOW, &saved, sizeof saved) != (int)sizeof saved || is_over(&saved.memory)) return;
  uint8_t *blob = malloc(ROUTE_PIECES * PIECE);
  if (!blob) return;
  int length = 0;
  for (int i = 0; i < ROUTE_PIECES; i++) {
    int n = persist_read_data(KEY_ROUTE + i, blob + length, PIECE);
    if (n > 0) length += n;
    if (n < PIECE) break;
  }
  Route *route = route_load(blob, length);
  free(blob);
  if (!route) return;
  if (saved.reversed) route_reverse(route);
  begin_follow(route, &saved.memory);
}

void walk_turn_round(void) {
  if (!s_route) return;
  follow_reverse(&s_follow);
  save_follow();
  app_tell(EVENT_WALK);
}

void walk_stop_following(void) {
  forget_route();
  persist_delete(KEY_FOLLOW);
  app_tell(EVENT_WALK);
}

// Off the route, and it is news.
static bool strayed(const Follow *before) {
  const Follow *f = &s_follow;
  uint32_t now = time(NULL), since = now - s_off_told;
  int32_t further = f->away - s_off_by;
  if (f->state != FOLLOW_OFF) return false;
  if (before->state == FOLLOW_OFF && (since < AGAIN || further < FURTHER || (uint32_t)further > since * WALKING)) return false;
  s_off_told = now;
  s_off_by = f->away;
  return true;
}

static void notice_changes(const Follow *before) {
  const Follow *f = &s_follow;
  const RouteStop *stop = f->next_stop > before->next_stop && before->next_stop >= 0 ? &f->route->stops[before->next_stop] : NULL;
  char text[48], far[WORDS_ROOM];
  // Once there, one walks about.
  if (f->arrived && !before->arrived) walk_say("You are there", false);
  else if (!f->arrived && strayed(before)) walk_say("Off the route", true);
  else if (!f->arrived && f->state == FOLLOW_ON && before->state == FOLLOW_OFF) walk_say("Back on the route", false);
  else if (f->wrong_way && !before->wrong_way) walk_say("Going back?", false);
  else if (stop && stop->along > SET_OFF && f->done < (int32_t)stop->along + PASSED) walk_say(stop->name, false);
  bool close = f->closed_ahead >= 0 && f->closed_ahead < 500;
  if (close && !s_warned_closed) {
    if (f->closed_ahead) snprintf(text, sizeof text, "Closed in %s", words_distance_coarse(far, sizeof far, f->closed_ahead));
    else strcpy(text, "This part is closed");
    walk_say(text, true);
  }
  s_warned_closed = close;
}

// --- Recording

bool walk_recording(void) { return s_track != NULL; }
bool walk_paused(void) { return s_recording >= PAUSED; }
const Track *walk_track(void) { return s_track; }

static bool save_slot(int slot, const void *data, int length) {
  bool kept = length ? persist_write_data(KEY_TRACK + slot, data, length) == length : persist_delete(KEY_TRACK + slot) >= 0;
  if (length) check_kept(kept);
  return kept;
}

static int load_slot(int slot, void *data, int room) {
  int n = persist_read_data(KEY_TRACK + slot, data, room);
  return n > 0 ? n : 0;
}

static void set_recording(uint8_t state) {
  s_recording = state;
  check_kept(persist_write_int(KEY_RECORDING, state) > 0);
  s_waited = s_strayed = 0;
}

static void change_recording(uint8_t state) {
  static const char *const WORDS[] = { [RECORDING] = "Recording", [PAUSED] = "Paused" };
  set_recording(state);
  record_tell();
  app_poke();
  // That it cannot be kept matters more, and without a map the page itself says it.
  if (WORDS[state] && !s_full && g_here.fix.time) walk_say(WORDS[state], false);
  app_tell(EVENT_WALK);
}

// Goes on with the walk in flash, if one is being recorded, or else starts one.
static bool open_track(void) {
  s_track = malloc(sizeof(Track));
  if (!s_track) return false;
  if (!s_recording || !track_resume(s_track, save_slot, load_slot)) track_start(s_track, save_slot, time(NULL));
  return true;
}

void walk_record(void) {
  if (s_track) return;
  s_full = false;
  bool beyond = g_here.fix.time && !g_here.fix.e && !here_stale();
  if (beyond || !open_track()) {
    walk_say(beyond ? "Cannot record here" : "No room to record", true);
    return;
  }
  if (here_known() && !here_stale()) track_fix(s_track, &g_here.fix);
  change_recording(RECORDING);
}

void walk_pause(bool pause) {
  if (!s_track) return;
  if (pause) {
    track_pause(s_track);
    track_save(s_track);
  }
  change_recording(pause ? PAUSED : RECORDING);
}

void walk_end_recording(void) {
  free(s_track);
  s_track = NULL;
  change_recording(NOT_RECORDING);
}

static void resume_recording(void) {
  s_recording = persist_read_int(KEY_RECORDING);
  if (!s_recording || !open_track()) return;
  uint32_t heard = s_track->totals.heard;
  int32_t away = time(NULL) - heard;
  if (!heard || s_recording != RECORDING || away < AWAY) return;
  track_pause(s_track);
  if (away > ABANDONED) {
    set_recording(PAUSED);
    walk_say("Walk is paused", false);
    return;
  }
  char text[48], missed[WORDS_ROOM];
  snprintf(text, sizeof text, "%s not recorded", words_elapsed(missed, sizeof missed, away));
  walk_say(text, false);
}

static void record_fix(const Fix *fix) {
  const TrackTotals *t = &s_track->totals;
  if (s_recording == RECORDING) {
    uint32_t heard = t->heard;
    track_fix(s_track, fix);
    if (t->heard == heard) return;
    if (s_waited > LOST) walk_say("Recording again", false);
    s_waited = 0;
  } else if (s_recording == PAUSED && t->heard) {
    bool far = geo_length(fix->e - t->e - t->at_x / 16, fix->n - t->n - t->at_y / 16) > FORGOTTEN + (uint32_t)fix->accuracy;
    s_strayed = far ? s_strayed + 1 : 0;
    if (s_strayed < 3) return;
    set_recording(REMINDED);
    walk_say("Walk is paused", true);
  }
}

static void on_event(void *context, const Event *event) {
  if (event->kind != EVENT_MINUTE || !s_track || s_recording != RECORDING) return;
  // The phone may be flat, or left behind.
  if (++s_waited == LOST + 1) {
    walk_say("No position for 5 min", true);
  } else if (!s_track->totals.told && !g_settings.quiet && time(NULL) / 60 % 5 == 0 && daylight_turn_now()) {
    // Only once, for on a loop it is wrong.
    s_track->totals.told = true;
    walk_say("Turn back for daylight", true);
  }
}

// --- Both

void walk_fix(const Fix *fix) {
  if (s_track) record_fix(fix);
  if (!s_route) return;
  Follow before = s_follow;
  if (!follow_fix(&s_follow, fix)) {
    // Even so it says how far off the route is.
    if (!s_follow.memory.time) follow_look(&s_follow, fix);
    return;
  }
  notice_changes(&before);
  if (s_follow.arrived && s_follow.state == FOLLOW_OFF) {
    RouteSpot end = route_at(s_route, s_route->metres);
    if (geo_length(end.e - fix->e, end.n - fix->n) > LEFT_BEHIND) walk_stop_following();
  }
  if (time(NULL) - s_followed > 300) save_follow();
}

void walk_open(void) {
  resume_follow();
  resume_recording();
  app_listen(on_event, &s_track);
}

void walk_close(void) {
  save_follow();
  forget_route();
  if (s_track) track_save(s_track);
  free(s_track);
  s_track = NULL;
}
