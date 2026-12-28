#pragma once
// The app's app.c beside the phone of link/phone.h, with as much more of the watch as it names.
#include "../check.h"
#include "phone.h"

typedef void *GFont, *LayerUpdateProc, *ClickConfigProvider;
typedef struct Window Window;
typedef struct { void *load; } WindowHandlers;
typedef int GTextAlignment, TimeUnits;
enum { MINUTE_UNIT };
static void tick_timer_service_subscribe(TimeUnits units, void (*done)(struct tm *, TimeUnits)) {}
static void backlight_service_subscribe(void (*done)(bool)) {}
static void app_event_loop(void) {}
#pragma GCC diagnostic ignored "-Wreturn-type"  // main has another name here
#define main app_main
#define phone_open wrist_open  // link/phone.h has another
#include "../../app/src/c/app.c"
#undef main

#define DRAWS (1u << ASK_TILES | 1u << ASK_KEEP)
static const Side NONE = { .there = false }, SCRIPT = { .there = true, .ack = 30, .ready = 500, .answer = 150, .next = 60 };

bool map_screen_moving(void) { return false; }
void ui_open(void) {}
void ui_close(void) {}
void marks_open(void) {}
void map_screen_close(void) {}
void glance_leave(void) {}
void record_tell(void) {}
