#include "../common/c/words.h"
#include "check.h"

#define TURN(degrees) ((degrees) * 65536 / 360)
#define SAYS(want, call, ...) READS(call(b, sizeof b, __VA_ARGS__), want)

int main(void) {
  char b[WORDS_ROOM];
  SAYS("0 m", words_distance, 0);
  SAYS("268 m", words_distance, 268);
  SAYS("999 m", words_distance, 999);
  SAYS("1.00 km", words_distance, 1000);
  SAYS("7.36 km", words_distance, 7360);
  SAYS("10.00 km", words_distance, 9996);
  SAYS("18.8 km", words_distance, 18840);
  SAYS("80 m", words_distance_coarse, 87);
  SAYS("1.20 km", words_distance_coarse, 1234);
  SAYS("1,110 m", words_height, 1106);
  SAYS("7 m", words_height, 7);
  SAYS("-3 m", words_height, -3);
  SAYS("1,000 m", words_height, 996);
  SAYS("1,106 m", words_climb, 1106);
  SAYS("3,007 m", words_climb, 3007);
  SAYS("5 min", words_walk, 0);
  SAYS("10 min", words_walk, 12);
  SAYS("20 min", words_walk, 22);
  SAYS("25 min", words_walk, 23);
  SAYS("30 min", words_walk, 28);
  SAYS("45 min", words_walk, 45);
  SAYS("1 h", words_walk, 55);
  SAYS("7½ h", words_walk, 450);
  SAYS("8¼ h", words_walk, 492);
  SAYS("9¾ h", words_walk, 590);
  SAYS("10 h", words_walk, 595);
  SAYS("24 h", words_walk, 1455);
  SAYS("20 s", words_elapsed, 20);
  SAYS("42 min", words_elapsed, 42 * 60 + 59);
  SAYS("3 h 5 min", words_elapsed, 185 * 60);
  SAYS("0 s", words_elapsed, -2);
  SAYS("45 s ago", words_age, 45);
  SAYS("0 s ago", words_age, -2);
  SAYS("1 min ago", words_age, 90);
  SAYS("4 min ago", words_age, 299);
  SAYS("119 min ago", words_age, 119 * 60);
  SAYS("3 h ago", words_age, 3 * 3600 + 1800);
  SAYS("2 days ago", words_age, 49 * 3600);
  SAYS("14:05", words_clock, 845, true);
  SAYS("00:00", words_clock, 1440, true);
  SAYS("2:05 pm", words_clock, 845, false);
  SAYS("12:00 am", words_clock, 0, false);
  SAYS("12:30 pm", words_clock, 750, false);
  SAYS("025° NE", words_bearing, TURN(25) + 1);
  SAYS("022° N", words_bearing, TURN(22) + 1);
  SAYS("023° NE", words_bearing, TURN(23) + 1);
  SAYS("337° NW", words_bearing, TURN(337) + 1);
  SAYS("338° N", words_bearing, TURN(338) + 1);
  SAYS("000° N", words_bearing, 65535);
  SAYS("270° W", words_bearing, -TURN(90));
  SAYS("BQ31 487 279", words_sheet, 1748735, 5427916);
  SAYS("BQ31 559 300", words_sheet, 1755999, 5430000);
  SAYS("AS04 840 340", words_sheet, 1084000, 6234000);
  SAYS("CK45 919 220", words_sheet, 2091999, 4722001);
  SAYS("", words_sheet, 1083999, 5427916);
  SAYS("", words_sheet, 2092000, 5427916);
  SAYS("", words_sheet, 1748735, 6234001);
  SAYS("", words_sheet, 1748735, 4722000);
  SAYS("41.28650° S", words_latitude, -4128650);
  SAYS("174.77620° E", words_longitude, 17477620);
  SAYS("176.00005° W", words_longitude, -17600005);
  return DONE();
}
