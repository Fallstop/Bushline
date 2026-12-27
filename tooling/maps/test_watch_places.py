"""Offline tests for the watch's walks and places (synthetic lines; no data files but the golden routes)."""
import json
import math
import struct
import tempfile
import unittest
from pathlib import Path

import numpy as np

import watch_places as wp
import watch_sources as sources
from watch_lines import Line, Stated, join, over_tracks, to_a_road
from watch_route import FINISH, NO_TRACK, Mark, Route, Stop, encode, encode_simplified
from watch_stops import CAMPSITE, HUT, SADDLE, SHELTER, Spot, Spots, plain, same_place, shorten, tidy

GOLDEN = Path(__file__).resolve().parents[2] / "pebble/test/golden/routes.json"


SIMPLIFIED = GOLDEN.with_name("simplified.json")


def given(case: dict) -> Route:
    fields = case["input"]
    return Route(**{**fields, "stops": tuple(Stop(**s) for s in fields["stops"]),
                    "marks": tuple(Mark(m["from"], m["to"], m["kind"]) for m in fields["marks"])})


def decode(data: bytes) -> dict:
    at = 0

    def take(form):
        nonlocal at
        values = struct.unpack_from("<" + form, data, at)
        at += struct.calcsize("<" + form)
        return values if len(values) > 1 else values[0]

    def str8():
        nonlocal at
        size = take("B")
        at += size
        return data[at - size:at].decode()

    def varint():
        value = shift = 0
        while True:
            byte = take("B")
            value |= (byte & 127) << shift
            shift += 7
            if byte < 128:
                return -(value + 1 >> 1) if value & 1 else value >> 1

    version, flags = take("BB")
    route = {"version": version, "loop": bool(flags & 2), "name": str8()}
    route["metres"], route["climb"], route["descent"], route["minutes"], route["shift"], *origin, count = take("IHHHBiiH")
    x = y = 0
    route["points"] = []
    for _ in range(count):
        x, y = x + varint(), y + varint()
        route["points"].append((origin[0] + (x << route["shift"]), origin[1] + (y << route["shift"])))
    route["heights"] = [take("h") for _ in range(take("B"))]
    assert bool(route["heights"]) == bool(flags & 1)
    route["stops"] = [(*take("IBI"), str8()) for _ in range(take("B"))]
    route["marks"] = [take("IIB") for _ in range(take("B"))]
    assert at == len(data), "bytes left over"
    return route


def length(points):
    return sum(math.dist(a, b) for a, b in zip(points, points[1:]))


class Encoding(unittest.TestCase):
    def test_golden_lines_at_full_detail_simplify_to_their_bytes(self):
        for case in json.loads(SIMPLIFIED.read_text()):
            self.assertEqual(encode_simplified(given(case))[0].hex(), case["hex"], case["input"]["name"])

    def test_golden_routes_encode_to_their_bytes_and_decode_to_their_input(self):
        golden = json.loads(GOLDEN.read_text())
        self.assertEqual(len(golden), 6)
        for case in golden:
            route = given(case)
            data = encode(route)
            self.assertEqual(data.hex(), case["hex"], route.name)
            got = decode(data)
            self.assertTrue(route.name.startswith(got["name"]))
            self.assertLessEqual(len(got["name"].encode()), 40)
            for field in ("metres", "climb", "descent", "minutes", "loop", "heights"):
                self.assertEqual(got[field], case["input"][field], field)
            for (e, n), (x, y) in zip(got["points"], route.points, strict=True):
                self.assertLess(max(abs(e - x), abs(n - y)), 1 << got["shift"])
            self.assertEqual([s[:3] for s in got["stops"]], [(s["along"], s["kind"], s["id"]) for s in case["input"]["stops"]])
            self.assertEqual(got["marks"], [(m["from"], m["to"], m["kind"]) for m in case["input"]["marks"]])

    def test_a_long_route_is_simplified_until_it_fits_and_keeps_its_length(self):
        points = [(1500000 + i * 20, 5400000 + 300 * math.sin(i / 3) + 40 * math.sin(i * 1.7)) for i in range(5000)]
        route = Route("Long", points, length(points), 0, 0, 0, stops=(Stop(length(points), FINISH, 0, "Finish"),))
        data, tolerance = encode_simplified(route)
        got = decode(data)
        self.assertLessEqual(len(data), 4096)
        self.assertLessEqual(len(got["points"]), 900)
        self.assertGreater(tolerance, 5)
        self.assertEqual(got["metres"], round(length(points)))
        self.assertEqual(got["shift"], 1)

    def test_what_does_not_fit_is_refused(self):
        with self.assertRaises(ValueError):
            encode(Route("Dot", [(0, 0)], 0, 0, 0, 0))
        with self.assertRaises(ValueError):
            encode(Route("Heights", [(0, 0), (1, 1)], 1, 0, 0, 0, heights=(1, 2, 3)))
        for still in (Route("Still", [(0, 0), (0.4, 0.4)], 1, 0, 0, 0), Route("No way", [(0, 0), (9, 0)], 0.4, 0, 0, 0)):
            with self.assertRaisesRegex(ValueError, "nowhere"):
                encode(still)


class Joining(unittest.TestCase):
    def test_parts_in_any_order_and_direction_start_at_the_road(self):
        parts = [[(2000, 0), (1000, 0)], [(3000, 50), (2010, 0)], [(0, 0), (1000, 0)]]
        line = join(parts, roads=[[(3000, 100), (3500, 100)]])
        self.assertEqual((line.points[0], line.points[-1]), ((3000, 50), (0, 0)))
        self.assertAlmostEqual(length(line.points), 3000, delta=5)
        self.assertEqual((line.gaps, line.loop, line.start), ([], False, "known"))

    def test_a_gap_is_crossed_straight_and_marked_where_it_is(self):
        parts = [[(1300, 0), (3000, 0)], [(0, 0), (1000, 0)]]
        line = join(parts, roads=[[(0, 50), (-500, 50)]])
        self.assertEqual(line.points, [(0, 0), (1000, 0), (1300, 0), (3000, 0)])
        self.assertEqual(line.gaps, [(1000, 1300)])
        self.assertEqual(line.reversed().gaps, [(1700, 2000)])

    def test_a_gap_is_not_crossed_for_a_scrap_or_between_separate_walks(self):
        scrap = [[(0, 0), (1000, 0)], [(1300, 0), (1400, 0)]]
        self.assertEqual(join(scrap).points, [(0, 0), (1000, 0)])
        walks = [[(0, 0), (1000, 0)], [(1100, 0), (3000, 0)]]
        self.assertEqual(length(join(walks, stated=Stated(several=True)).points), 1900)

    def test_a_line_may_stop_where_a_gap_too_wide_to_cross_begins(self):
        parts = [[(0, 0), (3000, 0)], [(3000, 0), (6000, 0)], [(3000, 0), (3000, 200)], [(9000, 0), (10000, 0)]]
        line = join(parts)
        self.assertEqual((length(line.points), line.gaps), (6000, []))

    def test_a_side_trip_that_meets_the_line_part_way_is_left_out(self):
        line = join([[(0, 0), (2000, 0), (5000, 0)], [(2500, 5), (2500, 400)]])
        self.assertAlmostEqual(length(line.points), 5000, delta=1)

    def test_a_loop_starts_and_ends_by_the_road(self):
        ring = [(500 * math.cos(a), 500 * math.sin(a)) for a in np.linspace(0, math.tau, 60)]
        ring[-1] = ring[0]
        line = join([ring], roads=[[(-600, -100), (-600, 100)]])
        self.assertTrue(line.loop)
        self.assertEqual(line.points[0], line.points[-1])
        self.assertLess(math.dist(line.points[0], (-500, 0)), 60)
        self.assertAlmostEqual(length(line.points), length(ring), delta=1)

    def test_a_loop_on_a_tail_comes_back_down_the_tail_and_a_small_one_does_not(self):
        square = lambda size: [(1000, 0), (1000 + size, 0), (1000 + size, size), (1000, size), (1000, 0)]
        line = join([[(0, 0), (1000, 0)], square(500)])
        self.assertTrue(line.loop)
        self.assertEqual((line.points[0], line.points[-1], length(line.points)), ((0, 0), (0, 0), 4000))
        line = join([[(0, 0), (1000, 0)], square(100)])
        self.assertFalse(line.loop)
        self.assertEqual((line.points[-1], length(line.points)), ((1000, 0), 1400))

    def test_a_track_from_road_to_road_is_not_ended_round_a_side_loop(self):
        nature = [(9400, 0), (9400, 400), (9800, 400), (9800, 0), (9400, 0)]
        line = join([[(0, 0), (9400, 0)], nature, [(9400, 0), (9400, -600)]], [[(-9, 50), (-9, -50)], [(9400, -603), (9500, -603)]],
                    Stated(11500, "one way"))
        self.assertEqual({line.points[0], line.points[-1]}, {(0, 0), (9400, -600)})
        self.assertAlmostEqual(length(line.points), 10000, delta=1)

    def test_a_walk_starts_where_it_comes_nearest_to_a_road_the_map_has_not_to_its_end(self):
        ring = [(2000, 0), (2150, 80), (2200, 0), (2150, -80), (2000, 0)]
        line = join([[(0, 0), (2000, 0)], ring], [[(2440, -500), (2440, 500)]])
        self.assertEqual((line.points[0], line.points[-1], line.start), ((2200, 0), (0, 0), "known"))
        far = join([[(0, 0), (2000, 0)], ring], [[(3700, -500), (3700, 500)]])
        self.assertNotIn((2200, 0), (far.points[0], far.points[-1]))

    def test_the_part_that_starts_at_a_road_comes_before_a_longer_one_that_does_not(self):
        line = join([[(0, 0), (3700, 0)], [(3000, 3000), (7300, 3000)]], [[(-20, -50), (-20, 50)]], marker=(3000, 3000))
        self.assertEqual((line.points[0], line.points[-1]), ((0, 0), (3700, 0)))

    def test_the_stated_distance_picks_the_way_through_a_network(self):
        parts = [[(0, 0), (1000, 0)], [(1000, 0), (2000, 0)], [(1000, 0), (1000, 3000)]]
        roads = [[(0, 50), (-500, 50)]]
        self.assertEqual(join(parts, roads).points[-1], (1000, 3000))
        self.assertEqual(join(parts, roads, Stated(4000, "return")).points[-1], (2000, 0))
        self.assertEqual(join(parts, roads, Stated(4000, "one way")).points[-1], (1000, 3000))


    def test_a_gap_is_filled_by_a_track_of_the_map_that_is_not_much_longer(self):
        line = Line([(0, 0), (1000, 0), (2000, 0), (3000, 0)], [(1000, 2000)])
        track = [(1000, -5), (1500, 300), (2000, 5)]
        filled = over_tracks(line, [track, [(1200, 0), (1300, 900)]])
        self.assertEqual(filled.gaps, [])
        self.assertIn((1500, 300), filled.points)
        self.assertAlmostEqual(length(filled.points), 2000 + length(track), delta=20)
        # One that goes a long way round, or only part of the way, is no help. What comes after keeps its place.
        for way in ([(1000, 0), (1500, 1500), (2000, 0)], [(1000, 0), (1500, 0)]):
            self.assertEqual(over_tracks(line, [way]).gaps, [(1000, 2000)])
        two = Line([(0, 0), (1000, 0), (2000, 0), (3000, 0)], [(0, 1000), (2000, 3000)])
        (start, end), = over_tracks(two, [[(0, 0), (500, 300), (1000, 0)]]).gaps
        self.assertAlmostEqual(start, 1000 + 2 * math.dist((0, 0), (500, 300)), delta=1)
        self.assertAlmostEqual(end - start, 1000)

    def test_a_line_that_stops_a_little_short_of_a_road_goes_on_to_it_by_track_if_doc_says_it_is_that_long(self):
        line, roads = Line([(0, 0), (20000, 0)]), [[(0, -50), (0, 50)], [(21000, 1000), (21000, 3000)]]
        tracks = [[(15000, 0), (20000, 0), (20000, 1000)], [(20000, 1000), (21000, 1000)], [(20000, 0), (20000, -9000)]]
        self.assertEqual(to_a_road(line, tracks, roads, Stated(22500, "one way")).points[-2:], [(20000, 1000), (21000, 1000)])
        self.assertAlmostEqual(length(to_a_road(line, tracks, roads, Stated(22500)).points), 22000)
        for stated in (Stated(), Stated(20500), Stated(25000), Stated(22500, "return")):
            self.assertEqual(to_a_road(line, tracks, roads, stated), line)
        self.assertEqual(to_a_road(line, tracks[1:], roads[:1], Stated(22500)), line)

    def test_a_filled_gap_does_not_go_out_and_back(self):
        # The track comes to what DOC drew 300 m short of its loose end.
        line = Line([(0, 0), (1000, 0), (2000, 0), (1700, 0), (1700, 1000), (1700, 2000), (1700, 3000)], [(1000, 2000), (3300, 4300)])
        filled = over_tracks(line, [[(1000, 0), (1500, 100), (1700, 5), (2000, 5)]])
        self.assertLess(max(x for x, _ in filled.points), 1730)
        self.assertAlmostEqual(length(filled.points), 1000 + length([(1000, 0), (1500, 100), (1700, 0)]) + 3000, delta=20)
        (start, end), = filled.gaps
        self.assertAlmostEqual(end - start, 1000)
        self.assertAlmostEqual(length(filled.points) - end, 1000, delta=0.1)


class Sources(unittest.TestCase):
    def test_a_part_that_is_only_a_dot_is_no_part(self):
        def walk(*parts):
            return {"id": "doc-walk:a", "properties": {"name": "A", "marker": [172, -42]},
                    "geometry": {"type": "MultiLineString", "coordinates": parts}}
        line, dot = [[172, -42], [172.01, -42]], [[172, -42], [172.00001, -42]]
        with tempfile.TemporaryDirectory() as folder:
            Path(folder, "guide-walks.geojson").write_text(json.dumps({"features": [walk(dot, line, [], line[:1]), walk(dot)]}))
            self.assertEqual([len(parts) for _, parts in sources.guide_walks(Path(folder))], [1, 0])


class Stops(unittest.TestCase):
    LINE = Line([(0, 0), (10000, 0)])

    def test_order_distance_and_what_counts_as_near(self):
        spots = Spots([Spot(HUT, 1, "Far Hut", (3000, 401)), Spot(HUT, 2, "Near Hut", (6000, 390)), Spot(SADDLE, 0, "Low Saddle", (2000, 100)),
                       Spot(SADDLE, 0, "High Saddle", (4000, 200)), Spot(SHELTER, 3, "Day Shelter", (500, 0))])
        self.assertEqual([(s.along, s.kind, s.name) for s in spots.stops(self.LINE)],
                         [(500, SHELTER, "Day Shelter"), (2000, SADDLE, "Low Saddle"), (6000, HUT, "Near Hut"), (10000, FINISH, "Finish")])

    def test_a_campsite_by_its_hut_is_one_stop_and_another_name_is_two(self):
        spots = Spots([Spot(CAMPSITE, 1, "Tōtara Great Walk Campsite", (5100, 0)), Spot(HUT, 2, "Totara Hut", (5000, 0)),
                       Spot(CAMPSITE, 3, "Beech Campsite", (5050, 0))])
        self.assertEqual([s.id for s in spots.stops(self.LINE)], [2, 3, 0])

    def test_a_line_that_ends_at_a_hut_has_no_other_finish(self):
        stops = Spots([Spot(HUT, 7, "Top Hut", (9900, 50))]).stops(self.LINE)
        self.assertEqual([(s.kind, s.id) for s in stops], [(HUT, 7)])

    def test_a_short_walk_from_a_hut_does_not_end_at_it(self):
        stops = Spots([Spot(HUT, 7, "Road Hut", (10, 0))]).stops(Line([(0, 0), (150, 0)]))
        self.assertEqual([(s.along, s.kind) for s in stops], [(10, HUT), (150, FINISH)])

    def test_a_saddle_past_the_last_hut_is_not_where_a_line_ends(self):
        for saddle in ((9950, 0), (10050, 0)):
            stops = Spots([Spot(HUT, 7, "Top Hut", (saddle[0] - 50, 50)), Spot(SADDLE, 0, "Low Saddle", saddle)]).stops(self.LINE)
            self.assertEqual([(s.kind, s.id) for s in stops], [(HUT, 7)])

    def test_a_hut_on_the_tail_of_a_loop_is_passed_twice(self):
        spots = Spots([Spot(HUT, 1, "Car Park Hut", (200, 0)), Spot(HUT, 2, "Tail Hut", (3000, 100)), Spot(HUT, 3, "Far Hut", (7000, 0))])
        points = [(0, 0), (5000, 0), (5000, 2000), (7000, 2000), (7000, 0), (5000, 0), (0, 0)]
        self.assertEqual([(s.along, s.id) for s in spots.stops(Line(points, loop=True))],
                         [(200, 1), (3000, 2), (11000, 3), (15000, 2), (18000, 0)])

    def test_of_two_huts_with_one_name_the_plain_one_is_the_stop(self):
        spots = Spots([Spot(HUT, 1, "Julia Hut (old)", (5000, 0)), Spot(HUT, 2, "Julia Hut", (5100, 0))])
        self.assertEqual([s.id for s in spots.stops(self.LINE)], [2, 0])

    def test_the_finish_is_kept_when_there_are_too_many(self):
        letters = "abcdefghijklmnopqrstuvwxyz"
        stops = Spots([Spot(HUT, i + 1, f"{c * 3} Hut", (i * 300, 0)) for i, c in enumerate(letters)]).stops(self.LINE)
        self.assertEqual((len(stops), stops[-1].kind), (24, FINISH))
        at_end = [Spot(CAMPSITE, 99, "Last Campsite", (10000, 0))]
        stops = Spots(at_end + [Spot(HUT, i + 1, f"{c * 3} Hut", (i * 300, 0)) for i, c in enumerate(letters)]).stops(self.LINE)
        self.assertEqual((len(stops), stops[-1].kind), (24, FINISH))

    def test_a_hut_up_a_side_track_is_a_stop_if_doc_tells_of_it_and_says_how_far_off_it_is(self):
        spots = Spots([Spot(HUT, 1, "Anchorage Hut", (3000, 658)), Spot(HUT, 2, "Port William Hut", (5000, 1443)), Spot(HUT, 3, "Other Hut", (6000, 700)),
                       Spot(HUT, 4, "Distant Hut", (7000, 1501)), Spot(HUT, 5, "Car Park Hut", (100, 700))])
        text = "Stay at Anchorage Hut, Port William Hut, Distant Hut or Car Park Hut."
        self.assertEqual([s.name for s in spots.stops(self.LINE, text)], ["Anchorage Hut, 650 m off", "Port William Hut, 1.4 km off", "Finish"])
        self.assertEqual([s.name for s in spots.stops(self.LINE)], ["Finish"])

    def test_a_walk_named_for_a_hut_that_stops_short_of_it_ends_with_how_far_off_it_is(self):
        spots = Spots([Spot(HUT, 1, "Angelus Hut", (10600, 250)), Spot(HUT, 2, "Speargrass Hut", (5000, 0))])
        self.assertEqual([s.name for s in spots.stops(self.LINE, "", "Angelus Hut via Speargrass Track")], ["Speargrass Hut", "Angelus Hut, 650 m off"])
        self.assertEqual([s.name for s in spots.stops(self.LINE, "", "Speargrass Track")], ["Speargrass Hut", "Finish"])
        self.assertEqual([s.name for s in spots.stops(Line(self.LINE.points[::-1]), "", "Angelus Hut via Speargrass Track")], ["Speargrass Hut", "Finish"])

    def test_the_words_say_which_way_the_walk_goes(self):
        spots = Spots([Spot(HUT, i, f"{n} Hut", (x, 0)) for i, (n, x) in enumerate((("Alder", 1000), ("Birch", 5000), ("Cedar", 9000)))])
        self.assertEqual(spots.told(self.LINE, "Cedar Hut to Birch Hut Birch Hut to Alder", ""), -3)
        self.assertEqual(spots.told(self.LINE, "Huts", "Leave Alder Hut for Birch Hut, then Cedar Hut."), 3)
        self.assertEqual(spots.told(self.LINE, "Birch Hut to Alder Hut", "Birch Hut"), -1)
        self.assertEqual(spots.told(self.LINE, "Alder Hut to Birch Hut", "Cedar and Birch huts are past Alder Hut."), 1)


class Names(unittest.TestCase):
    def test_register_codes_and_dashes_go(self):
        for given, wanted in (("Mangaturuturu Hut (RTMT)", "Mangaturuturu Hut"), ("T3: Kawhatau Base Hut", "Kawhatau Base Hut"),
                              ("Pouakai Hut (404823) 2025", "Pouakai Hut"), ("Lame Duck Hut 3PO", "Lame Duck Hut")):
            self.assertEqual(tidy(given), wanted)
        self.assertEqual(plain("Bob’s Cove – 2 – 3 hr − go"), "Bob's Cove - 2-3 hr - go")

    def test_long_names_lose_whole_words(self):
        for given, limit, wanted in (
                ("Mackintosh carpark to Lawrence Road end via Mackintosh Hut and Donald River", 40, "Mackintosh carpark to Lawrence Road end"),
                ("Angelus Hut via Pinchgut Track and Robert Ridge Route", 40, "Angelus Hut via Pinchgut Track"),
                ("Matiu/Somes Island gun emplacements track", 40, "Matiu/Somes Island gun emplacements"),
                ("Franz Josef Glacier/Kā Roimata o Hine Hukatere Walk", 40, "Franz Josef Glacier Walk"),
                ("Windy Canyon and Palmer's Track to Mt Hobson (Hirakimata)", 40, "Windy Canyon and Palmer's Track"),
                ("Harris Saddle/Tarahaka Whakatipu", 30, "Harris Saddle"), ("Forbes Hut (previously Seymour Hut)", 30, "Forbes Hut"),
                ("Mueller Hut", 30, "Mueller Hut")):
            self.assertEqual(shorten(given, limit), wanted)

    def test_same_place(self):
        self.assertTrue(same_place("Moturau Hut", "Moturau Great Walk Campsite"))
        self.assertTrue(same_place("Greyney's Shelter", "Greyneys Shelter"))
        self.assertFalse(same_place("Upper Trent Hut", "Mid Trent Hut"))
        self.assertFalse(same_place("Routeburn Shelter", "Routeburn Flats Hut", exactly=True))


class Heights(unittest.TestCase):
    def test_climb_ignores_small_changes_and_time_is_din_33466(self):
        self.assertEqual(wp.climb(np.array([100, 103, 100, 110, 107, 90.0])), (10, 20))
        self.assertAlmostEqual(wp.walking_minutes(4000, 600, 0), 150)
        self.assertAlmostEqual(wp.walking_minutes(8000, 0, 500), 150)

    def test_a_climb_does_not_count_the_ground_beside_the_track(self):
        steady = np.linspace(100, 400, 61)
        rough = steady + np.tile([0, 9, 0, -9], 16)[:61]
        self.assertGreater(wp.climb(rough)[0], 400)
        for heights in (steady, rough):
            up, down = wp.climb(wp.even(heights))
            self.assertAlmostEqual(up, 300, delta=12)
            self.assertLess(down, 12)
        self.assertEqual(list(wp.even(np.array([5.0, 7.0]))), [5, 7])

    def test_short_holes_are_filled_and_long_ones_leave_no_profile(self):
        metres = np.arange(0, 1001, 100.0)
        heights = np.array([np.nan, 10, 20, np.nan, 40, 50, 60, 70, 80, 90, 100])
        self.assertEqual(list(wp.without_holes(metres, heights)[[0, 3]]), [10, 30])
        heights[3:9] = np.nan
        self.assertIsNone(wp.without_holes(metres, heights))
        self.assertIsNotNone(wp.without_holes(metres, heights / 20))

    def test_a_walk_between_two_roads_goes_down_and_one_from_a_valley_goes_up(self):
        up = np.array([100, 200, 300.0])
        for start, told, first in (("either road", 0, 300), ("unknown", 0, 100), ("known", -1, 100), ("known", -3, 300), ("unknown", -1, 300)):
            line, heights = wp._facing(Line([(0, 0), (9, 0)], start=start), up, told)
            self.assertEqual((heights[0], line.points[0][0]), (first, 0 if first == 100 else 9), (start, told))

    def test_a_route_has_its_true_length_and_128_heights(self):
        line = Line([(0, 0), (1000, 0), (1000, 500)], [(1000, 1200)])
        got = decode(encode(wp.route("Up", line, np.linspace(100, 400, len(wp.along(line))), Spots([Spot(HUT, 9, "Hut", (1000, 480))]))))
        self.assertEqual((got["metres"], got["climb"], got["descent"], len(got["heights"])), (1500, 300, 0, 128))
        self.assertEqual((got["heights"][0], got["heights"][-1]), (100, 400))
        self.assertEqual(got["stops"], [(1480, HUT, 9, "Hut")])
        self.assertEqual(got["marks"], [(1000, 1200, NO_TRACK)])


if __name__ == "__main__":
    unittest.main()
