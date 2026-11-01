"""Inline src/ modules into self-contained index.html and the inline-embeddable presentation.html."""
import pathlib
import re

root = pathlib.Path(__file__).resolve().parent.parent
src = root / "src"
shell = (src / "shell.html").read_text(encoding="utf-8")

# Inline hosts size the frame to its content, so viewport units there grow without bound.
# presentation.html swaps them for a fixed 844 px device on a transparent, unpadded page.
PRESENTATION = [
    ("  /* Phones get the whole viewport; wider windows show a framed 844 px device. */\n  height: 100dvh;",
     "  height: 844px;"),
    ("html, body { margin: 0; background: #c9d3d0; }", "html, body { margin: 0; background: transparent; }"),
    ("  body { padding: 16px 0; }\n", ""),
]


def inline(match: re.Match) -> str:
    name = match.group(1)
    body = (src / name).read_text(encoding="utf-8").rstrip()
    if "</script" in body or "</style" in body:
        raise SystemExit(f"{name} contains a closing tag")
    return f"/* --- {name} --- */\n{body}"


def write(name: str, text: str) -> None:
    (root / name).write_text(text, encoding="utf-8")
    print(f"{name}: {len(text.splitlines())} lines, {len(text) // 1024} KB")


out = re.sub(r"/\*@inline:([\w.]+)\*/", inline, shell)
write("index.html", out)

pres = out
for old, new in PRESENTATION:
    if pres.count(old) != 1:
        raise SystemExit(f"presentation patch not found exactly once: {old[:60]!r}")
    pres = pres.replace(old, new)
if bad := re.findall(r"\d\s*[dls]?v(?:h|min|max|b)\b|(?:html|body)[^{}]*\{[^}]*height:\s*100%", pres):
    raise SystemExit(f"presentation.html still uses viewport-relative sizing: {bad}")
write("presentation.html", pres)
