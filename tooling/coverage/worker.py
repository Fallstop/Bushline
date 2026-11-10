"""Resumable coverage worker: download sources ahead, build cells in plan order, checkpoint, evict.

  worker.py run PLAN [PLAN...]   process plans in order (STATE/plans/PLAN.json)
  worker.py serve                 process plans listed in STATE/control/queue, re-reading it while idle

Durable state is STATE/state.db; a cell counts as done only after its object is fsynced and its row
committed, so restarts never redo finished cells. Touch STATE/control/pause to pause.
"""
import json
import os
import shutil
import sqlite3
import sys
import threading
import time
import traceback
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import base as b
import cell
import fetch

WORKERS = int(os.environ.get('BUSHLINE_COVERAGE_WORKERS', '8'))
DOWNLOADS = int(os.environ.get('BUSHLINE_COVERAGE_DOWNLOADS', '8'))
SCRATCH_MAX = int(float(os.environ.get('BUSHLINE_SCRATCH_MAX_GB', '200')) * 1e9)
MIN_FREE = int(float(os.environ.get('BUSHLINE_MIN_FREE_GB', '300')) * 1e9)
LOOKAHEAD = int(os.environ.get('BUSHLINE_COVERAGE_LOOKAHEAD', '3'))
# This process was seen at 7 GB and can gain 3 GB in eight dense cells, leaving the block workers no room under
# MemoryHigh. Leaving at a cell boundary is cheap: systemd restarts it (Restart=always) and all state is on disk.
RECYCLE_RSS = int(float(os.environ.get('BUSHLINE_WORKER_RECYCLE_GB', '3')) * 1e9)
SEEDS = [p for p in os.environ.get('BUSHLINE_COVERAGE_SEEDS', '').split(':') if p] + [str(b.SOURCES / 'topo50')]
SCRATCH = b.STATE / 'scratch'
PAUSE = b.STATE / 'control/pause'
status = {'state': 'starting', 'pid': os.getpid()}
status_lock = threading.Lock()


def db():
    con = sqlite3.connect(b.STATE / 'state.db', timeout=60, isolation_level=None)
    con.execute('PRAGMA journal_mode=WAL')
    con.execute('PRAGMA synchronous=FULL')
    con.executescript('''
      CREATE TABLE IF NOT EXISTS cells(key TEXT PRIMARY KEY, layer TEXT, x INT, y INT, plan TEXT,
        sha256 TEXT, bytes INT, record TEXT, finished TEXT);
      CREATE TABLE IF NOT EXISTS failures(key TEXT, x INT, y INT, error TEXT, at TEXT);
      CREATE TABLE IF NOT EXISTS seeds(key TEXT PRIMARY KEY, sha256 TEXT);
      CREATE TABLE IF NOT EXISTS downloads(path TEXT PRIMARY KEY, bytes INT, seconds REAL, at TEXT);''')
    return con


def log(event, **kw):
    line = json.dumps({'at': time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()), 'event': event, **kw})
    path = b.STATE / 'logs/worker.jsonl'
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open('a') as f:
        f.write(line + '\n')
    print(line, flush=True)


def write_status(**kw):
    with status_lock:
        status.update(kw, updated=time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()), download=dict(fetch.STATS))
        b.save_json(b.STATE / 'status.json', status)


def heartbeat():
    """Refresh status.json every 30 s with a rolling download rate, independent of cell progress."""
    last = (time.monotonic(), fetch.STATS['bytes'])
    while True:
        time.sleep(30)
        now = (time.monotonic(), fetch.STATS['bytes'])
        rate = round((now[1] - last[1]) / (now[0] - last[0]) / 1e6, 2)
        write_status(downloadMBps=rate, scratchGB=round(scratch_bytes() / 1e9, 1),
                     freeGB=round(shutil.disk_usage(b.STATE).free / 1e9))
        with (b.STATE / 'logs/rate.tsv').open('a') as f:  # time-of-day throughput profile
            f.write(f"{status['updated']}\t{status.get('state')}\t{rate}\t{fetch.STREAMS}\n")
        last = now


def scratch_bytes():
    return sum(p.stat().st_blocks * 512 for p in SCRATCH.rglob('*') if p.is_file())


def guard(reason_state='running'):
    """Block while paused or short of disk; returns once work may continue."""
    while True:
        free = shutil.disk_usage(b.STATE).free
        if PAUSE.exists():
            write_status(state='paused', reason='pause switch')
        elif free < MIN_FREE:
            write_status(state='paused', reason=f'free space {free / 1e9:.0f} GB < {MIN_FREE / 1e9:.0f} GB')
        else:
            if status.get('state') == 'paused':
                write_status(state=reason_state, reason=None)
            return
        time.sleep(30)


def source_path(survey, item):
    """Content-addressed by the locked SHA-256, so a re-locked asset never reuses an older copy."""
    suffix = '.tiff' if survey['level'] < 0 else f".L{survey['level']}.tiff"
    return SCRATCH / survey['id'] / f"{item['id']}.{item['sha256'][:16]}{suffix}"


class Deferred(RuntimeError):
    """A prefetch skipped because scratch is over budget; it is resubmitted later."""


class Sources:
    """Deduplicated background acquisition with a scratch budget."""

    def __init__(self, con):
        self.pool = ThreadPoolExecutor(DOWNLOADS)
        self.futures = {}
        self.lock = threading.Lock()
        self.seeded = dict(con.execute('SELECT key, sha256 FROM seeds'))
        self.required = set()  # current cell: exempt from the scratch budget so it can always finish

    def _get(self, survey, item):
        dest = source_path(survey, item)
        if dest.exists():
            return dest
        if survey['level'] < 0:
            p = fetch.seed(item, SEEDS, self.seeded)
            if p:
                return p
        if scratch_bytes() > SCRATCH_MAX and item['sha256'] not in self.required:
            # Prefetch never waits inside the pool (it could starve the current cell's downloads):
            # drop it now; the lookahead resubmits it after eviction frees space.
            with self.lock:
                self.futures.pop(item['sha256'] + str(survey['level']), None)
            write_status(state='waiting', reason='scratch budget full; prefetch deferred')
            raise Deferred(item['id'])
        guard()
        t0 = time.perf_counter()
        try:
            p = fetch.whole(item, dest) if survey['level'] < 0 else fetch.overview(item, survey['level'], dest)
        except fetch.Unverifiable:  # GDAL reads the needed overview level from the verified whole file
            p = fetch.whole(item, source_path({**survey, 'level': -1}, item))
        # Sparse copies are mostly holes; count allocated blocks, which is what was transferred.
        log('downloaded', item=item['id'], survey=survey['id'], level=survey['level'],
            bytes=p.stat().st_blocks * 512, seconds=round(time.perf_counter() - t0, 1))
        return p

    def request(self, plan_cell, current=False):
        out = {}
        with self.lock:
            if current:
                self.required = {it['sha256'] for s in plan_cell['surveys'] for it in s['items']}
            for s in plan_cell['surveys']:
                for it in s['items']:
                    k = it['sha256'] + str(s['level'])
                    f = self.futures.get(k)
                    if f is not None and f.done() and (f.exception() or not Path(f.result()).exists()):
                        del self.futures[k]  # failed earlier, or its file has since been evicted
                    if k not in self.futures:
                        self.futures[k] = self.pool.submit(self._get, s, it)
                    out[it['sha256']] = self.futures[k]
        return out


def rss():
    return int(Path('/proc/self/statm').read_text().split()[1]) * os.sysconf('SC_PAGE_SIZE')


def evict(remaining):
    """Delete scratch sources no pending cell needs (seeds live outside scratch and are never touched)."""
    # A sparse item may have fallen back to a verified whole file (fetch.Unverifiable): keep both forms.
    keep = {source_path({**s, 'level': lv}, it) for c in remaining for s in c['surveys'] for it in s['items']
            for lv in {s['level'], -1}}
    freed = 0
    for p in SCRATCH.rglob('*'):
        if not p.is_file() or p.name.endswith('.tmp'):  # in-flight checkpoint writes are renamed shortly
            continue
        base = next((p.with_name(p.name[:-len(x)]) for x in ('.json', '.part', '.etag') if p.name.endswith(x)), p)
        if base not in keep:
            freed += p.stat().st_blocks * 512
            p.unlink()
    return freed


def winners(plans):
    """(layer, x, y): build key of the last queued plan with that cell, the one a release publishes."""
    out = {}
    for name in plans:
        plan = json.loads((b.STATE / 'plans' / f'{name}.json').read_text())
        spec = cell.SPECS[plan.get('layer', 'aerial')]
        out.update({(spec.layer, c['x'], c['y']): cell.build_key(c, spec) for c in plan['cells']})
    return out


def run(plans, recycle=False):
    if not any(t.name == 'heartbeat' for t in threading.enumerate()):
        threading.Thread(target=heartbeat, name='heartbeat', daemon=True).start()
    con = db()
    # A cell a later plan replaces is never published, so building it (again, once pruned) would be waste.
    win = winners(plans)
    for name in plans:
        plan = json.loads((b.STATE / 'plans' / f'{name}.json').read_text())
        cells = plan['cells']
        spec = cell.SPECS[plan.get('layer', 'aerial')]
        keys = [cell.build_key(c, spec) for c in cells]
        done = {k for k, rec in ((k, json.loads(r)) for k, r in con.execute('SELECT key, record FROM cells'))
                if rec.get('path') is None or b.cell_file(rec)}
        # A recycle restarts this loop, so retrying failures first could keep a run of bad cells ahead of new work.
        tried = {k for k, in con.execute('SELECT DISTINCT key FROM failures')}
        replaced = {k for k, c in zip(keys, cells) if win[(spec.layer, c['x'], c['y'])] != k}
        pending = sorted(((k, c) for k, c in zip(keys, cells) if k not in done and k not in replaced), key=lambda kc: kc[0] in tried)
        log('plan', plan=name, cells=len(cells), pending=len(pending), replaced=len(replaced))
        if pending:  # orphans from earlier plans would otherwise count against the scratch budget
            evict([c for _, c in pending])
        src = Sources(con)
        for i, (key, c) in enumerate(pending):
            failed = False
            for nxt in [cc for _, cc in pending[i:i + LOOKAHEAD]]:
                src.request(nxt)
            guard()
            write_status(state='downloading', plan=name, cell=f"{c['x']}/{c['y']}", label=c.get('label'),
                         done=len(cells) - len(pending) + i, total=len(cells))
            try:
                paths = {h: f.result() for h, f in src.request(c, current=True).items()}
                guard()
                write_status(state='building')
                rec = cell.build(c, {h: str(p) for h, p in paths.items()}, b.STATE / 'work' / key[:16],
                                 b.STATE / 'cells' / spec.layer, WORKERS, spec)
                rec.update(key=key, lock=plan['lock'], lockSha256=plan['lockSha256'], label=c.get('label'), terrain=c.get('terrain'), tier=c.get('tier'),
                           surveyInputs=[{'id': s['id'], 'level': s['level'], 'items': len(s['items'])}
                                         for s in c['surveys']])
                con.execute('INSERT OR REPLACE INTO cells VALUES (?,?,?,?,?,?,?,?,?)',
                            (key, spec.layer, c['x'], c['y'], name, rec.get('sha256'), rec.get('bytes'),
                             json.dumps(rec), time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime())))
                log('cell', **{k: rec[k] for k in ('x', 'y', 'tiles', 'wallS') if k in rec}, bytes=rec.get('bytes'))
            except Exception as e:  # keep going; failures are retried on the next start
                con.execute('INSERT INTO failures VALUES (?,?,?,?,?)', (key, c['x'], c['y'], repr(e),
                                                                     time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime())))
                log('failed', x=c['x'], y=c['y'], error=repr(e), trace=traceback.format_exc()[-2000:])
                failed = True
            finally:
                shutil.rmtree(b.STATE / 'work' / key[:16], ignore_errors=True)
                for h, s in list(src.seeded.items()):
                    con.execute('INSERT OR REPLACE INTO seeds VALUES (?,?)', (h, s))
            freed = evict([cc for _, cc in pending[i if failed else i + 1:]])  # keep a failed cell's sources
            if freed:
                log('evicted', bytes=freed)
            if recycle and rss() > RECYCLE_RSS:
                log('recycle', rssBytes=rss())
                write_status(state='recycling', reason='waiting for in-flight downloads, then restarting')
                src.pool.shutdown(wait=True, cancel_futures=True)
                sys.exit(75)
        src.pool.shutdown(wait=True)
    write_status(state='idle', reason='all plans processed')


def serve():
    queue = b.STATE / 'control/queue'
    while True:
        plans = [l.strip() for l in queue.read_text().splitlines() if l.strip()] if queue.exists() else []
        run(plans, recycle=True)
        time.sleep(300)


if __name__ == '__main__':
    if sys.argv[1:2] == ['serve']:
        serve()
    elif len(sys.argv) >= 3 and sys.argv[1] == 'run':
        run(sys.argv[2:])
    else:
        sys.exit(__doc__)
