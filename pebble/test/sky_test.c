#include "../common/c/geo.h"
#include "../common/c/sky.h"
#include "../common/c/trig.h"
#include "check.h"

// The full NOAA solar equations, repeated until they settle, in minutes after local
// midnight; within half a minute of astral's.
static const struct {
  const char *place;
  int lat, lon, year, month, day, offset;
  double sunrise, sunset, dark;
} suns[] = {
    { "Auckland", -3685000, 17476000, 2026, 12, 22, 780, 358.5, 1240.1, 1270.9 },
    { "Auckland", -3685000, 17476000, 2027, 3, 21, 780, 444.1, 1171.9, 1197.7 },
    { "Auckland", -3685000, 17476000, 2027, 6, 21, 720, 453.6, 1031.6, 1060.6 },
    { "Auckland", -3685000, 17476000, 2028, 9, 30, 780, 418.4, 1164.1, 1190.1 },
    { "Wellington", -4129000, 17478000, 2026, 12, 22, 780, 344.3, 1254.1, 1288.0 },
    { "Wellington", -4129000, 17478000, 2027, 3, 21, 780, 443.8, 1172.0, 1199.5 },
    { "Wellington", -4129000, 17478000, 2027, 6, 21, 720, 466.8, 1018.3, 1049.6 },
    { "Wellington", -4129000, 17478000, 2028, 9, 30, 780, 416.6, 1165.9, 1193.6 },
    { "Queenstown", -4503000, 16866000, 2026, 12, 22, 780, 354.9, 1292.5, 1330.0 },
    { "Queenstown", -4503000, 16866000, 2027, 3, 21, 780, 468.0, 1196.7, 1225.9 },
    { "Queenstown", -4503000, 16866000, 2027, 6, 21, 720, 504.2, 1029.9, 1063.8 },
    { "Queenstown", -4503000, 16866000, 2028, 9, 30, 780, 439.4, 1192.2, 1221.7 },
    { "Oban", -4690000, 16813000, 2026, 12, 22, 780, 349.2, 1302.4, 1342.2 },
    { "Oban", -4690000, 16813000, 2027, 3, 21, 780, 469.9, 1198.9, 1229.2 },
    { "Oban", -4690000, 16813000, 2027, 6, 21, 720, 513.5, 1024.8, 1060.2 },
    { "Oban", -4690000, 16813000, 2028, 9, 30, 780, 440.5, 1195.3, 1225.9 },
    { "Waitangi, Chathams", -4395000, -17656000, 2026, 12, 22, 825, 345.0, 1274.1, 1310.5 },
    { "Waitangi, Chathams", -4395000, -17656000, 2027, 3, 21, 825, 453.9, 1182.5, 1211.3 },
    { "Waitangi, Chathams", -4395000, -17656000, 2027, 6, 21, 765, 486.1, 1019.7, 1052.8 },
    { "Waitangi, Chathams", -4395000, -17656000, 2028, 9, 30, 825, 425.8, 1177.4, 1206.4 },
};

// Computed from WMM2025 with NOAA's coefficients, and the convergence of EPSG:2193: grid less magnetic, degrees.
static const struct {
  const char *place;
  int lat, lon, year;
  double degrees;
} norths[] = {
  { "Cape Reinga", -3443000, 17268000, 2027, 18.50 },
  { "Auckland", -3685000, 17476000, 2027, 21.40 },
  { "East Cape", -3769000, 17855000, 2027, 24.70 },
  { "Tongariro", -3920000, 17556000, 2027, 23.56 },
  { "Wellington", -4129000, 17478000, 2027, 24.48 },
  { "Nelson", -4127000, 17328000, 2027, 23.26 },
  { "Christchurch", -4353000, 17264000, 2027, 24.49 },
  { "Aoraki", -4359000, 17014000, 2027, 22.37 },
  { "Queenstown", -4503000, 16866000, 2027, 22.21 },
  { "Queenstown", -4503000, 16866000, 2030, 25.54 - 3.07 },
  { "Milford Sound", -4467000, 16793000, 2027, 21.23 },
  { "Dusky Sound", -4580000, 16645000, 2027, 20.77 },
  { "Dusky Sound", -4580000, 16645000, 2025, 25.30 - 4.71 },
  { "Oban", -4690000, 16813000, 2027, 23.38 },
  { "South Cape", -4729000, 16753000, 2027, 23.17 },
  { "Waitangi, Chathams", -4395000, -17656000, 2027, 26.21 },
};

int main(void) {
  for (unsigned i = 0; i < sizeof suns / sizeof *suns; i++) {
    SkyTimes t = sky_times(suns[i].year, suns[i].month, suns[i].day, suns[i].lat, suns[i].lon, suns[i].offset);
    CHECK(t.sunrise >= suns[i].sunrise - 1 && t.sunrise <= suns[i].sunrise + 1, "%s, %d-%d: sunrise %d, not %.1f",
        suns[i].place, suns[i].year, suns[i].month, t.sunrise, suns[i].sunrise);
    CHECK(t.sunset >= suns[i].sunset - 1 && t.sunset <= suns[i].sunset + 1, "%s, %d-%d: sunset %d, not %.1f",
        suns[i].place, suns[i].year, suns[i].month, t.sunset, suns[i].sunset);
    CHECK(t.dark >= suns[i].dark - 1 && t.dark <= suns[i].dark + 1, "%s, %d-%d: dark %d, not %.1f",
        suns[i].place, suns[i].year, suns[i].month, t.dark, suns[i].dark);
  }
  // The watch goes on holiday too.
  SkyTimes london = sky_times(2027, 6, 21, 5150000, -13000, 60);
  NEAR(london.sunrise, 4 * 60 + 43, 2);
  NEAR(london.sunset, 21 * 60 + 21, 2);
  SkyTimes north = sky_times(2027, 6, 21, 7800000, 1500000, 120);
  SAME(north.sunset, SKY_NEVER);
  for (int lon = -18000000; lon <= 18000000; lon += 3700000) {
    for (int day = 1; day <= 28; day += 3) {
      SkyTimes t = sky_times(2026 + day / 3, 1 + day % 12, day, -4400000, lon, lon / 100000 * 4);
      CHECK(t.sunrise > 200 && t.sunrise < 520 && t.sunset > 960 && t.dark > t.sunset, "at %d: %d %d %d", lon, t.sunrise, t.sunset, t.dark);
    }
  }

  for (unsigned i = 0; i < sizeof norths / sizeof *norths; i++) {
    double degrees = sky_grid_north(norths[i].year, 1, norths[i].lat, norths[i].lon) * 360.0 / TRIG_MAX_ANGLE;
    CHECK(degrees > norths[i].degrees - 0.06 && degrees < norths[i].degrees + 0.06, "%s, %d: %.3f, not %.2f",
        norths[i].place, norths[i].year, degrees, norths[i].degrees);
  }

  // London, Sydney, Suva.
  SAME(sky_grid_north(2027, 1, 5150000, 10000), 0);
  SAME(sky_grid_north(2027, 1, -3390000, 15120000), 0);
  SAME(sky_grid_north(2027, 1, -1810000, 17840000), 0);

  static const struct { int e, n, degrees; } ways[] = {
    { 0, 5, 0 }, { 3, 3, 45 }, { 100000, 0, 90 }, { 700, -700, 135 }, { 0, -40000, 180 }, { -9, 0, 270 }, { -2000000, 2000000, 315 },
  };
  for (unsigned i = 0; i < sizeof ways / sizeof *ways; i++) NEAR(geo_bearing(ways[i].e, ways[i].n) * 360.0 / TRIG_MAX_ANGLE, ways[i].degrees, 0.3);
  SAME(geo_length(3, 4), 5);
  SAME(geo_length(-30000, 40000), 50000);
  SAME(geo_root(4294967295u), 65536);
  return DONE();
}
