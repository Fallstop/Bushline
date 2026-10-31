"""Official CLI range extraction through a byte-capped, local caching gateway."""
import json
import re
from http.server import BaseHTTPRequestHandler, HTTPServer
from threading import Thread
from common import BBOX, DATA, PMTILES, dump, fetch, run

BUILD = "20261031.pmtiles"
URL = "https://build.protomaps.com/" + BUILD


class RangeGateway(BaseHTTPRequestHandler):
    def do_GET(self):
        requested = self.headers.get("Range", "")
        match = re.fullmatch(r"bytes=(\d+)-(\d+)", requested)
        if not match:
            self.send_error(400, "Only explicit bounded ranges allowed")
            return
        start, end = map(int, match.groups())
        if end < start or end - start + 1 > 32 * 1024**2:
            self.send_error(413, "Range exceeds per-request budget")
            return
        try:
            path = fetch(URL, DATA / f"raw/ranges/{BUILD}.{start}-{end}", end-start+1,
                         {"Range": requested})
            receipt = json.loads(path.with_suffix(path.suffix + ".receipt.json").read_text())
            response_headers = {k.lower():v for k,v in receipt["headers"].items()}
            validator = response_headers.get('etag') or response_headers.get('last-modified')
            if not validator:
                raise ValueError("No upstream source version validator")
            if self.server.validator is None:
                self.server.validator = validator
            elif self.server.validator != validator:
                raise ValueError("Upstream archive changed during extraction")
            if not response_headers['content-range'].endswith('/139220727668'):
                raise ValueError("Upstream length differs from pinned catalogue")
            self.send_response(206)
            self.send_header("Content-Length", str(path.stat().st_size))
            self.send_header("Content-Range", next(v for k,v in receipt["headers"].items()
                                                   if k.lower() == "content-range"))
            self.send_header("Accept-Ranges", "bytes")
            self.end_headers()
            self.wfile.write(path.read_bytes())
        except Exception as error:
            self.send_error(502, str(error))

    def log_message(self, *args):
        pass


def main():
    catalogue = DATA / "provenance/protomaps-builds.json"
    fetch("https://build-metadata.protomaps.dev/builds.json", catalogue, 512*1024)
    build = next(b for b in json.loads(catalogue.read_text()) if b["key"] == BUILD)
    assert build["version"].startswith("4.")
    dump(DATA / "provenance/protomaps-selected.json", {**build, "url": URL,
         "catalogue": "https://maps.protomaps.com/builds/",
         "wholeArchiveHashVerified": False,
         "hashNote": "Catalogue planet hash retained only; bounded extraction cannot verify whole planet."})
    output = DATA / "work/vector.pmtiles"
    if output.exists():
        return
    gateway = HTTPServer(("127.0.0.1", 0), RangeGateway)
    gateway.validator = None
    worker = Thread(target=gateway.serve_forever, daemon=True)
    worker.start()
    try:
        args = [PMTILES, "extract", f"http://127.0.0.1:{gateway.server_port}/{BUILD}", output,
                "--bbox=" + ",".join(map(str, BBOX)), "--maxzoom=14",
                "--download-threads=1", "--overfetch=0"]
        log = run(*args, "--dry-run")
        (DATA / "provenance/vector-dry-run.txt").write_text(log)
        print(log, flush=True)
        # Every upstream range is bounded and charged before retrieval, including the dry run.
        log = run(*args)
        (DATA / "provenance/vector-extract.txt").write_text(log)
        print(log, flush=True)
        (DATA / "provenance/vector-verify.txt").write_text(run(PMTILES, "verify", output))
    finally:
        gateway.shutdown()
        gateway.server_close()


if __name__ == "__main__":
    main()
