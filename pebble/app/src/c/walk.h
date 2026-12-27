#pragma once
#include "common/follow.h"
#include "common/track.h"

// The walk under way: the route followed, the recording, or both. It outlives
// the app: what is needed to go on is in flash.

void walk_open(void);
void walk_close(void);
void walk_fix(const Fix *fix);

#define WALK_ROUGH 50  // metres of accuracy: neither following nor recording goes by a worse position

// Following. `blob` is a route as docs/formats.md has it.
bool walk_follow(const uint8_t *blob, int length);
bool walk_following(void);
const Follow *walk_state(void);  // NULL when not following
void walk_turn_round(void);
void walk_stop_following(void);

// Recording.
void walk_record(void);
bool walk_recording(void);
bool walk_paused(void);
const Track *walk_track(void);  // NULL when not recording
void walk_pause(bool pause);
void walk_end_recording(void);

// Something worth a word on the map: what it says, or NULL. It passes after a while.
const char *walk_notice(void);
void walk_say(const char *text, bool urgent);
