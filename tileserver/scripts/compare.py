#!/usr/bin/env python3
"""Check that two tile servers answer a list of requests alike: status, headers and body.

Run a new build beside the deployed one, over the same store, before swapping it in:

    uv run --no-project tileserver/scripts/compare.py \\
        http://127.0.0.1:8088 http://127.0.0.1:8098 --urls requests.txt

The list has one path a line, as `tiles-bench sample` writes it. Every path is asked for
plainly, and every seventh also as HEAD, with an If-None-Match that matches and one that
does not, with four ranges, and with gzip. Two gzip bodies may be packed differently: then
what is in them has to be the same, and the ETag of each has to be the hash of its bytes.
"""
import argparse
import collections
import gzip
import hashlib
import http.client
import itertools
import sys
import urllib.parse

RANGES = ('bytes=0-126', 'bytes=-1000', 'bytes=5000-', 'bytes=1-0')
SHOWN = 20
Answer = collections.namedtuple('Answer', 'status headers body')


class Server:
    def __init__(self, origin, ignore):
        parts = urllib.parse.urlsplit(origin)
        if parts.scheme != 'http' or not parts.hostname:
            sys.exit(f'{origin} is not an http:// origin')
        self.connection = http.client.HTTPConnection(parts.hostname, parts.port, timeout=60)
        self.ignore = ignore

    def ask(self, method, path, request):
        # http.client would ask for the identity encoding by itself.
        self.connection.putrequest(method, path, skip_accept_encoding=True)
        for name, value in request.items():
            self.connection.putheader(name, value)
        self.connection.endheaders()
        r = self.connection.getresponse()
        body = r.read()
        headers = collections.defaultdict(list)
        for name, value in r.getheaders():
            if name.lower() not in self.ignore:
                headers[name.lower()].append(value)
        return Answer(r.status, dict(headers), body)


def variants(n, etag):
    """The ways to ask for path number `n`, by name."""
    yield 'GET', 'GET', {}
    if n % 7:
        return
    yield 'HEAD', 'HEAD', {}
    if etag:
        yield 'If-None-Match', 'GET', {'If-None-Match': etag}
    yield 'stale If-None-Match', 'GET', {'If-None-Match': '"sha256-0"'}
    for wanted in RANGES:
        yield wanted, 'GET', {'Range': wanted}
    yield 'Accept-Encoding: gzip', 'GET', {'Accept-Encoding': 'gzip'}


def unpacked(answer):
    """A whole gzip answer without what depends on how it is packed, any other as it is."""
    if answer.status != 200 or answer.headers.get('content-encoding') != ['gzip'] or not answer.body:
        return answer
    if answer.headers.get('etag') != [f'"sha256-{hashlib.sha256(answer.body).hexdigest()}"']:
        return answer
    rest = {k: v for k, v in answer.headers.items() if k not in ('content-encoding', 'content-length', 'etag')}
    return Answer(200, rest, gzip.decompress(answer.body))


def alike(a, b):
    if a == b:
        return True
    if 'gzip' not in a.headers.get('content-encoding', []) + b.headers.get('content-encoding', []):
        return False
    # One of them may not pack this answer at all.
    plain = [Answer(x.status, {k: v for k, v in x.headers.items() if k not in ('content-length', 'etag')}, x.body)
             if 'content-encoding' not in x.headers else unpacked(x) for x in (a, b)]
    return plain[0] == plain[1]


def line(answer):
    headers = ' | '.join(f'{k}: {", ".join(v)}' for k, v in sorted(answer.headers.items()))
    return f'{answer.status} {len(answer.body)} bytes  {headers}'


def main():
    names = lambda text: {name.strip().lower() for name in text.split(',')}
    p = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    p.add_argument('expected', help='origin to compare with, such as that of the deployed server')
    p.add_argument('actual', help='origin of the server to check')
    p.add_argument('--urls', required=True, help='the list of requests')
    p.add_argument('--limit', type=int, help='compare only so many paths, from the start of the list')
    p.add_argument('--ignore', type=names, default='date', help='headers that may differ, with commas between (default: date)')
    p.add_argument('--allow-added', type=names, default='', help='headers that only the server to check may send')
    args = p.parse_args()
    with open(args.urls) as f:
        paths = [text.rstrip('\n') for text in itertools.islice((x for x in f if x.startswith('/')), args.limit)]
    if not paths:
        sys.exit('empty request list')
    expected, actual = Server(args.expected, args.ignore), Server(args.actual, args.ignore)
    compared = different = 0
    for n, path in enumerate(paths):
        etag = expected.ask('GET', path, {}).headers.get('etag', [None])[0] if n % 7 == 0 else None
        for name, method, request in variants(n, etag):
            a = expected.ask(method, path, request)
            b = actual.ask(method, path, request)
            added = args.allow_added - a.headers.keys()
            b = b._replace(headers={k: v for k, v in b.headers.items() if k not in added})
            compared += 1
            if not alike(a, b):
                different += 1
                if different <= SHOWN:
                    print(f'DIFFERENT {name} {path}\n  expected {line(a)}\n  actual   {line(b)}', file=sys.stderr)
    print(f'{compared} responses compared over {len(paths)} paths, {different} different')
    sys.exit('responses differ' if different else 0)


if __name__ == '__main__':
    main()
