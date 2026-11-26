"""Harvest for the DOC guide: DOC's API records and its public web pages, kept verbatim.

  doc_guide_fetch.py api    [--date D]   hut, campsite and track lists, details and alerts from api.doc.govt.nz
  doc_guide_fetch.py tracks [--date D]   the track list, details and alerts only
  doc_guide_fetch.py alerts [--date D]   the three alert lists only
  doc_guide_fetch.py walks  [--date D]   DOC's walking experiences layer (ArcGIS)
  doc_guide_fetch.py pages  [--date D]   one DOC web page per hut, campsite, walk and track
  doc_guide_fetch.py all    [--date D]   all of it; walk pages are read while the API pass runs
  doc_guide_fetch.py seed   --date D --from D0   start D from D0's harvest (hard links), all but its alerts

Everything lands under <data>/raw/<date>/ with one line per response in manifest.jsonl. A rerun skips what
the manifest already holds, so an interrupted harvest resumes. The API key is read from DOC_API_KEY or the
file named by DOC_API_KEY_FILE and is never written anywhere.
"""
import argparse
import datetime as dt
import gzip
import hashlib
import json
import os
import re
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from zoneinfo import ZoneInfo

ROOT = Path(__file__).resolve().parents[2]
DATA = Path(os.environ.get("BUSHLINE_DOC_GUIDE_DIR") or ROOT / "data/doc-guide")
def api_origin(value):
    """DOC's API, or for the refresh script's test a stub: https, or plain http only on loopback, so a stray
    setting can never send the key in clear text."""
    if not value:
        return "https://api.doc.govt.nz"
    u = urllib.parse.urlsplit(value)
    if u.scheme == "https" or (u.scheme == "http" and u.hostname in ("127.0.0.1", "localhost", "::1")):
        return value.rstrip("/")
    raise SystemExit(f"BUSHLINE_DOC_API_ORIGIN must be https, or http on loopback: {value}")


API_ORIGIN = api_origin(os.environ.get("BUSHLINE_DOC_API_ORIGIN"))
API = f"{API_ORIGIN}/v2"
API_V1 = f"{API_ORIGIN}/v1"  # tracks are served under v1 only; v2/tracks is a 404
# Each kind's alert list: [{assetId, name, alerts: [{displayDate, heading, detail (HTML)}]}].
ALERT_LISTS = {"huts": f"{API}/huts/alerts", "campsites": f"{API}/campsites/alerts", "tracks": f"{API_V1}/tracks/alerts"}
WALKS = "https://services1.arcgis.com/3JjYDyG3oajxU6HO/arcgis/rest/services/DOC_Walking_Experiences/FeatureServer"
WALKS_ITEM = "e3f63067394a46238c92f9aed63ff78b"
ITEM = "https://www.arcgis.com/sharing/rest/content/items/{}?f=json"
USER_AGENT = "Bushline-DOC-guide/1.0 (one paced pass per snapshot)"
# Web pages are paced more gently than the API: they are rendered for people, not for clients.
PAUSE_S = {"api.doc.govt.nz": 1.0, "www.doc.govt.nz": 2.0}
LIMIT = 16 * 1024**2
LINK = re.compile(r"^https://www\.doc\.govt\.nz/link/([0-9a-f]{32})\.aspx$")
GUID = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
NZ = ZoneInfo("Pacific/Auckland")


def sha(data):
    return hashlib.sha256(data).hexdigest()


def utc():
    return dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def today():
    return dt.datetime.now(NZ).date().isoformat()


def api_key():
    key = os.environ.get("DOC_API_KEY") or ""
    if not key and os.environ.get("DOC_API_KEY_FILE"):
        key = Path(os.environ["DOC_API_KEY_FILE"]).read_text()
    if not key.strip():
        raise SystemExit("set DOC_API_KEY or DOC_API_KEY_FILE (a key from api.doc.govt.nz)")
    return key.strip()


def api_error(body):
    """ArcGIS (and at times the DOC API) answers 200 with an error document; that is a failed request."""
    try:
        value = json.loads(body)
    except ValueError:
        return "not JSON"
    if isinstance(value, dict) and ("error" in value or value.get("message") == "Forbidden"):
        return json.dumps(value)[:300]
    return None


class KeyStaysHome(urllib.request.HTTPRedirectHandler):
    """urllib copies every header onto a redirect, so the API key would follow one to another host."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        new = super().redirect_request(req, fp, code, msg, headers, newurl)
        if new and urllib.request.urlparse(newurl).netloc != urllib.request.urlparse(req.full_url).netloc:
            new.remove_header("X-api-key")
        return new


OPEN = urllib.request.build_opener(KeyStaysHome()).open


def page_guid(link):
    """The EPiServer page ID in one of DOC's permanent links, or None for any other URL."""
    m = LINK.match((link or "").strip())
    return m and m.group(1)


class Harvest:
    """Paced, resumable GETs. Bodies are stored gzipped with a zero timestamp; hashes are of the plain bytes."""

    def __init__(self, raw_dir, opener=OPEN, sleep=time.sleep, log=print):
        self.raw, self.opener, self.sleep, self.log = raw_dir, opener, sleep, log
        raw_dir.mkdir(parents=True, exist_ok=True)
        self.manifest = raw_dir / "manifest.jsonl"
        self.done, self.torn = {}, False
        lines = self.manifest.read_text().splitlines() if self.manifest.exists() else []
        for n, line in enumerate(lines):
            try:
                record = json.loads(line)
            except ValueError:
                # A line cut short by a kill. Its response is fetched again; if it is the last line, the next
                # write starts a fresh one.
                self.torn = n == len(lines) - 1
                continue
            self.done[record["name"]] = record
        self.last, self.lock = {}, threading.Lock()

    def path(self, name):
        return self.raw / f"{name}.gz"

    def read(self, name):
        return gzip.decompress(self.path(name).read_bytes())

    def _pace(self, host):
        wait = self.last.get(host, 0) + PAUSE_S.get(host, 1.0) - time.monotonic()
        if wait > 0:
            self.sleep(wait)

    def get(self, name, url, headers=None, missing_ok=False, check=None):
        """Returns the manifest record; `status` is 200, or 400/404/410 when `missing_ok` lets a dead link pass.

        `check(body)` names what is wrong with a 200 body; such a response is retried and never recorded."""
        if name in self.done:
            return self.done[name]
        host = urllib.request.urlparse(url).netloc
        status, body, final = None, b"", url
        for attempt in range(5):
            self._pace(host)
            req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept-Encoding": "identity",
                                                       **(headers or {})})
            try:
                with self.opener(req, timeout=120) as r:
                    body, status, final = r.read(LIMIT + 1), 200, getattr(r, "url", url)
                self.last[host] = time.monotonic()
                problem = check and check(body)
                if not problem:
                    break
                if attempt == 4:
                    raise ValueError(f"{url}: {problem}")
                self.sleep(2 ** attempt * 5)
            except urllib.error.HTTPError as e:
                self.last[host] = time.monotonic()
                if missing_ok and e.code in (400, 404, 410):
                    status = e.code
                    break
                if e.code not in (429, 500, 502, 503, 504) or attempt == 4:
                    raise
                retry = e.headers.get("Retry-After", "")
                self.sleep(int(retry) if retry.isdigit() else 2 ** attempt * 5)
            except (urllib.error.URLError, TimeoutError, ConnectionError):
                self.last[host] = time.monotonic()
                if attempt == 4:
                    raise
                self.sleep(2 ** attempt * 5)
        if len(body) > LIMIT:
            raise ValueError(f"{url}: response over {LIMIT} bytes")
        record = {"name": name, "url": url, "status": status, "fetchedAt": utc(), "bytes": len(body),
                  "sha256": sha(body)}
        if final != url:
            record["finalUrl"] = final
        if status == 200:
            path = self.path(name)
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(gzip.compress(body, 6, mtime=0))
        return self.record(record)

    def record(self, record):
        with self.lock:  # `all` runs the API pass on a second thread
            with self.manifest.open("a") as out:
                out.write("\n" * self.torn + json.dumps(record, ensure_ascii=False, sort_keys=True) + "\n")
            self.torn = False
            self.done[record["name"]] = record
        return record

    def json(self, name, url, headers=None, missing_ok=False):
        if self.get(name, url, headers, missing_ok, check=api_error)["status"] != 200:
            return None
        return json.loads(self.read(name))


def listed(h, kind):
    """The API's list for a kind, by asset ID. A row without an ID cannot be asked about or joined."""
    return sorted((r for r in json.loads(h.read(f"api/{kind}")) if type(r.get("assetId")) is int),
                  key=lambda r: r["assetId"])


def tracks_listed(h):
    """The track list, by asset ID (a GUID). The GUID without dashes is the track's DOC page ID."""
    rows = json.loads(h.read("api/tracks"))
    return sorted((r for r in rows if isinstance(r.get("assetId"), str) and GUID.match(r["assetId"])),
                  key=lambda r: r["assetId"])


def api_headers(key):
    return {"x-api-key": key, "Accept": "application/json"}


def fetch_alerts(h, key):
    for kind, url in ALERT_LISTS.items():
        h.json(f"api/{kind}-alerts", url, api_headers(key))


def fetch_tracks(h, key):
    headers = api_headers(key)
    h.json("api/tracks", f"{API_V1}/tracks", headers)
    h.json("api/tracks-alerts", ALERT_LISTS["tracks"], headers)
    rows = tracks_listed(h)
    for n, row in enumerate(rows):
        h.json(f"api/tracks/{row['assetId']}", f"{API_V1}/tracks/{row['assetId']}/detail", headers, missing_ok=True)
        if n % 100 == 0:
            h.log(f"api tracks {n}/{len(rows)}")


def fetch_api(h, key):
    headers = api_headers(key)
    for kind in ("huts", "campsites"):
        h.json(f"api/{kind}", f"{API}/{kind}", headers)
        h.json(f"api/{kind}-alerts", ALERT_LISTS[kind], headers)
        rows = listed(h, kind)
        for n, row in enumerate(rows):
            # The list holds a few assets the detail route answers with 400 "Invalid hut id".
            h.json(f"api/{kind}/{row['assetId']}", f"{API}/{kind}/{row['assetId']}/detail", headers, missing_ok=True)
            if n % 100 == 0:
                h.log(f"api {kind} {n}/{len(rows)}")
    fetch_tracks(h, key)


def seed(h, source_dir, keep=lambda name: not name.endswith("-alerts")):
    """Starts a harvest from an earlier one: its responses (hard-linked) and manifest records, as they were
    fetched and dated. Alert lists are left out so the new harvest fetches them fresh."""
    old = Harvest(source_dir, log=h.log)
    taken = 0
    for name, record in sorted(old.done.items()):
        if name in h.done or not keep(name):
            continue
        if record["status"] == 200:
            h.path(name).parent.mkdir(parents=True, exist_ok=True)
            h.path(name).unlink(missing_ok=True)  # left by a seed that stopped before its manifest line
            os.link(old.path(name), h.path(name))
        h.record(record)
        taken += 1
    return taken


def fetch_walks(h):
    layer = h.json("arcgis/walks-layer", f"{WALKS}/0?f=json")
    service = h.json("arcgis/walks-service", f"{WALKS}?f=json")
    if service.get("serviceItemId") != WALKS_ITEM:
        raise SystemExit(f"walks: service item is {service.get('serviceItemId')}, expected {WALKS_ITEM}")
    h.json("arcgis/walks-item", ITEM.format(WALKS_ITEM))
    size = layer["maxRecordCount"]
    count = h.json("arcgis/walks-count", f"{WALKS}/0/query?where=1%3D1&returnCountOnly=true&f=json")["count"]
    seen = 0
    for offset in range(0, count, size):
        page = h.json(f"arcgis/walks-page-{offset}",
                      f"{WALKS}/0/query?where=1%3D1&outFields=*&outSR=4326&f=geojson&geometryPrecision=6"
                      f"&orderByFields=OBJECTID+ASC&resultOffset={offset}&resultRecordCount={size}")
        seen += len(page["features"])
    if seen != count:
        raise SystemExit(f"walks: {count} counted but {seen} returned")


def page_links(h, kinds=("huts", "campsites", "walks", "tracks")):
    """Every DOC page to read, as {guid: url}, in a stable order: huts, campsites, walks, then tracks."""
    links = {}
    for kind in ("huts", "campsites"):
        if kind not in kinds:
            continue
        for row in listed(h, kind):
            if h.done[f"api/{kind}/{row['assetId']}"]["status"] != 200:
                continue
            link = json.loads(h.read(f"api/{kind}/{row['assetId']}")).get("staticLink")
            if page_guid(link):
                links.setdefault(page_guid(link), link.strip())
    for name in sorted(h.done, key=lambda n: (len(n), n)):
        if "walks" in kinds and name.startswith("arcgis/walks-page-"):
            for f in json.loads(h.read(name))["features"]:
                link = f["properties"].get("walkingAndTrampingWebPage")
                if page_guid(link):
                    links.setdefault(page_guid(link), link.strip())
    if "tracks" in kinds and "api/tracks" in h.done:
        for row in tracks_listed(h):
            if h.done.get(f"api/tracks/{row['assetId']}", {}).get("status") == 200:
                link = json.loads(h.read(f"api/tracks/{row['assetId']}")).get("staticLink")
                if page_guid(link):
                    links.setdefault(page_guid(link), link.strip())
    return links


def fetch_pages(h, kinds=("huts", "campsites", "walks", "tracks")):
    links = page_links(h, kinds)
    for n, (guid, url) in enumerate(links.items()):
        h.get(f"pages/{guid}", url, {"Accept": "text/html"}, missing_ok=True)
        if n % 100 == 0:
            h.log(f"pages {'+'.join(kinds)} {n}/{len(links)}")


def fetch_all(h, key):
    """The API and the website are different hosts, so the two passes overlap without raising either's rate."""
    fetch_walks(h)
    failure = []

    def api():
        try:
            fetch_api(h, key)
        except BaseException as e:  # surfaced on the main thread below
            failure.append(e)

    worker = threading.Thread(target=api, daemon=True)  # a failed page pass need not wait for the API pass
    worker.start()
    fetch_pages(h, ("walks",))
    worker.join()
    if failure:
        raise failure[0]
    fetch_pages(h, ("huts", "campsites", "tracks"))


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("step", choices=("api", "tracks", "alerts", "walks", "pages", "all", "seed"))
    ap.add_argument("--date", default=None, help="snapshot date (NZ), default today")
    ap.add_argument("--from", dest="source", help="seed: the earlier harvest's date")
    args = ap.parse_args(argv)
    h = Harvest(DATA / "raw" / (args.date or today()))
    if args.step == "seed":
        if not args.source or args.source == (args.date or today()):
            raise SystemExit("seed needs --from, an earlier harvest's date")
        print(f"seeded {seed(h, DATA / 'raw' / args.source)} responses from {args.source}")
    elif args.step == "api":
        fetch_api(h, api_key())
    elif args.step == "tracks":
        fetch_tracks(h, api_key())
    elif args.step == "alerts":
        fetch_alerts(h, api_key())
    elif args.step == "walks":
        fetch_walks(h)
    elif args.step == "pages":
        fetch_pages(h)
    else:
        fetch_all(h, api_key())
    print(f"{args.step}: {len(h.done)} responses in {h.manifest}")


if __name__ == "__main__":
    sys.exit(main())
