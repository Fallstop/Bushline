#include "heading.h"
#include "app.h"
#include "common/sky.h"

static struct {
  void (*change)(void);
  HeadingState state;
  int32_t heading, declination;
  uint32_t placed;  // the fix the declination is for
} s;

HeadingState heading_state(void) { return s.state; }
int32_t heading(void) { return s.heading; }
int32_t heading_declination(void) { return s.declination; }

static void decline(void) {
  time_t now = time(NULL);
  struct tm *t = localtime(&now);
  // With no position yet, the middle of the country will do.
  s.placed = g_here.fix.time;
  s.declination = sky_grid_north(t->tm_year + 1900, t->tm_mon + 1, s.placed ? g_here.lat_e5 : -4130000, s.placed ? g_here.lon_e5 : 17400000);
}

static void take(CompassHeadingData data) {
  if (s.placed != g_here.fix.time) decline();
  s.state = data.compass_status == CompassStatusCalibrated ? HEADING_GOOD : data.compass_status == CompassStatusCalibrating ? HEADING_ROUGH : HEADING_NONE;
  s.heading = (TRIG_MAX_ANGLE - data.magnetic_heading + s.declination) & (TRIG_MAX_ANGLE - 1);
  if (s.change) s.change();
}

#ifdef FAKE_COMPASS
// The emulator has no compass: one that wakes up slowly, swings to and fro, and goes
// all the way round in a minute and a half.
static AppTimer *s_timer;
static void swing(void *context) {
  static int32_t t;
  t += 200;
  s_timer = app_timer_register(200, swing, NULL);
  int32_t to = t * 65536LL / 90000 + sin_lookup(t * 65536LL / 7000) / 16;
  take((CompassHeadingData) { .compass_status = t < 3000 ? CompassStatusDataInvalid : t < 8000 ? CompassStatusCalibrating : CompassStatusCalibrated,
                              .magnetic_heading = -to & 0xffff });
}
#endif

void heading_watch(void (*change)(void), int32_t step) {
  bool was = s.change;
  s.change = change;
  if (was == (change != NULL)) return;
  s.state = HEADING_NONE;
  if (change) decline();
#ifdef FAKE_COMPASS
  if (change) {
    swing(NULL);
  } else {
    app_timer_cancel(s_timer);
  }
#else
  if (change) {
    compass_service_subscribe(take);
    compass_service_set_heading_filter(step);
  } else {
    compass_service_unsubscribe();
  }
#endif
}
