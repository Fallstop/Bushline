"""Inline src/ modules into the self-contained index.html presentation artifact."""
import pathlib
import re

root = pathlib.Path(__file__).resolve().parent.parent
src = root / "src"
shell = (src / "shell.html").read_text(encoding="utf-8")


def inline(match: re.Match) -> str:
    name = match.group(1)
    body = (src / name).read_text(encoding="utf-8").rstrip()
    if "</script" in body or "</style" in body:
        raise SystemExit(f"{name} contains a closing tag")
    return f"/* --- {name} --- */\n{body}"


out = re.sub(r"/\*@inline:([\w.]+)\*/", inline, shell)
(root / "index.html").write_text(out, encoding="utf-8")
print(f"index.html: {len(out.splitlines())} lines, {len(out) // 1024} KB")
