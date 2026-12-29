import io
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
import urllib.parse

import dataset_zstd
import doc_national as dn

LICENCE_TEXT = ("<p>must acknowledge the Crown copyright, per: <a href='https://data.linz.govt.nz/license/"
                "attribution-4-0-international/'>Creative Commons Attribution 4.0 International</a></p>"
                "<img src='https://i.creativecommons.org/l/by/3.0/88x31.png'/>")


def track(oid, floc, coords=((172.5, -41.0), (172.6, -41.1))):
    return {"type": "Feature", "id": oid, "geometry": {"type": "LineString", "coordinates": [list(c) for c in coords]},
            "properties": {"OBJECTID": oid, "FlocID": floc, "GlobalID": f"g-{oid}", "TechObjectName": f"T{oid}",
                           "DataCaptureAccuracyStr": "GPS", "CharName2": "USER_STATUS", "CharValue2": "OPEN"}}


def point(oid, floc):
    return {"type": "Feature", "id": oid, "geometry": {"type": "Point", "coordinates": [173.0, -41.0]},
            "properties": {"OBJECTID": oid, "FlocID": floc, "GlobalID": f"g-{oid}", "TechObjectName": f"P{oid}",
                           "SubObjectType": "Campsite", "GeometrySource": "GPS"}}


class FakeArcGis:
    """Answers the snapshot's queries from feature lists; `mutate` changes the source mid-snapshot."""

    def __init__(self, features, page_size=2, licence=LICENCE_TEXT):
        self.features, self.page_size, self.licence, self.calls, self.mutate = features, page_size, licence, [], None

    def __call__(self, request, timeout):
        url = request.full_url
        self.calls.append(url)
        if self.mutate and len(self.calls) == self.mutate[0]:
            self.mutate[1](self)
        key = next(k for k, (service, item, _) in dn.LAYERS.items() if service in url or item in url)
        features = self.features[key]
        parsed = urllib.parse.urlparse(url)
        q = dict(urllib.parse.parse_qsl(parsed.query))
        if "sharing/rest" in url:
            body = {"id": dn.LAYERS[key][1], "title": f"DOC {key}", "licenseInfo": self.licence,
                    "accessInformation": "DOC, © Crown", "modified": 1792367870000}
        elif not parsed.path.endswith("/query"):
            body = {"serviceItemId": dn.LAYERS[key][1], "objectIdField": "OBJECTID", "maxRecordCount": self.page_size,
                    "editingInfo": {"dataLastEditDate": 1793643486473 + len(features)}}
        elif q.get("returnCountOnly"):
            body = {"count": len(features)}
        elif q.get("returnIdsOnly"):
            body = {"objectIdFieldName": "OBJECTID", "objectIds": [f["id"] for f in features]}
        else:
            ordered = sorted(features, key=lambda f: f["id"])
            start = int(q["resultOffset"])
            body = {"type": "FeatureCollection", "features": ordered[start:start + int(q["resultRecordCount"])]}
        return io.BytesIO(json.dumps(body).encode())


class DocNationalTests(unittest.TestCase):
    def setUp(self):
        self.dir = Path(self.enterContext(TemporaryDirectory()))
        self.features = {"tracks": [track(3, "B-TK1"), track(1, "A-TK1"), track(2, "A-TK2")],
                         "huts": [point(10, "H-1")], "campsites": [point(20, "C-1"), point(21, "C-2")]}

    def snapshot(self, fake):
        f = dn.Fetcher(self.dir / "raw", opener=fake, sleep=lambda s: None)
        layers = {key: dn.fetch_layer(f, key) for key in dn.LAYERS}
        lock = {"name": "doc-test", "snapshot": "2026-11-03", "fetchFinished": "2026-11-03T06:00:00Z",
                "attribution": dn.attribution("2026-11-03"), "layers": layers, "requests": f.requests}
        return lock, dn.build(lock, self.dir / "raw", self.dir / "out")

    def test_pages_are_pinned_and_rebuilds_are_byte_identical(self):
        fake = FakeArcGis(self.features)
        lock, outputs = self.snapshot(fake)
        self.assertEqual(lock["layers"]["tracks"]["pages"], ["tracks-page-0", "tracks-page-2"])
        self.assertTrue(all("sha256" in r and r["bytes"] > 0 for r in lock["requests"]))
        first = (self.dir / "out/doc-tracks.geojson").read_bytes()
        self.assertEqual(dn.build(lock, self.dir / "raw", self.dir / "again"), outputs)
        self.assertEqual((self.dir / "again/doc-tracks.geojson").read_bytes(), first)
        self.assertEqual(outputs["tracks"], {"file": "doc-tracks.geojson", "bytes": len(first),
                                             "sha256": dn.sha(first), "features": 3, "vertices": 6,
                                             "duplicatesDropped": []})
        self.assertTrue(lock["layers"]["huts"]["licence"]["showsCcBy30Badge"])

    def test_output_uses_the_fixture_schema(self):
        self.snapshot(FakeArcGis(self.features))
        tracks = json.loads((self.dir / "out/doc-tracks.geojson").read_text())["features"]
        self.assertEqual([t["id"] for t in tracks], ["doc:A-TK1", "doc:A-TK2", "doc:B-TK1"])
        p = tracks[0]["properties"]
        self.assertEqual((p["assetId"], p["name"], p["clipped"]), ("A-TK1", "T1", False))
        self.assertEqual(p["characteristics"], {"USER_STATUS": ["OPEN"]})
        self.assertEqual(p["quality"], {"DataCaptureAccuracyStr": "GPS"})
        self.assertEqual(p["rawProperties"]["OBJECTID"], 1)
        camp = json.loads((self.dir / "out/doc-campsites.geojson").read_text())["features"][0]
        self.assertEqual((camp["properties"]["kind"], camp["properties"]["quality"]), ("campsites", {"GeometrySource": "GPS"}))

    def test_tampered_raw_page_is_rejected(self):
        lock, _ = self.snapshot(FakeArcGis(self.features))
        (self.dir / "raw/huts-page-0.json").write_text('{"features": []}')
        with self.assertRaisesRegex(SystemExit, "huts-page-0 does not match"):
            dn.build(lock, self.dir / "raw", self.dir / "out")

    def test_source_change_during_snapshot_is_rejected(self):
        fake = FakeArcGis(self.features)
        fake.mutate = (6, lambda f: f.features["tracks"].append(track(4, "Z-TK1")))
        with self.assertRaisesRegex(SystemExit, "changed during the snapshot|not exactly"):
            self.snapshot(fake)

    def test_changed_licence_text_stops_the_snapshot(self):
        with self.assertRaisesRegex(SystemExit, "licence text changed"):
            self.snapshot(FakeArcGis(self.features, licence="<p>All rights reserved</p>"))

    def test_duplicate_assets_collapse_to_the_most_complete_record(self):
        sparse, full = track(5, "A-TK1"), track(4, "A-TK1")
        sparse["properties"]["CharValue2"] = None
        self.features["tracks"] += [sparse]
        self.features["tracks"][1] = full  # same FlocID as sparse, more fields filled in
        _, outputs = self.snapshot(FakeArcGis(self.features))
        self.assertEqual(outputs["tracks"]["duplicatesDropped"], [{"id": "doc:A-TK1", "kept": "g-4", "dropped": ["g-5"]}])
        tracks = json.loads((self.dir / "out/doc-tracks.geojson").read_text())["features"]
        self.assertEqual([t["properties"]["globalId"] for t in tracks], ["g-4", "g-2", "g-3"])

    def test_identity_collisions_and_bad_geometry_are_rejected(self):
        self.features["tracks"].append(track(4, "A-TK1", coords=((172.5, -41.0), (172.7, -41.2))))
        with self.assertRaisesRegex(ValueError, "FlocID collision with differing geometry"):
            self.snapshot(FakeArcGis(self.features))
        for bad in (None, {"type": "Point", "coordinates": [1, 2]},
                    {"type": "LineString", "coordinates": [[1, 2]]},
                    {"type": "LineString", "coordinates": [[1, 2], [200, 2]]}):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                dn.normalise({**track(9, "X"), "geometry": bad}, "tracks")

    def test_dataset_config_names_every_file_and_source(self):
        lock, _ = self.snapshot(FakeArcGis(self.features))
        config = dn.dataset_config(lock, self.dir / "out")
        self.assertEqual([f["id"] for f in config["files"]], ["tracks", "huts", "campsites"])
        self.assertEqual({s["licence"] for s in config["sources"]}, {"CC-BY-4.0"})
        self.assertIn("2026-11-03", config["attribution"])
        self.assertIn("© Crown copyright", config["attribution"])
        dn.write_dataset(lock, self.dir / "out")
        self.assertEqual(json.loads((self.dir / "out/dataset.json").read_text()), config)
        for f in config["files"]:
            content = Path(f["path"]).read_bytes()
            dataset_zstd.check(Path(f["path"] + ".zst").read_bytes(), dn.sha(content), len(content))


if __name__ == "__main__":
    unittest.main()
