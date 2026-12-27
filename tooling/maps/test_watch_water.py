"""Offline tests for DOC's sentences on rivers and tides."""
import unittest

from watch_water import LIMIT, rivers, tides


def walk(*texts: str, title="Know before you go") -> dict:
    return {"intro": "A walk by a river.", "sections": [{"title": title, "blocks": [["p", t] for t in texts]}]}


class Water(unittest.TestCase):
    def test_nothing_is_said_where_doc_says_nothing(self):
        said = walk("The track follows the river to a hut.", "All stream crossings are bridged.", "There are no river crossings on this track.")
        self.assertEqual((rivers(said), tides(said)), ("", ""))

    def test_advice_for_anybody_anywhere_is_left_out(self):
        self.assertEqual(rivers(walk(
            "If you plan to cross unbridged rivers, know how to cross safely and be prepared for if you cannot cross.",
            "Do not cross if the river or stream is flooded, you cannot find safe entry and exit points or are unsure it’s safe.",
            "Learn river crossing skills")), "")

    def test_a_sentence_keeps_the_one_that_it_leans_on(self):
        self.assertEqual(rivers(walk("The hut has 6 bunks. You must cross Neill Creek. It can rise quickly after rain and become impassable.")),
                         "You must cross Neill Creek. It can rise quickly after rain and become impassable.")
        self.assertEqual(rivers(walk("In normal flows unbridged streams can be crossed. However, in flood they can become impassable.")),
                         "In normal flows unbridged streams can be crossed. However, in flood they can become impassable.")

    def test_the_worst_comes_first_where_there_is_no_room_for_all_and_the_order_is_docs(self):
        said = rivers(walk("There are many river crossings, and the first of them comes after two hours in the upper valley by the old hut.",
                           "The Arrow River is unbridged and impassable after rain.",
                           "Rivers here can rise quickly in rain, and the valley floods in most storms of the winter and the spring."))
        self.assertEqual(said, "The Arrow River is unbridged and impassable after rain. "
                               "Rivers here can rise quickly in rain, and the valley floods in most storms of the winter and the spring.")
        self.assertLessEqual(len(said), LIMIT)

    def test_the_same_is_not_said_twice(self):
        self.assertEqual(rivers(walk("There are unbridged stream crossings on this track.", "There is an unbridged stream crossing on this track.")),
                         "There are unbridged stream crossings on this track.")

    def test_a_drive_is_not_the_walk_but_a_river_before_the_track_is(self):
        self.assertEqual(rivers(walk("Check fords before entry.", "It is a gravel road with one unbridged ford.", title="Getting there")), "")
        self.assertEqual(rivers(walk("You need to ford Otira River to access the valley.", title="Getting there")),
                         "You need to ford Otira River to access the valley.")

    def test_tides(self):
        inlet = "Awaroa Inlet can only be crossed within 1 hour 30 minutes before and 2 hours after low tide."
        said = walk("The reefs are best seen at low tide.", inlet)
        self.assertEqual((rivers(said), tides(said)), ("", inlet))


if __name__ == "__main__":
    unittest.main()
