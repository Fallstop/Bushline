"""Static server for dist/ with correct image MIME types, used by tests and shots."""
import functools
import http.server
import mimetypes
import threading
from pathlib import Path

DIST = Path(__file__).resolve().parent.parent / "dist"
mimetypes.add_type("image/avif", ".avif")
mimetypes.add_type("image/webp", ".webp")


class Handler(http.server.SimpleHTTPRequestHandler):
    extensions_map = {**http.server.SimpleHTTPRequestHandler.extensions_map,
                      ".avif": "image/avif", ".webp": "image/webp", ".js": "text/javascript"}

    def log_message(self, *args):
        pass


def start(root: Path = DIST) -> tuple[http.server.ThreadingHTTPServer, str]:
    httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), functools.partial(Handler, directory=str(root)))
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    return httpd, f"http://127.0.0.1:{httpd.server_address[1]}/"


def launch(p):
    """Launch Chromium, falling back to any cached headless shell if this Playwright's revision is absent."""
    try:
        return p.chromium.launch()
    except Exception:
        shells = sorted(Path.home().glob(".cache/ms-playwright/chromium_headless_shell-*/chrome-headless-shell-linux64/chrome-headless-shell"))
        if not shells:
            raise
        return p.chromium.launch(executable_path=str(shells[-1]))
