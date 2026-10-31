"""Bounded acquisition and immutable object helpers; paths resolve from this file."""
import fcntl
import hashlib
import json
from pathlib import Path
import threading
import time
import urllib.error
import urllib.request

ROOT = Path(__file__).resolve().parents[2]
DATA = ROOT / "data/anchorage"
BBOX = [173.00, -41.02, 173.10, -40.92]
CAP = 500 * 1024**2
LOCK = threading.Lock()


def dump(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n")


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def now():
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())


def reserve(size, url):
    """Charge upper bounds before requests, including failures; never refund retries."""
    with LOCK, (DATA / "work/budget.lock").open("a") as lockfile:
        fcntl.flock(lockfile, fcntl.LOCK_EX)
        path = DATA / "work/transfer-budget.json"
        ledger = json.loads(path.read_text()) if path.exists() else {
            "capBytes": CAP, "entries": [], "reservedBytes": 0}
        if ledger["reservedBytes"] + size > CAP:
            raise RuntimeError(f"500 MiB acquisition cap would be exceeded: {url}")
        ledger["reservedBytes"] += size
        ledger["entries"].append({"url": url, "reservedBytes": size, "at": now()})
        dump(path, ledger)


def fetch(url, path, limit, headers=None, expected_sha=None):
    if path.exists():
        receipt = path.with_suffix(path.suffix + ".receipt.json")
        # Consumers need acquisition provenance as well as the input checksum.
        recovery = f"Remove {path} and its receipt, then rerun acquisition."
        if not receipt.exists():
            raise ValueError(f"Incomplete cached download (missing receipt): {path}. {recovery}")
        try:
            cached_sha = json.loads(receipt.read_text())["sha256"]
        except (ValueError, KeyError, TypeError) as error:
            raise ValueError(f"Invalid cached receipt: {receipt}. {recovery}") from error
        digest = sha(path)
        if digest != cached_sha:
            raise ValueError(f"Cached receipt mismatch: {path}")
        if expected_sha and digest != expected_sha:
            raise ValueError(f"Cached checksum mismatch: {path}")
        return path
    headers = {"User-Agent": "Bushline-Anchorage-fixture/1.0 (bounded research)",
               "Accept-Encoding": "identity", **(headers or {})}
    for attempt in range(3):
        reserve(limit, url)
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=90) as r:
                if "Range" in headers:
                    start, end = headers["Range"].removeprefix("bytes=").split("-")
                    expected_range = f"bytes {start}-{end}/"
                    if r.status != 206 or not r.headers.get("Content-Range", "").startswith(expected_range):
                        raise ValueError("Upstream did not honor exact bounded Range")
                if int(r.headers.get("Content-Length", 0)) > limit:
                    raise ValueError("Content-Length exceeds reserved transfer")
                path.parent.mkdir(parents=True, exist_ok=True)
                temporary = path.with_suffix(path.suffix + ".part")
                total = 0
                with temporary.open("wb") as out:
                    while block := r.read(min(65536, limit - total + 1)):
                        total += len(block)
                        if total > limit:
                            raise ValueError("Response exceeds reserved transfer")
                        out.write(block)
                if expected_sha and sha(temporary) != expected_sha:
                    raise ValueError("Downloaded checksum mismatch")
                temporary.replace(path)
                dump(path.with_suffix(path.suffix + ".receipt.json"), {
                    "url": url, "acquiredAt": now(), "bytes": total, "sha256": sha(path),
                    "headers": dict(r.headers), "requestHeaders": headers})
                return path
        except urllib.error.HTTPError as error:
            if error.code not in (429, 500, 502, 503, 504) or attempt == 2:
                raise
            time.sleep(min(2**attempt, 4))
    raise RuntimeError("Acquisition failed")


def json_fetch(url, name, limit=512*1024):
    path = fetch(url, DATA / "raw" / name, limit)
    result = json.loads(path.read_text())
    if "error" in result:
        raise ValueError(result["error"])
    return result


def object_file(path, suffix=None):
    digest = sha(path)
    target = DATA / "objects" / (digest + (suffix or path.suffix))
    target.parent.mkdir(parents=True, exist_ok=True)
    if not target.exists():
        target.write_bytes(path.read_bytes())
    if sha(target) != digest:
        raise ValueError("Existing immutable object is corrupt")
    return {"localPath": str(target.relative_to(ROOT)), "bytes": target.stat().st_size,
            "sha256": digest}


def run(*args):
    import subprocess
    return subprocess.run([str(a) for a in args], check=True, capture_output=True, text=True).stdout


PMTILES = ROOT / "tooling/maps/.tools/pmtiles"
