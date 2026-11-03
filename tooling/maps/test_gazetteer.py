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
        self.assertEqual(p["alt"], [{"name": "Recorded Name", "status": "Unofficial Recorded"},
                                    {"name": "Old Name", "status": "Unofficial Replaced"}])
        self.assertEqual((got["11"]["properties"]["official"], "alt" in got["11"]["properties"]), (False, False))
        self.assertEqual(counts["official"], 1)
        self.assertEqual(got["10"]["geometry"]["coordinates"], [170.1418, -43.595])

    def test_antarctic_undersea_and_discontinued_names_are_dropped(self):
        got, counts, _ = self.build([
            row(1, 1, "Ross Thing", "Official Approved", crd_datum="RSRGD2000"),
            row(2, 2, "Deep Seamount", "Official Approved", gebco="Y", feat_type="Seamount", crd_latitude="-30.0", crd_longitude="178.0"),
            row(3, 3, "Gone", "Unofficial Discontinued"),
            row(4, 4, "Kept", "Official Assigned"),
            row(5, 5, "Ross Dependency", "Official Approved", crd_latitude="-60.0")])
        self.assertEqual(list(got), ["4"])
        self.assertEqual(counts["rows"], 5)

    def test_undersea_is_decided_per_feature_and_coastal_reefs_stay(self):
        got, _, _ = self.build([
            # Only the replaced name is flagged, yet the whole seamount is offshore.
            row(1, 40, "Brothers Seamount", "Official Approved", feat_type="Seamount", crd_latitude="-30.0", crd_longitude="178.0"),
            row(2, 40, "Brothers Volcano", "Unofficial Replaced", gebco="N", feat_type="Seamount", crd_latitude="-30.0", crd_longitude="178.0"),
            # A flagged official reef name must not hand the feature to its replaced name.
            row(3, 41, "Oturori Rock", "Official Assigned", gebco="N", feat_type="Reef"),
            row(4, 41, "Capstan Rock", "Unofficial Replaced", feat_type="Reef"),
            row(5, 42, "Shore", "Official Approved")])  # named land at the same spot, so the reef is coastal
        self.assertEqual(sorted(got), ["41", "42"])
        self.assertEqual((got["41"]["properties"]["name"], got["41"]["properties"]["alt"]),
                         ("Oturori Rock", [{"name": "Capstan Rock", "status": "Unofficial Replaced"}]))

    def test_features_without_a_current_name_are_dropped(self):
        got, _, _ = self.build([
            row(1, 60, "Kaitoke Aerodrome", "Unofficial Replaced"), row(2, 60, "Claris Aerodrome", "Unofficial Discontinued"),
            row(3, 61, "Kept", "Official Approved")])
        self.assertEqual(list(got), ["61"])

    def test_register_features_stay_only_within_five_km_of_named_land(self):
        land = row(1, 70, "Shore Point", "Official Approved", crd_latitude="-35.0", crd_longitude="173.0")
        near = row(2, 71, "Middle Bank", "Unofficial Recorded", gebco="N", feat_type="Bank", land_district="North Auckland",
                   crd_latitude="-35.02", crd_longitude="173.0")  # about 2.2 km
        far = row(3, 72, "South Ridge", "Official Approved", gebco="N", feat_type="Ridge", land_district="North Auckland",
                  crd_latitude="-35.5", crd_longitude="173.0")  # about 55 km, district notwithstanding
        got, counts, _ = self.build([land, near, far])
        self.assertEqual(sorted(got), ["70", "71"])
        self.assertEqual(counts["undersea"], 1)

    def test_an_unflagged_seafloor_neighbour_is_not_land(self):
        at = dict(crd_latitude="-42.6", crd_longitude="173.8")
        got, _, _ = self.build([
            row(1, 80, "Kahutara Spur", "Official Approved", feat_type="Spur", **at),  # unflagged, but spurs are seafloor
            # Two flagged spurs elsewhere make Spur a mostly-register (seafloor) type.
            row(2, 81, "Other Spur", "Official Approved", feat_type="Spur", gebco="N", crd_latitude="-40.0"),
            row(5, 84, "Third Spur", "Official Approved", feat_type="Spur", gebco="N", crd_latitude="-39.0"),
            row(3, 82, "Kaikoura Canyon", "Official Approved", feat_type="Canyon", gebco="N", **at),
            row(4, 83, "Far Hill", "Official Approved", crd_latitude="-41.0", crd_longitude="173.8"),
            row(6, 85, "Tasman Sea", "Official Approved", feat_type="Sea", crd_latitude="-39.0", crd_longitude="165.0")])
        self.assertIn("85", got, "sea labels are offshore by nature and stay")
        self.assertNotIn("82", got)
        self.assertNotIn("80", got, "an unflagged spur far from land is offshore too")
        self.assertIn("83", got)

    def test_described_undersea_features_with_land_type_names_are_seafloor(self):
        got, _, _ = self.build([
            row(1, 90, "Twin Hill", "Official Approved", crd_latitude="-40.07", crd_longitude="167.98",
                info_description="A small volcanic hill on Challenger Plateau, rising from maximum depth 950m."),
            row(2, 91, "Megabrick Hill", "Official Approved", gebco="N", crd_latitude="-40.08", crd_longitude="167.98"),
            row(3, 92, "Dagg Ridge", "Official Approved", feat_type="Ridge", info_description="Fiordland slope.",
                crd_latitude="-45.0", crd_longitude="166.5"),
            row(4, 93, "Real Hill", "Official Approved", info_description="A hill on the slope above the river.",
                crd_latitude="-43.0", crd_longitude="171.0")])
        self.assertEqual(list(got), ["93"])

    def test_current_names_lead_replaced_ones_and_the_newest_official_leads(self):
        got, _, _ = self.build([
            row(1, 50, "Okorewa", "Unofficial Replaced"), row(2, 50, "Ōkōrewa", "Unofficial Collected"),
            row(3, 51, "Wanganui", "Official Approved"), row(9, 51, "Whanganui", "Official Assigned")])
        self.assertEqual(got["50"]["properties"]["name"], "Ōkōrewa")
        recorded, _, _ = self.build([row(1, 52, "Cannibal Cove", "Unofficial Recorded"),
                                     row(50100, 52, "Anahau", "Unofficial Collected")])
        self.assertEqual((recorded["52"]["properties"]["name"], recorded["52"]["properties"]["alt"][0]["name"]),
                         ("Cannibal Cove", "Anahau"))
        self.assertEqual((got["51"]["properties"]["name"], got["51"]["properties"]["alt"][0]["name"]),
                         ("Whanganui", "Wanganui"))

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
