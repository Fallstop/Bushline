"""Reads one DOC web page (hut, campsite or walk) into plain structured content.

`parse(html)` is a pure function of the page bytes: the introduction, DOC's key details, the hero banner and
gallery photos with the credit and licence label DOC prints on each, and the accordion sections as headings,
paragraphs and list items. Nothing here decides what may be republished; that is the builder's licence gate.
"""
import html
import json
import re
from html.parser import HTMLParser

# Bump when `parse` output changes, so cached parses of unchanged pages are redone.
VERSION = 5
VOID = {"area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "source", "track", "wbr"}
SKIP = {"script", "style", "svg", "iframe", "noscript", "doc-standard-button", "doc-save-to-list",
        "doc-resizable-container", "doc-video-iframe-container", "doc-alert", "doc-image", "figure"}
# Paragraphs that are only a link, which means nothing once the link is gone.
LINK_ONLY = {"Open in Google Maps"}
# The same, where the link trails a sentence that stands on its own.
LINK_TAIL = re.compile(r"\s*Other pets on conservation land rules\.$")
# The optional two letters are a national port (3.0/nz); a 4.0 deed in another language (4.0/deed.de) is not one.
CC = re.compile(r"creativecommons\.org/(licenses|publicdomain)/([a-z-]+)/(\d\.\d)(?:/([a-z]{2})(?![a-z]))?", re.I)


class Node:
    __slots__ = ("tag", "attrs", "children")

    def __init__(self, tag, attrs=None):
        self.tag, self.attrs, self.children = tag, dict(attrs or ()), []

    def find_all(self, tag):
        for c in self.children:
            if isinstance(c, Node):
                if c.tag == tag:
                    yield c
                yield from c.find_all(tag)

    def find(self, tag):
        return next(self.find_all(tag), None)


class Tree(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.root = Node("root")
        self.stack = [self.root]

    def handle_starttag(self, tag, attrs):
        node = Node(tag, attrs)
        self.stack[-1].children.append(node)
        if tag not in VOID:
            self.stack.append(node)

    def handle_startendtag(self, tag, attrs):
        self.stack[-1].children.append(Node(tag, attrs))

    def handle_endtag(self, tag):
        for i in range(len(self.stack) - 1, 0, -1):
            if self.stack[i].tag == tag:
                del self.stack[i:]
                return

    def handle_data(self, data):
        self.stack[-1].children.append(data)


def tree(markup):
    t = Tree()
    t.feed(markup)
    t.close()
    return t.root


def clean(text):
    return LINK_TAIL.sub("", re.sub(r"\s+", " ", text.replace("\u00a0", " ")).strip())


def text_of(node):
    if isinstance(node, str):
        return node
    if node.tag in SKIP:
        return ""
    return "".join(text_of(c) for c in node.children)


def blocks(node, out=None):
    """Flattens rich text to ["h"|"p"|"li", text] pairs, in page order."""
    out = [] if out is None else out
    loose = []

    def flush():
        text = clean("".join(loose))
        loose.clear()
        if text:
            out.append(["p", text])

    for c in node.children:
        if isinstance(c, str):
            loose.append(c)
        elif c.tag in SKIP:
            continue
        elif c.tag in ("h2", "h3", "h4", "h5", "h6", "p", "li", "tr") and not c.find("doc-park-rec-link-tile"):
            flush()
            cells = [clean(text_of(x)) for x in c.children if isinstance(x, Node) and x.tag in ("td", "th")]
            text = " · ".join(x for x in cells if x) if c.tag == "tr" else clean(text_of(c))
            # An inline photo's caption sits in the same paragraph; it describes the image, not the place.
            if text and text not in LINK_ONLY and not (c.find("img") and "Image:" in text):
                out.append(["h" if c.tag[0] == "h" else "li" if c.tag in ("li", "tr") else "p", text])
        elif c.tag == "doc-park-rec-link-tile":
            flush()
            info = [clean(text_of(t)) for t in c.find_all("template") if t.attrs and any(k.startswith("#info") for k in t.attrs)]
            title = clean(c.attrs.get("title") or "")
            if title:
                out.append(["li", title + (": " + ", ".join(i for i in info if i) if any(info) else "")])
        elif c.tag in ("a", "span", "strong", "em", "b", "i", "u", "sup", "sub", "abbr"):
            loose.append(text_of(c))
        else:
            flush()
            blocks(c, out)
    flush()
    return out


def licence(label_html, label_text):
    """DOC's caption label -> (licence id, licence URL). `None` id means DOC printed no label at all."""
    m = CC.search(label_html)
    if m:
        family, code, version, port = m.group(1).lower(), m.group(2).lower(), m.group(3), (m.group(4) or "").lower()
        if family == "publicdomain":
            return ("CC0-1.0" if code == "zero" else "PDM-1.0"), f"https://creativecommons.org/publicdomain/{code}/{version}/"
        return (f"CC-{code.upper()}-{version}" + (f"-{port.upper()}" if port else ""),
                f"https://creativecommons.org/licenses/{code}/{version}/" + (f"{port}/" if port else ""))
    if "/footer-links/copyright" in label_html and clean(label_text).upper() == "DOC":
        return "DOC", "https://www.doc.govt.nz/footer-links/copyright/"
    if "©" in label_text or "&copy;" in label_html:
        return "all-rights-reserved", None
    return None, None


def caption(raw):
    """Splits `Title Image: Credit | Label` (the label is a link to the licence, or the © sign)."""
    title, mark, rest = raw.partition("Image:")
    plain = lambda s: clean(html.unescape(re.sub(r"<[^>]+>", "", s)))
    if not mark:
        return {"title": plain(raw), "credit": None, "creditUrl": None, "licence": None, "licenceUrl": None}
    credit_html, bar, label_html = rest.rpartition("|")
    if not bar:
        credit_html, label_html = rest, rest
    lic, url = licence(label_html, plain(label_html))
    credit = plain(credit_html).replace("©", "").strip(" |")
    link = re.search(r'href="\s*(https?://[^"\s]+)', credit_html)
    return {"title": plain(title), "credit": credit or None, "creditUrl": link and link.group(1),
            "licence": lic, "licenceUrl": url}


def inner_html(node):
    parts = []
    for c in node.children:
        if isinstance(c, str):
            parts.append(html.escape(c, quote=False))
        else:
            attrs = "".join(f' {k}="{html.escape(v or "", quote=True)}"' for k, v in c.attrs.items())
            parts.append(f"<{c.tag}{attrs}>" if c.tag in VOID else f"<{c.tag}{attrs}>{inner_html(c)}</{c.tag}>")
    return "".join(parts)


def hero_photo(root):
    """The hero banner sits outside <main> as an <img class="hero__image"> beside a <doc-image-caption>."""
    hero = next((s for s in root.find_all("section") if "doc-main-layout__hero" in (s.attrs.get("class") or "").split()), None)
    if not hero:
        return None
    img = next((i for i in hero.find_all("img") if "hero__image" in (i.attrs.get("class") or "").split()), None)
    src = (img.attrs.get("src") or "").strip() if img else ""
    if not src.startswith("/"):
        return None
    cap = hero.find("doc-image-caption")
    meta = caption(inner_html(cap)) if cap else caption("")
    title = clean(cap.attrs.get("caption") or "") if cap else ""
    if title:
        meta["title"] = title
    return {"src": src, "alt": clean(img.attrs.get("alt") or "").rstrip(". ") or None, **meta}


def photos(root, main):
    out, seen = [], set()
    hero = hero_photo(root)
    if hero:
        seen.add(hero["src"])
        out.append(hero)
    for f in main.find_all("doc-fancy-image"):
        src = (f.attrs.get("src") or "").strip()
        if not src.startswith("/") or src in seen:
            continue
        seen.add(src)
        image = f.find("doc-image")
        out.append({"src": src, "alt": clean((image.attrs.get("alt") if image else "") or "").rstrip(". ") or None,
                    **caption(f.attrs.get("caption") or "")})
    return out


def details(main):
    out = []
    for c in main.find_all("doc-single-category"):
        template = c.find("template")
        lines = [b[1] for b in blocks(template)] if template else []
        if lines:
            out.append({"name": c.attrs.get("category-name") or None, "header": c.attrs.get("header") or None,
                        "icon": c.attrs.get("icon") or None, "lines": lines})
    for c in main.find_all("doc-multi-category"):
        try:
            names = [clean(x.get("description") or x.get("name") or "") for x in json.loads(c.attrs.get(":categories") or "[]")]
        except ValueError:
            names = []
        if names:
            out.append({"name": c.attrs.get("category-name") or None, "header": c.attrs.get("header") or None,
                        "icon": None, "lines": names})
    return out


def sections(main):
    out = []
    for item in main.find_all("doc-accordion-item"):
        body = blocks(item)
        if body:
            out.append({"title": clean(item.attrs.get("header-text") or "") or None, "blocks": body})
    return out


def parse(markup):
    root = tree(markup)
    main = root.find("main") or root
    title = root.find("title")
    intro = main.find("doc-introduction-text")
    body = main.find("doc-body-text")
    doc_map = main.find("doc-map")
    canonical = next((n.attrs.get("href") for n in root.find_all("link") if n.attrs.get("rel") == "canonical"), None)
    return {
        "title": clean(text_of(title)) if title else None,
        "canonical": canonical,
        "intro": clean(text_of(intro)) if intro else None,
        "body": blocks(body) if body else [],
        "details": details(main),
        "photos": photos(root, main),
        "sections": sections(main),
        # DOC's own map lookup for the page, e.g. "Huts:100040842" or "Walking and Tramping:<page guid>".
        "mapSearch": (doc_map.attrs.get("search-data") or None) if doc_map else None,
    }
