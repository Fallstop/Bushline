"""What DOC says of the rivers and of the tides on a walk, in its own whole sentences.

Where DOC says nothing, neither does this: silence is not that there is nothing to cross."""
import re

from watch_stops import plain

LIMIT = 220
_WATER = r"\b(?:rivers?|streams?|creeks?|burn|fords?|(?:heavy |after |during )rain\w*|flood\w*|water|(?:high|low) flows?|inlet|lake levels?)\b"
_UNBRIDGED = r"\bun-?bridged\b|\b(?:not|n't) have (?:a )?bridges?\b|\bnot (?:all|always)\b.*\bbridged\b" \
             r"|\b(?:no|without a) bridges?\b|\bbridge\b.*\b(?:has been|was) (?:removed|destroyed|washed)"
_IMPASSABLE = r"\bimpass?able\b|\bun-?crossable\b|\bcannot be crossed\b|\bonly crossable\b|\bcut off\b|\binaccessible\b" \
              r"|\b(?:unsafe|dangerous|hazardous|treacherous)\b|\b(?:difficult|impossible|tricky) (?:stream )?to (?:cross|ford)\b" \
              r"|\bcross\w*\b[^,;-]*\b(?:difficult|impossible)\b|\(difficult when high\)|\btoo high to (?:cross|ford)\b" \
              r"|\b(?:not|n't) (?:always )?(?:be )?(?:possible|safe|crossable|passable)\b|\b(?:un|not )able to (?:be )?(?:cross|ford)"


def _all(*patterns: str) -> list[re.Pattern]:
    return [re.compile(p, re.I) for p in patterns]


def _both(a: str, b: str) -> str:
    """Looked for from the start only: a search that begins again at every letter takes minutes over all walks."""
    return rf"^(?=.*(?:{a}))(?=.*(?:{b}))"


# What a walker must know first comes first.
RIVERS = _all(
    _both(_WATER, r"\bfatal(?:ity|ities)\b|\bdied\b"),
    _both(_UNBRIDGED, _IMPASSABLE),
    _both(_WATER, _IMPASSABLE),
    _UNBRIDGED,
    _both(_WATER, r"\b(?:not|n't|never|only) (?:to |be )?(?:attempt|try|cross)"),
    r"\b(?:rivers?|streams?|creeks?|water levels?|valleys?|tracks?|road)\b.*\bfloods?\b|\bflood(?:ed|ing)\b"
    r"|\b(?:rivers?|streams?|creeks?|water levels?)\b.*\b(?:rise|rises|rising|run)\b.*\b(?:quickly|rapidly|fast|rain)\b",
    r"\b(?:river|stream|creek)s?(?:/stream)? crossings\b"
    r"|\b(?:river|stream|creek) crossing\b(?!,| (?:and|skills?|experience|is essential))"
    r"|\bcrossings? of (?:the )?(?:\w+ ){1,3}(?:river|stream|creek)|\b(?:to|must) (?:wade|ford)\b|\b(?:fords|fording)\b"
    r"|\b(?:wet feet|feet wet)\b",
    r"\b(?:river|stream) crossing\b.*\b(?:skills?|experience|essential|navigation)\b",
)
TIDES = _all(
    _both(r"\bonly\b", r"\bhours?\b.*\b(?:low|high) ?tide"),
    r"\bhours?\b.*\b(?:low|high) ?tide|\blow tide\b.*\bhours?\b",
    r"\bonly\b.*\blow\b.*\btide|\blow\b.*\bonly\b|\blimited to low tide\b",
    _both(r"\bhigh[- ]?tides?\b|\btides?\b|\btidal\b",
          _IMPASSABLE + r"|\brestrict|\bblock|\bsubmerged\b|\bdeep\b|\bflood|\bwash\b|\bsurges?\b|\bdelay|\bavoid\b|\bdifficult\b"
          r"|\bnot be able\b|\bwet and boggy\b"),
    r"\b(?:check|avoid|beware of|be aware of|care with)\b.*\btid(?:e|es|al)\b|\b(?:entrance|crossing)\b.*\btidal\b|\bcross\w*\b.*\btidal\b"
    r"|\btidal crossing\b|\bcrossed at low tide\b|\beasier to cross at low tide\b|\bwaded at low tide\b",
)
_TIDE = re.compile(r"tid(?:e|es|al)\b", re.I)
# For anybody anywhere, for drivers and boats, or not of the walking at all.
_NOT = re.compile("|".join((
    r":$|^(?:have|learn|make sure|plan for)\b|\bhow to\b|\bif you plan to cross|\bsigns of an unsafe\b|\bcannot find safe\b",
    r"\bsnow, high rainfall\b|\bcheck the latest forecast\b|^this site may be\b|\bdoes not manage\b|\bnever cross barriers\b",
    r"\bemergency shelter, for\b|\bcamp elsewhere\b|\bfood and water\b|\bdrink|\bwebsite\b|\btoilet\b|\bthree options\b",
    r"\b[24] ?wd\b|\bvehicles?\b|\bdriv(?:e|er|ing)\b|\bpark (?:at|in|before)\b|\bcar ?park\b.*\b(?:ford|crossing)\b",
    r"\blotkow road:|\bbefore entry\b|\bmigration filling\b|\bchoked\b|\bford (?:at|on) the dart\b|\bprivate ford\b",
    r"\bswim|\bfish|\bcanoe|\bpaddling\b|\bobstacles will\b|\bby boat\b|\bboat access\b|\byour boat\b",
    r"\bbirds?\b|\bseals\b|\bwildlife\b|\bplants\b|\bkahikatea\b|\bflooded forest\b|\balluvial\b|\brivers of ice\b",
    r"\bmining|\bsluic|\bstudents\b|\bcoach road was\b|\bdiscontinued\b|\bsince then\b|\boften had to be\b|\breshaped\b",
    r"\btakes its name\b|\breplaces the\b|\bdestroyed in the\b|\bfebruary 2020\b|\bflood damage the\b|\bflood (?:plain|debris|channel)",
    r"\bflooded canyon\b|\bimpassable (?:gorge|bluffs)\b|\bbluffs?\b.*\bimpassable\b|\bavalanche terrain\b|\bterrain is dangerous\b",
    r"\breward\b|\bmeanders along\b|\briver mouths\b|\bfall from the race\b|\bcross the dam\b|\balternative (?:routes|parallel)\b",
    r"\bto descend\b|\bin winter\b|\breverse direction\b|^after the \w+ crossing|\bpoint again\b|^only cross the inlet\b",
    r"\b(?:not|n't) cross (?:this|the) (?:swing ?|suspension ?)?bridge(?! over)|\(do not cross\)|\bstone bridge\b",
    r"\ball (?:\w+ )*crossings\b.*\bbridged\.?$|\bover all\b|\bno (?:\w+ )?(?:river|stream) crossings\b",
    r"\btidal (?:waves|platforms|pools|sand ?flats|flats)\b")), re.I)
_GETTING_THERE = re.compile(r"\byou (?:will |'ll )?(?:need|have) to (?:wade|ford|cross)|\bthis track crosses\b"
                            r"|\bno bridge over\b|\btides?\b", re.I)
_LEANS = re.compile(
    r"(?:it(?! is recommended)|its|it's(?! recommended)|they|them|both|then|however|although|otherwise|in particular|if it"
    r"|assess (?:it|them)|be wary of these|the ford|the crossing|there is no bridge across this)\b"
    r"|(?:this|these|that|those) (?!tracks?\b|routes?\b|walk\b|trip\b|tramp\b|circuit\b|valleys?\b|area\b)", re.I)
_LEADS = re.compile(r"in (?:normal|low|dry) ", re.I)
_SENTENCE = re.compile(r"(?<=[.!?])\s+(?=[A-Z0-9ĀĒĪŌŪ“\"‘])")


def _sentences(walk: dict) -> list[tuple[str, bool, bool]]:
    """Each sentence, whether it is of the walk itself, and whether it says nothing without the one before it: "They can
    rise quickly." """
    texts = [("", walk.get("intro") or "")] + [("", b[1]) for b in walk.get("body", []) if b[0] != "h"]
    texts += [(s["title"], b[1]) for s in walk.get("sections", []) for b in s["blocks"] if b[0] != "h"]
    found = []
    for title, text in texts:
        for i, sentence in enumerate(filter(None, map(plain, _SENTENCE.split(text)))):
            of_walk = title != "Getting there" or bool(_GETTING_THERE.search(sentence))
            found.append((sentence[0].upper() + sentence[1:], of_walk, i > 0 and bool(_LEANS.match(sentence))))
    return found


def _new(sentence: str, said: set[str]) -> bool:
    words = set(re.findall(r"\w{4}", sentence.lower()))
    return len(words - said) > 0.4 * len(words)


def _said(walk: dict, phrases: list[re.Pattern], wanted) -> str:
    """The sentences worth most that fit, in DOC's order."""
    sentences, ranked = _sentences(walk), []
    for i, (sentence, of_walk, leans) in enumerate(sentences):
        worth = next((n for n, p in enumerate(phrases) if p.search(sentence)), None)
        whole = [i - 1, i] if leans else [i]
        if worth is not None and of_walk and wanted(sentence) and not _LEADS.match(sentence) \
                and not any(_NOT.search(sentences[k][0]) for k in whole):
            ranked.append((worth, whole))
    chosen: list[int] = []
    for _, whole in sorted(ranked, key=lambda r: r[0]):
        more = [k for k in whole if k not in chosen]
        said = {w for k in chosen for w in re.findall(r"\w{4}", sentences[k][0].lower())}
        fits = sum(len(sentences[k][0]) + 1 for k in chosen + more) <= LIMIT + 1
        if more and fits and _new(sentences[whole[-1]][0], said):
            chosen += more
    return " ".join(s if s[-1] in ".!?" else s + "." for s in (sentences[k][0] for k in sorted(chosen)))


def rivers(walk: dict) -> str:
    return _said(walk, RIVERS, lambda s: not _TIDE.search(s))


def tides(walk: dict) -> str:
    return _said(walk, TIDES, _TIDE.search)
