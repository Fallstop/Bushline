import datetime as dt
import gzip
import hashlib
import io
import json
import urllib.error
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest

import doc_guide as dg
import doc_guide_alerts as alerts
import doc_guide_fetch as fetch
import doc_guide_parse as pages
import doc_guide_photos as photos
import doc_guide_tracks as tracks

HUT_LINK = "https://www.doc.govt.nz/link/" + "a" * 32 + ".aspx"
WALK_LINK = "https://www.doc.govt.nz/link/" + "b" * 32 + ".aspx"
TRACK_B, TRACK_C = (f"{c * 8}-{c * 4}-{c * 4}-{c * 4}-{c * 12}" for c in "bc")
WALK_DETAILS = """<doc-single-category header="Walking and tramping"><template #description><p>1 hr</p>
<p>Easy to intermediate walking track</p><p>Steep near the top</p></template></doc-single-category>
<doc-single-category icon="distance"><template #description><p>12 km</p></template></doc-single-category>"""
DOC_LABEL = '&lt;a href=&quot; /footer-links/copyright/&quot;&gt;DOC&lt;/a&gt;'
NC_LABEL = '&lt;a href=&quot;https://creativecommons.org/licenses/by-nc/4.0/&quot;&gt;Creative Commons&lt;/a&gt;'
PAGE = f"""<html><head><title>Hut A: Somewhere</title></head><body><main>
<doc-introduction-text> A six-bunk hut.  </doc-introduction-text>
<doc-map search-data="Huts:100000001"></doc-map>
<doc-single-category header="Category" category-name="HutCategory"><template #description>Standard</template></doc-single-category>
<doc-single-category header="Seasonal restrictions"><template #description><p>Closed in June.</p></template></doc-single-category>
<doc-multi-category category-name="HutFacilities" :categories='[{{"name":"Heating","description":"Heating"}}]'></doc-multi-category>
<doc-fancy-image src="/globalassets/a-1200.jpg" caption="The hut Image: Jo Bloggs | {DOC_LABEL}"><doc-image alt="A red hut. "></doc-image></doc-fancy-image>
<doc-fancy-image src="/globalassets/b-1200.jpg" caption="Winter Image: Sam | {NC_LABEL}"></doc-fancy-image>
<doc-fancy-image src="/globalassets/c-1200.jpg" caption="Deck Image: Kim &#169;"></doc-fancy-image>
<doc-accordion><doc-accordion-item header-text="About this hut"><h3>History</h3><p>Built in <a href="/x">1962</a>.</p>
<ul><li>Open fire</li></ul><p><img src="/x.jpg">A view Image: Kim | &#169;</p><p>Open in Google Maps</p>
<table><tr><td>Adult</td><td>$15</td></tr></table>
<ul><li><doc-park-rec-link-tile title="Track A"><template #info1=""><b>Duration:</b> 2 hr</template></doc-park-rec-link-tile></li></ul>
</doc-accordion-item><doc-accordion-item header-text="Fees and bookings"><p>$15 a night.</p></doc-accordion-item></doc-accordion>
<script>ignored()</script></main></body></html>"""


class ParseTests(unittest.TestCase):
    def test_captions_carry_docs_label(self):
        cases = {
            'Mt Cook Image: Robert G | <a href=" /footer-links/copyright/">DOC</a>': ("Robert G", "DOC"),
            'View Image: <a href="https://flickr.com/p/1">Dan P</a> | <a href=" https://creativecommons.org/licenses/by-nc/2.0/">Creative Commons</a>': ("Dan P", "CC-BY-NC-2.0"),
            'X Image: A | <a href="https://creativecommons.org/licenses/by-sa/4.0/">Creative Commons</a>': ("A", "CC-BY-SA-4.0"),
            'X Image: A | <a href="https://creativecommons.org/publicdomain/zero/1.0/">CC0</a>': ("A", "CC0-1.0"),
            'X Image: A | <a href="https://creativecommons.org/licenses/by/3.0/nz/">CC</a>': ("A", "CC-BY-3.0-NZ"),
            'X Image: A | <a href="https://creativecommons.org/licenses/by/4.0/deed.de">CC</a>': ("A", "CC-BY-4.0"),
            "Farmland Image: Sierra A ©": ("Sierra A", "all-rights-reserved"),
            "Night Image: Kinisi | ©": ("Kinisi", "all-rights-reserved"),
            "Just a caption": (None, None),
            'Relaxing Image: | <a href="/footer-links/copyright/">DOC</a>': (None, "DOC"),
        }
        for raw, (credit, licence) in cases.items():
            got = pages.caption(raw)
            self.assertEqual((got["credit"], got["licence"]), (credit, licence), raw)
        self.assertEqual(pages.caption(list(cases)[1])["creditUrl"], "https://flickr.com/p/1")
        self.assertEqual(pages.caption(list(cases)[4])["licenceUrl"], "https://creativecommons.org/licenses/by/3.0/nz/")

    def test_only_reusable_labels_pass_the_gate(self):
        ok = ["DOC", "CC-BY-4.0", "CC-BY-2.0", "CC-BY-SA-4.0", "CC0-1.0", "CC-BY-3.0-NZ", "CC-BY-SA-3.0-NZ"]
        no = ["CC-BY-NC-4.0", "CC-BY-NC-SA-2.0", "CC-BY-ND-4.0", "CC-BY-NC-ND-4.0", "CC-BY-ND-3.0-NZ",
              "all-rights-reserved", ""]
        self.assertTrue(all(dg.REUSABLE.match(x) for x in ok))
        self.assertFalse(any(dg.REUSABLE.match(x) for x in no))

    def test_page_structure(self):
        p = pages.parse(PAGE)
        self.assertEqual((p["title"], p["intro"], p["mapSearch"]), ("Hut A: Somewhere", "A six-bunk hut.", "Huts:100000001"))
        self.assertEqual([(d["name"], d["lines"]) for d in p["details"]],
                         [("HutCategory", ["Standard"]), (None, ["Closed in June."]), ("HutFacilities", ["Heating"])])
        self.assertEqual(p["details"][1]["header"], "Seasonal restrictions")
        self.assertEqual([(x["src"], x["alt"], x["licence"]) for x in p["photos"]],
                         [("/globalassets/a-1200.jpg", "A red hut", "DOC"), ("/globalassets/b-1200.jpg", None, "CC-BY-NC-4.0"),
                          ("/globalassets/c-1200.jpg", None, "all-rights-reserved")])
        self.assertEqual(p["sections"][0], {"title": "About this hut", "blocks": [
            ["h", "History"], ["p", "Built in 1962."], ["li", "Open fire"], ["li", "Adult · $15"],
            ["li", "Track A: Duration: 2 hr"]]})


class TrackTests(unittest.TestCase):
    def test_python_reprs_and_blanks(self):
        self.assertEqual([tracks.literal(x) for x in ("['Easiest']", "None", "[]", "('a', 'b')", "[unclosed", 3, "True")],
                         [["Easiest"], None, None, ["a", "b"], "[unclosed", 3, True])
        self.assertEqual([tracks.facts({"assetId": "x", "wheelchairsAndBuggies": v})["wheelchairs"]
                          for v in (True, "True", None, "None", False)], [True, True, None, None, None])
        self.assertEqual([tracks.word_list(x) for x in ("['Easy', ' ', 'Advanced']", "Easy", "None", [None, "A "])],
                         [["Easy", "Advanced"], ["Easy"], None, ["A"]])
        self.assertIsNone(tracks.words("None"))

    def test_nztm_lines_become_wgs84(self):
        parts = tracks.wgs84_parts([[[1363552.4, 5154914.4], [1363552.4, 5154914.4], "x", [1364552.4, 5154914.4]],
                                    [[1363552.4, 5154914.4]], "junk"])
        self.assertEqual(len(parts), 1)
        (lon, lat), end = parts[0]
        self.assertTrue(abs(lon - 170.0653) < 0.001 and abs(lat + 43.7213) < 0.001)
        self.assertTrue(end[0] > lon, "a kilometre east")
        self.assertEqual(tracks.line_parts("None", [], [[[1, 2], [3, 4]]]), [[[1, 2], [3, 4]]])

    def test_page_lines_the_api_repeats(self):
        f = {"mtb": {"difficulty": "Easy, Intermediate, Advanced", "time": "2 hr"}, "difficulty": "Advanced, Expert",
             "distance": "4 km"}
        agrees = [tracks._agrees(label, line, f) for label, line in (
            ("Mountain biking", "Grade 2 Grade 3 Grade 4"), ("Mountain biking", "2 hr"), ("Mountain biking", "Grade 5"),
            ("Walking and tramping", "Advanced tramping track Expert route"), ("Walking and tramping", "Expert route"),
            ("Distance", "4 km"), ("Distance", "4 km loop"), ("Seasonal restrictions", "4 km"))]
        self.assertEqual(agrees, [True, True, False, True, False, True, False, False])
        self.assertTrue(tracks._agrees("Walking and tramping", "Wheelchair accessible short walk",
                                       {"difficulty": "Easiest", "wheelchairs": True}))


class Site:
    """Answers the harvest's URLs from a dict; anything else is a 404."""

    def __init__(self, bodies):
        self.bodies, self.calls = bodies, []

    def __call__(self, request, timeout):
        self.calls.append(request.full_url)
        if request.full_url not in self.bodies:
            raise urllib.error.HTTPError(request.full_url, 404, "Not Found", {}, None)
        body = self.bodies[request.full_url]
        return io.BytesIO(body if isinstance(body, bytes) else json.dumps(body).encode())


def jpeg():
    from PIL import Image
    out = io.BytesIO()
    Image.linear_gradient("L").convert("RGB").resize((600, 400)).save(out, "JPEG")
    return out.getvalue()


class HarvestTests(unittest.TestCase):
    def test_resumes_and_records_dead_links(self):
        with TemporaryDirectory() as tmp:
            site, waits = Site({"https://www.doc.govt.nz/a": b"<html>a</html>"}), []
            h = fetch.Harvest(Path(tmp), site, waits.append, lambda *_: None)
            self.assertEqual(h.get("pages/a", "https://www.doc.govt.nz/a")["status"], 200)
            self.assertEqual(h.get("pages/gone", "https://www.doc.govt.nz/gone", missing_ok=True)["status"], 404)
            with self.assertRaises(urllib.error.HTTPError):
                h.get("pages/strict", "https://www.doc.govt.nz/strict")
            self.assertTrue(waits and all(0 < w <= 2.0 for w in waits), "requests to one host are paced")
            again = fetch.Harvest(Path(tmp), site, waits.append, lambda *_: None)
            again.get("pages/a", "https://www.doc.govt.nz/a")
            again.get("pages/gone", "https://www.doc.govt.nz/gone", missing_ok=True)
            self.assertEqual(len(site.calls), 3, "a rerun fetches nothing it already holds")
            self.assertEqual(again.read("pages/a"), b"<html>a</html>")

    def test_error_bodies_are_retried_and_torn_lines_refetched(self):
        with TemporaryDirectory() as tmp:
            bodies = [{"error": {"code": 500}}, {"features": []}]
            site = lambda request, timeout: io.BytesIO(json.dumps(bodies.pop(0)).encode())
            h = fetch.Harvest(Path(tmp), site, lambda s: None, lambda *_: None)
            self.assertEqual(h.json("arcgis/page", "https://example.org/q"), {"features": []})
            with h.manifest.open("a") as out:
                out.write('{"name": "pages/cut')
            again = fetch.Harvest(Path(tmp), Site({"https://example.org/b": b"b"}), lambda s: None, lambda *_: None)
            self.assertEqual(list(again.done), ["arcgis/page"], "only whole records count")
            again.get("pages/b", "https://example.org/b")
            self.assertEqual(sorted(fetch.Harvest(Path(tmp)).done), ["arcgis/page", "pages/b"])

    def test_only_doc_permanent_links_are_pages(self):
        self.assertEqual(fetch.page_guid(HUT_LINK + " "), "a" * 32)
        self.assertIsNone(fetch.page_guid("https://example.org/link/" + "a" * 32 + ".aspx"))
        self.assertIsNone(fetch.page_guid(None))


TRACK_C_LINK = "https://www.doc.govt.nz/link/" + "c" * 32 + ".aspx"


def track(asset, link, line):
    return {"assetId": asset, "name": f"Track {asset[0].upper()}", "introduction": "API intro", "region": ["Otago"],
            "distance": "11 km", "walkDuration": "1 hr", "walkDurationCategory": "['Under 1 hour']",
            "walkTrackCategory": "['Easy']", "wheelchairsAndBuggies": "None", "mtbTrackCategory": [],
            "dogsAllowed": "No dogs.", "locationArray": ["Catlins"], "staticLink": link, "x": 1363552.4,
            "y": 5154914.4, "line": line}


class BuildTests(unittest.TestCase):
    def setUp(self):
        self.tmp = TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        root = Path(self.tmp.name)
        self.saved = (fetch.DATA, dg.DATA, dg.NATIONAL)
        fetch.DATA = dg.DATA = root / "guide"
        dg.NATIONAL = root / "national"
        self.addCleanup(lambda: (setattr(fetch, "DATA", self.saved[0]), setattr(dg, "DATA", self.saved[1]),
                                 setattr(dg, "NATIONAL", self.saved[2])))
        huts = {"type": "FeatureCollection", "features": [{
            "type": "Feature", "id": "doc:HUT-A", "geometry": {"type": "Point", "coordinates": [170.1, -43.7]},
            "properties": {"rawProperties": {"SortField": 100000001}}}]}
        empty = {"type": "FeatureCollection", "features": []}
        outputs = {}
        for key, value in (("huts", huts), ("campsites", empty)):
            data = json.dumps(value).encode()
            path = dg.NATIONAL / "out/2026-11-03" / f"doc-{key}.geojson"
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)
            outputs[key] = {"file": path.name, "sha256": hashlib.sha256(data).hexdigest()}
        self.doc_lock = {"name": "doc-2026-11-03", "snapshot": "2026-11-03", "outputs": outputs}
        detail = lambda asset, link: {"assetId": asset, "name": f"Hut {asset} ", "numberOfBunks": 6, "bookable": False,
                                      "facilities": ["Heating"], "hutCategory": "Standard", "status": "OPEN",
                                      "introduction": "Six bunks.", "staticLink": link, "x": 1363552.4, "y": 5154914.4}
        walks = {"type": "FeatureCollection", "features": [
            {"type": "Feature", "geometry": {"type": "Point", "coordinates": [169.0, -44.6]}, "properties": {
                "OBJECTID": n, "name": "Walk B", "introduction": "Layer intro", "difficulty": "Easy",
                "completionTime": "1 hr", "walkingAndTrampingWebPage": WALK_LINK}} for n in (1, 2)]}
        api = fetch.API
        self.site = Site({
            f"{api}/huts": [{"assetId": 100000001, "name": "Hut A"}, {"assetId": 100000002, "name": "Hut B"},
                            {"assetId": 10000003, "name": "Ghost"}, {"assetId": None, "name": "No ID"}],
            f"{api}/huts/alerts": [{"assetId": 100000001, "name": "Hut A", "alerts": [
                {"displayDate": "1 November 2026", "heading": "Bridge out", "detail": "<p>Use the ford.</p>"}]}],
            f"{api}/huts/100000001/detail": detail(100000001, HUT_LINK),
            f"{api}/huts/100000002/detail": detail(100000002, None),
            f"{api}/campsites": [], f"{api}/campsites/alerts": [],
            f"{fetch.API_V1}/tracks": [{"assetId": TRACK_B, "name": "Walk B", "line": [[[0, 0], [1, 1]]]},
                                       {"assetId": TRACK_C, "name": "Track C", "line": "None"},
                                       {"assetId": "../huts", "name": "Not a GUID"}],
            f"{fetch.API_V1}/tracks/{TRACK_B}/detail": track(TRACK_B, WALK_LINK, [
                [[1363552.4, 5154914.4], [1363552.4, 5154914.4], [1363652.4, 5154914.4]], [[1363552.4, 5154914.4]]]),
            f"{fetch.API_V1}/tracks/{TRACK_C}/detail": track(TRACK_C, TRACK_C_LINK, "None"),
            fetch.ALERT_LISTS["tracks"]: [{"assetId": TRACK_B.upper(), "name": "Walk B", "alerts": [
                {"displayDate": "2 November 2026", "heading": "Slip", "detail": "<p>Track <strong>closed</strong>.</p>"
                 " First published on 1 May 2026."}]}, {"assetId": "d" * 8 + TRACK_C[8:], "name": "Elsewhere",
                                                        "alerts": [{"heading": "Not ours"}]}],
            HUT_LINK: PAGE.encode(), TRACK_C_LINK: PAGE.replace("A six-bunk hut.", "Track C page").encode(),
            WALK_LINK: PAGE.replace("A six-bunk hut.", "Page intro").replace("<doc-accordion>", WALK_DETAILS).encode(),
            "https://example.org/walks": walks, photos.SITE + "/globalassets/a-1200.jpg": jpeg()})
        h = fetch.Harvest(fetch.DATA / "raw/2026-11-24", self.site, lambda s: None, lambda *_: None)
        fetch.fetch_api(h, "key")
        h.json("arcgis/walks-page-0", "https://example.org/walks")
        fetch.fetch_pages(h)

    def test_build_joins_gates_photos_and_is_repeatable(self):
        self.assertEqual(dg.wanted_photos("2026-11-24"), {"/globalassets/a-1200.jpg": HUT_LINK})
        real_harvest = fetch.Harvest
        fetch.Harvest = lambda raw: real_harvest(raw, self.site, lambda s: None, lambda *_: None)
        self.addCleanup(setattr, fetch, "Harvest", real_harvest)
        photos.main(["--date", "2026-11-24", "--workers", "1"])
        encoded = (dg.DATA / "work/2026-11-24/photos.json").read_bytes()
        (dg.DATA / "work/avif").rename(dg.DATA / "work/avif-moved")
        (dg.DATA / "work/avif").mkdir()
        photos.main(["--date", "2026-11-24", "--workers", "1"])  # nothing to reuse: encodes again
        self.assertEqual((dg.DATA / "work/2026-11-24/photos.json").read_bytes(), encoded, "encoding is repeatable")
        calls = len(self.site.calls)
        real_encode = photos.encode_one
        photos.encode_one = None  # a reused photo is never encoded
        self.addCleanup(setattr, photos, "encode_one", real_encode)
        photos.main(["--date", "2026-11-24", "--workers", "1"])
        self.assertEqual(((dg.DATA / "work/2026-11-24/photos.json").read_bytes(), len(self.site.calls)), (encoded, calls))
        first = dg.build("2026-11-24", self.doc_lock)
        out = dg.DATA / "out/2026-11-24"
        huts = {f["id"]: f for f in json.loads((out / "guide-huts.geojson").read_bytes())["features"]}
        self.assertEqual(sorted(huts), ["doc-asset:100000002", "doc:HUT-A"], "the ghost asset has no detail")
        a, b = huts["doc:HUT-A"]["properties"], huts["doc-asset:100000002"]
        self.assertEqual((a["name"], a["bunks"], a["bookable"], a["intro"]), ("Hut 100000001", 6, False, "Six bunks."))
        self.assertEqual([d["label"] for d in a["details"]], ["Seasonal restrictions"])
        self.assertEqual([(s["title"], s.get("volatile")) for s in a["sections"]],
                         [("About this hut", None), ("Fees and bookings", True)])
        self.assertEqual(len(a["photos"]), 1, "only the DOC-labelled photo is published")
        photo = a["photos"][0]
        self.assertEqual((photo["credit"], photo["licence"], photo["licensor"]), ("Jo Bloggs", "CC-BY-4.0", dg.LICENSOR))
        self.assertEqual(photo["attribution"], "Jo Bloggs / DOC · CC BY 4.0")
        self.assertEqual([dg.credit_line(*args) for args in (
            (None, "CC-BY-4.0", True), ("Sam", "CC-BY-SA-3.0-NZ", False), (None, "CC0-1.0", False))],
            ["DOC · CC BY 4.0", "Sam · CC BY-SA 3.0 NZ", "CC0"])
        self.assertEqual([(v["name"], v["w"], v["h"]) for v in photo["variants"]], [("thumb", 320, 213), ("full", 600, 400)])
        lon, lat = b["geometry"]["coordinates"]
        self.assertTrue(abs(lon - 170.0653) < 0.01 and abs(lat + 43.7213) < 0.01, "NZTM position reprojected")
        self.assertNotIn("sections", b["properties"])
        walks = json.loads((out / "guide-walks.geojson").read_bytes())["features"]
        self.assertEqual([(w["id"], w["properties"]["intro"]) for w in walks],
                         [("doc-walk:" + "b" * 32, "Page intro"), ("doc-walk:" + "c" * 32, "Track C page")])
        walk, api_only = (w["properties"] for w in walks)
        self.assertEqual(walks[0]["geometry"]["type"], "MultiLineString", "the API line replaces the layer's point")
        self.assertEqual(len(walks[0]["geometry"]["coordinates"]), 1, "repeated points and one-point parts go")
        self.assertEqual(walk["marker"], [169.0, -44.6], "the layer's pin is kept beside the line")
        self.assertEqual({k: walk[k] for k in ("assetId", "name", "difficulty", "time", "distance", "dogs", "place",
                                               "regions", "durationCategory")},
                         {"assetId": TRACK_B, "name": "Walk B", "difficulty": "Easy", "time": "1 hr", "distance": "11 km",
                          "dogs": "No dogs.", "place": "Catlins", "regions": ["Otago"],
                          "durationCategory": ["Under 1 hour"]})
        self.assertNotIn("wheelchairs", walk, "'None' is no answer")
        details = {d["label"]: d["lines"] for d in walk["details"]}
        self.assertEqual((details["Walking and tramping"], details["Distance"]), (["Steep near the top"], ["12 km"]),
                         "page lines the API repeats are dropped; ones that differ stay")
        self.assertEqual((walks[1]["geometry"]["type"], api_only["name"], api_only["url"]),
                         ("Point", "Track C", TRACK_C_LINK), "an API track without a layer row is a walk too")
        alerts = {f["id"]: f["properties"] for f in json.loads((out / "guide-alerts.geojson").read_bytes())["features"]}
        self.assertEqual(alerts["doc:HUT-A"]["alerts"],
                         [{"date": "1 November 2026", "heading": "Bridge out", "blocks": [["p", "Use the ford."]]}])
        self.assertEqual(alerts["doc-walk:" + "b" * 32]["alerts"], [{"date": "2 November 2026", "heading": "Slip",
                         "blocks": [["p", "Track closed."], ["p", "First published on 1 May 2026."]]}])
        self.assertTrue(all(a["fetchedAt"].endswith("Z") for a in alerts.values()))
        self.assertEqual(first["outputs"]["alerts"]["tracks"], {"listed": 2, "joined": 1, "alerts": 1})
        linked = {v["url"].split("/")[-1] for v in photo["variants"]}
        self.assertEqual({p.name for p in (out / "media").iterdir()}, linked)
        self.assertEqual(first["photos"]["seenByLabel"], {"CC-BY-NC-4.0": 3, "DOC": 3, "all-rights-reserved": 3})
        self.assertEqual((first["photos"]["published"], first["media"]["objects"]), (3, 2))
        self.assertEqual(dg.build("2026-11-24", self.doc_lock), first)

    def publish(self, store, release, configs):
        """The parts of `assemble` doc_guide_alerts reads: pointer, descriptors and gzip objects."""
        records = []
        for path in configs:
            config, files = json.loads(Path(path).read_text()), []
            for f in config["files"]:
                content = Path(f["path"]).read_bytes()
                packed = gzip.compress(content, mtime=0)
                digest = hashlib.sha256(packed).hexdigest()
                (store / "dataset-objects").mkdir(parents=True, exist_ok=True)
                (store / "dataset-objects" / f"{digest}.geojson.gz").write_bytes(packed)
                files.append({"id": f["id"], "url": f"/v1/o/{digest}.geojson.gz", "sha256": digest,
                              "content": {"sha256": hashlib.sha256(content).hexdigest()}})
            data = json.dumps({**{k: config[k] for k in ("id", "snapshotDate", "sources")}, "files": files}).encode()
            (store / "releases" / release / "datasets").mkdir(parents=True, exist_ok=True)
            (store / "releases" / release / "datasets" / f"{config['id']}.json").write_bytes(data)
            records.append({"id": config["id"], "url": f"/v1/r/{release}/datasets/{config['id']}.json",
                            "sha256": hashlib.sha256(data).hexdigest()})
        (store / "current.json").write_text(json.dumps({"release": release, "datasets": records}))

    def test_alerts_refresh_skips_unchanged_and_publishes_changes(self):
        root = Path(self.tmp.name)
        saved_locks, dg.LOCKS = dg.LOCKS, root / "locks"
        self.addCleanup(setattr, dg, "LOCKS", saved_locks)
        dg.LOCKS.mkdir()
        (root / "doc.json").write_text(json.dumps(self.doc_lock))
        dg.main(["build", "--date", "2026-11-24", "--doc-lock", str(root / "doc.json"), "--no-photos"])
        base, store = dg.DATA / "out/2026-11-24", root / "store"
        self.publish(store, "2026.11-nz16", [base / "dataset.json"])
        args = SimpleNamespace(store=store, expect=[], force=False, max_age_days=7)
        now = dt.datetime.now(dt.timezone.utc)

        def run(minutes):
            h = fetch.Harvest(root / f"raw-{minutes}", self.site, lambda s: None, lambda *_: None)
            fetch.fetch_alerts(h, "key")
            return alerts.refresh(args, h, now + dt.timedelta(minutes=minutes)).split()

        self.assertEqual(run(1), ["unchanged", "2026.11-nz16"], "only fetchedAt differs")
        self.assertEqual(run(8 * 24 * 60)[0], "stale", "unchanged for longer than --max-age-days")
        self.site.bodies[fetch.ALERT_LISTS["tracks"]][0]["alerts"][0]["heading"] = "Slip cleared"
        outcome, out, live, release = run(2)
        self.assertEqual((outcome, live, release), ("changed", "2026.11-nz16", now.astimezone(fetch.NZ).strftime("%Y.%m-nz17")))
        config, lock = (json.loads((Path(out) / name).read_text()) for name in ("dataset.json", "lock.json"))
        self.assertEqual({f["id"]: f["path"] for f in config["files"]},
                         {f["id"]: f["path"] for f in json.loads((base / "dataset.json").read_text())["files"]} |
                         {"alerts": str(Path(out) / "guide-alerts.geojson")}, "only the alerts file is new")
        self.assertEqual([s["acquiredAt"] for s in config["sources"] if s["id"] == "doc-alerts"],
                         [max(lock["fetchedAt"].values())])
        self.assertNotEqual(lock["alerts"]["contentSha256"], lock["alerts"]["liveContentSha256"])
        with self.assertRaises(SystemExit):
            alerts.verify("http://x", "2026.11-nz17", Path(out), 0, self.served(store), lambda s: None)
        before = (store / "current.json").read_bytes()
        (root / "saved.json").write_bytes(before)
        self.publish(store, "2026.11-nz17", [Path(out) / "dataset.json"])
        self.assertIn("serves doc-guide", alerts.verify("http://x", "2026.11-nz17", Path(out), 0, self.served(store)))
        self.assertEqual(json.loads((Path(out) / "published.json").read_text())["release"], "2026.11-nz17")
        with self.assertRaises(SystemExit):
            alerts.restore(store, root / "saved.json", "2026.11-nz99")
        alerts.restore(store, root / "saved.json", "2026.11-nz17")
        self.assertEqual((store / "current.json").read_bytes(), before)
        (root / "other.json").write_text(json.dumps({**config, "id": "doc-guide", "files": config["files"][:1]}))
        args.expect = [root / "other.json"]
        with self.assertRaises(SystemExit):
            run(3)

    @staticmethod
    def served(store):
        def get(url):
            path = url.removeprefix("http://x")
            if path == "/v1/release":
                return (store / "current.json").read_bytes()
            if path.startswith("/v1/o/"):
                return (store / "dataset-objects" / path.removeprefix("/v1/o/")).read_bytes()
            return (store / "releases" / path.removeprefix("/v1/r/")).read_bytes()
        return get


if __name__ == "__main__":
    unittest.main()
