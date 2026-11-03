"""Offline tests for the places dataset builder (synthetic CSV; no network)."""
import csv
import io
import json
import unicodedata
import unittest
import gazetteer as g

HEAD = list(g.COLUMNS)


def csv_bytes(rows):
    buf = io.StringIO()
    w = csv.DictWriter(buf, fieldnames=HEAD)
    w.writeheader()
    for r in rows:
        w.writerow({c: r.get(c, "") for c in HEAD})
    return ("﻿" + buf.getvalue()).encode()


def row(name_id, feat_id, name, status, **kw):
    return {"name_id": str(name_id), "feat_id": str(feat_id), "name": name, "status": status, "feat_type": "Hill",
            "crd_datum": "NZGD2000", "crd_latitude": "-43.5950001", "crd_longitude": "170.1418004",
            "geom_type": "POINT", "maori_name": "No", **kw}


class Features(unittest.TestCase):
    def build(self, rows):
        body, counts = g.features(csv_bytes(rows))
        return {f["id"]: f for f in json.loads(body)["features"]}, counts, body

    def test_official_name_leads_and_other_names_become_alt(self):
        got, counts, _ = self.build([
            row(5, 10, "Old Name", "Unofficial Replaced"),
            row(6, 10, "Aoraki/Mount Cook", "Official Altered", land_district="Canterbury"),
            row(7, 10, "Recorded Name", "Unofficial Recorded"),
            row(8, 11, "Only Recorded", "Unofficial Recorded")])
        p = got["10"]["properties"]
        self.assertEqual((p["name"], p["official"], p["status"], p["district"]),
                         ("Aoraki/Mount Cook", True, "Official Altered", "Canterbury"))
        self.assertEqual(p["alt"], [{"name": "Old Name", "status": "Unofficial Replaced"},
                                    {"name": "Recorded Name", "status": "Unofficial Recorded"}])
        self.assertEqual((got["11"]["properties"]["official"], "alt" in got["11"]["properties"]), (False, False))
        self.assertEqual(counts["official"], 1)
        self.assertEqual(got["10"]["geometry"]["coordinates"], [170.1418, -43.595])

    def test_antarctic_undersea_and_discontinued_names_are_dropped(self):
        got, counts, _ = self.build([
            row(1, 1, "Ross Thing", "Official Approved", crd_datum="RSRGD2000"),
            row(2, 2, "Deep Seamount", "Official Approved", gebco="x"),
            row(3, 3, "Gone", "Unofficial Discontinued"),
            row(4, 4, "Kept", "Official Assigned")])
        self.assertEqual(list(got), ["4"])
        self.assertEqual(counts["rows"], 4)

    def test_names_are_nfc_and_output_is_ordered_by_feature_id(self):
        decomposed = unicodedata.normalize("NFD", "Taupō")
        got, _, body = self.build([row(1, 100, decomposed, "Official Approved"), row(2, 9, "Nine", "Official Approved")])
        self.assertEqual(got["100"]["properties"]["name"], "Taupō")
        self.assertEqual([f["id"] for f in json.loads(body)["features"]], ["9", "100"])
        self.assertEqual(body, g.features(csv_bytes([row(1, 100, decomposed, "Official Approved"),
                                                     row(2, 9, "Nine", "Official Approved")]))[0])

    def test_a_missing_column_stops_the_build(self):
        with self.assertRaises(SystemExit):
            g.features(b"name,status\nX,Official Approved\n")


if __name__ == "__main__":
    unittest.main()
