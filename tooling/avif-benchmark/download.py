"""Download at most four pinned COGs concurrently, validating resumed ranges."""
import json
import time
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from common import DATA, save, sha


def acquire(s):
    dest = DATA / 'sources' / (s['id'] + '.tiff')
    dest.parent.mkdir(exist_ok=True)
    receipt = dest.with_suffix('.receipt.json')
    if dest.exists():
        assert receipt.exists() and sha(dest) == s['sha256']
        old=json.loads(receipt.read_text())
        assert all(old[k]==s[k] for k in ('url','bytes','etag','sha256'))
        assert dest.stat().st_size == s['bytes']
        return
    part = dest.with_suffix('.part')
    journal = DATA / 'work' / (s['id'] + '.transfers.json')
    history = json.loads(journal.read_text()) if journal.exists() else []
    start = time.time()
    for attempt in range(4):
        offset = part.stat().st_size if part.exists() else 0
        if offset == s['bytes']:
            break
        headers = {'If-Match': s['etag']}
        if offset:
            headers['Range'] = f'bytes={offset}-'
        event = dict(start=time.time(), offset=offset, received=0, complete=False)
        history.append(event)
        save(journal, history)
        try:
            with urllib.request.urlopen(urllib.request.Request(s['url'], headers=headers), timeout=120) as r:
                assert r.headers['ETag'] == s['etag']
                assert int(r.headers['Content-Length']) == s['bytes'] - offset
                if offset:
                    assert r.status == 206
                    assert r.headers['Content-Range'] == f"bytes {offset}-{s['bytes']-1}/{s['bytes']}"
                else:
                    assert r.status == 200
                with part.open('ab') as f:
                    while b := r.read(1024 * 1024):
                        f.write(b)
                        event['received'] += len(b)
                        save(journal, history)
                event['complete'] = True
                event['seconds'] = time.time() - event['start']
                save(journal, history)
                break
        except (OSError, TimeoutError) as e:
            event['error'] = str(e)
            save(journal, history)
            if attempt == 3:
                raise
            time.sleep(2 ** attempt)
    assert part.stat().st_size == s['bytes'] and sha(part) == s['sha256'], s['id']
    part.replace(dest)
    save(receipt, dict(**s, received_bytes=sum(e['received'] for e in history),
         disk_bytes=dest.stat().st_blocks*512, seconds=time.time()-start,
         sha256_verified=True))
    print(s['id'], s['bytes'], 'verified', flush=True)


def main():
    selection = json.loads((DATA/'provenance/selection.json').read_text())
    assert selection['planned_source_bytes'] <= 50 * 1024**3
    # A resumed request appends at the last durable byte; no complete-object retry.
    started = time.time()
    with ThreadPoolExecutor(max_workers=4) as pool:
        list(pool.map(acquire, selection['sources']))
    run_path=DATA/'work/download-run.json'
    if run_path.exists():
        run_path=DATA/'work/download-latest-reuse-run.json'
    save(run_path, dict(start=started, elapsed_s=time.time()-started))

if __name__ == '__main__':
    main()
