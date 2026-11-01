"""Lock/restore all acquired entities; pin immutable bytes and original receipts."""
import json
import sys
from common import DATA, ROOT, dump, fetch, sha

LOCK = DATA/'provenance/inputs.lock.json'


def freeze():
    records = []
    for path in sorted((DATA/'raw').rglob('*')):
        if not path.is_file() or path.name.endswith(('.receipt.json','.part')):
            continue
        name = str(path.relative_to(DATA/'raw'))
        receipt = json.loads(path.with_name(path.name+'.receipt.json').read_text())
        assert sha(path) == receipt['sha256'] and path.stat().st_size == receipt['bytes']
        records.append(dict(name=name, **receipt))
    if LOCK.exists():
        old = json.loads(LOCK.read_text())
        assert all(record in records for record in old), 'Locked evidence changed'
        dump(LOCK,records)
    else:
        dump(LOCK,records)


def restore():
    for record in json.loads(LOCK.read_text()):
        request = record['request']
        identity = None
        if request['range']:
            identity = {'etag':record['headers']['etag'],
                        'size':int(record['headers']['content-range'].split('/')[1])}
        fetch(request['url'],record['name'],record['bytes'],request['range'],identity,record['sha256'])


if __name__ == '__main__':
    freeze() if sys.argv[1:] == ['--freeze'] else restore()
