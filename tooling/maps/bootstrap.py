"""Install official checksum-verified PMTiles CLI and preserve its notices."""
import json
import tarfile
from common import DATA, ROOT, dump, fetch, reserve, run, sha

VERSION = "1.31.2"
ARCHIVE = f"go-pmtiles_{VERSION}_Linux_x86_64.tar.gz"
DIGEST = "3ed7dbf4ec2e6dfe5e25b6f70d1ffc932729f93c86db353bf514dd71010a312f"


def main():
    release = DATA / "provenance/pmtiles-release.json"
    fetch(f"https://api.github.com/repos/protomaps/go-pmtiles/releases/tags/v{VERSION}",
          release, 100_000)
    record = json.loads(release.read_text())
    asset = next(a for a in record["assets"] if a["name"] == ARCHIVE)
    assert asset["digest"] == "sha256:" + DIGEST
    archive = fetch(asset["browser_download_url"], DATA / "raw" / ARCHIVE,
                    asset["size"], expected_sha=DIGEST)
    tools = ROOT / "tooling/maps/.tools"
    with tarfile.open(archive) as package:
        package.extractall(tools, filter="data")
    notices = DATA / "provenance/tool-notices"
    notices.mkdir(exist_ok=True)
    for path in tools.rglob("*"):
        if path.is_file() and any(s in path.name.lower() for s in ("license", "notice")):
            (notices / path.name).write_bytes(path.read_bytes())
    dump(DATA / "provenance/pmtiles-tool.json", {
        "version": run(tools / "pmtiles", "version").strip(),
        "release": record["html_url"], "archiveSha256": DIGEST,
        "executableSha256": sha(tools / "pmtiles")})


if __name__ == "__main__":
    main()
