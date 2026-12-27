#include <pebble.h>
static time_t s_now;
#define time(to) (s_now)
#define clock_is_24h_style() true
#include "../app/src/c/trip.c"
#include "../app/src/c/when.c"
#include "../app/src/c/bytes.h"
#include "check.h"
// A route comes from plain malloc, which route.c uses.
#undef free

Here g_here;
static bool s_stale;
bool here_known(void) { return g_here.fix.time && g_here.fix.e; }
bool here_stale(void) { return s_stale; }
bool here_rough(void) { return false; }

#define E 1225000
#define N 5038000

typedef struct {
  int along;
  uint8_t kind;
  const char *name;
} Stop;

static void put16(Writer *w, int v) { put_raw(w, &v, 2); }
static void put32(Writer *w, int v) { put_raw(w, &v, 4); }

// A straight line east of `metres`, with heights at its ends.
static Route *line(int metres, const Stop *stops, int stop_count, const int (*marks)[3], int mark_count) {
  uint8_t blob[600];
  Writer w = writer(blob, sizeof blob);
  put_u8(&w, 1), put_u8(&w, 1), put_str(&w, "A line");
  put32(&w, metres), put16(&w, 10), put16(&w, 0), put16(&w, metres * 60 / 4000);
  put_u8(&w, 0), put_i32(&w, E), put_i32(&w, N), put16(&w, 2);
  put_u8(&w, 0), put_u8(&w, 0);
  for (uint32_t v = metres * 2; v || w.at[-1] & 0x80; v >>= 7) put_u8(&w, (v & 0x7f) | (v > 0x7f ? 0x80 : 0));
  put_u8(&w, 0);
  put_u8(&w, 2), put16(&w, 500), put16(&w, 510);
  put_u8(&w, stop_count);
  for (int i = 0; i < stop_count; i++) put32(&w, stops[i].along), put_u8(&w, stops[i].kind), put32(&w, 7), put_str(&w, stops[i].name);
  put_u8(&w, mark_count);
  for (int i = 0; i < mark_count; i++) put32(&w, marks[i][0]), put32(&w, marks[i][1]), put_u8(&w, marks[i][2]);
  Route *route = route_load(blob, w.at - blob);
  CHECK(route, "the line of %d m did not load", metres);
  return route;
}

static Trip at(Route *route, int metres_east) {
  g_here = (Here) { .fix = { E + metres_east, N, s_now, 8, 500 }, .lat_e5 = -4472650, .lon_e5 = 16819800 };
  Trip trip = trip_now(route);
  free(route);
  return trip;
}

static void starts(void) {
  // A noon of summer.
  setenv("TZ", "NZDT-13", 1);
  tzset();
  struct tm noon = { .tm_year = 126, .tm_mon = 11, .tm_mday = 28, .tm_hour = 12 };
  s_now = mktime(&noon);

  // However short it is, at its start it starts here, and at its end it does not.
  READS(at(line(174, NULL, 0, NULL, 0), 0).start, "");
  READS(at(line(174, NULL, 0, NULL, 0), 0).there, "12:02");
  READS(at(line(174, NULL, 0, NULL, 0), 170).start, "170 m W");
  READS(at(line(5000, NULL, 0, NULL, 0), 200).start, "");
  READS(at(line(5000, NULL, 0, NULL, 0), 4800).start, "4.80 km W");
  READS(at(line(5000, NULL, 0, NULL, 0), -997).start, "990 m E");
  // An old position does not say how far it is.
  s_stale = true;
  READS(at(line(5000, NULL, 0, NULL, 0), -997).start, "");
  s_stale = false;

  // Near the end of a loop there is still all of it to walk.
  Route *loop = line(4000, NULL, 0, NULL, 0);
  loop->loop = true;
  READS(at(loop, 3900).there, "13:00");
  // None of it is done where it begins, though its last metres are as near.
  static const int spots[][2] = { { 3900, 0 }, { 2000, 2000 }, { 100, 100 } };
  for (int i = 0; i < 3; i++) {
    loop = line(4000, NULL, 0, NULL, 0);
    loop->loop = true;
    Trip trip = at(loop, spots[i][0]);
    NEAR(trip.done, spots[i][1], 2);
  }
}

static void check_warnings(Route *route, bool walked, const char *first, const char *second, const char *third) {
  const char *want[] = { first, second, third };
  for (int i = 0; i < 3; i++) {
    char got[64] = "";
    SAME(trip_warning(route, walked, i, got, sizeof got), want[i][0] != 0);
    READS(got, want[i]);
  }
  free(route);
}

static void warnings(void) {
  static const Stop huts[] = { { 1000, ROUTE_CLOSED, "Mueller Hut" }, { 2000, ROUTE_ALERT, "Hooker Hut" }, { 3000, ROUTE_ALERT, "Sefton Bivouac" }, { 4000, 0, "Finish" } };
  static const int marks[][3] = { { 100, 420, MARK_CLOSED }, { 1000, 1568, MARK_NO_TRACK } };
  check_warnings(line(4000, huts, 4, marks, 2), false, "320 m closed", "Closed: Mueller Hut", "Alerts at 2 stops");
  check_warnings(line(4000, huts + 2, 2, marks + 1, 1), false, "Alert: Sefton Bivouac", "568 m no track", "");
  check_warnings(line(4000, huts + 3, 1, marks + 1, 1), true, "568 m unrecorded", "", "");
  static const Stop shut[] = { { 1000, ROUTE_CLOSED, "Mueller Hut" }, { 2000, ROUTE_CLOSED | ROUTE_ALERT, "Hooker Hut" } };
  check_warnings(line(4000, shut, 2, NULL, 0), false, "2 closed on the way", "", "");
}

int main(void) {
  starts();
  warnings();
  return DONE();
}
