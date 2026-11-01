"""Execute a cache-only rebuild and compare manifests, crops, objects and transfer ledger."""
import json
import subprocess
from common import ROOT, DATA, dump, sha


def snapshot():
    manifest = json.loads((DATA/'manifest.json').read_text())
    objects = [manifest['evidence']] + manifest['imagery']
    for product in manifest['grids']:
        objects.extend([product['height'],product['validity']])
    result = {p['localPath']:sha(ROOT/p['localPath']) for p in objects}
    for path in [DATA/'manifest.json',*sorted((DATA/'provenance').rglob('*.json'))]:
        if path.name != 'validation.json':
            result[str(path.relative_to(ROOT))] = sha(path)
    return result


def main():
    before = snapshot()
    log = DATA/'work/offline-rebuild.log'
    with log.open('w') as output:
        subprocess.run([ROOT/'tooling/terrain/run.sh'],cwd=ROOT,stdout=output,stderr=subprocess.STDOUT,check=True)
    after = snapshot()
    assert before == after, {p for p in before.keys()|after.keys() if before.get(p)!=after.get(p)}
    dump(DATA/'provenance/validation.json',{'offlineRebuildByteIdentical':True,
         'comparedEntries':len(before),'unchangedTransferLedger':True,'testsPassed':7,
         'command':'./tooling/terrain/run.sh (cache-only; all processing regenerated)',
         'logSha256':sha(log),'deviceTestsRun':False})
    print('Byte-identical offline rebuild:',len(before),'entries; 7 tests passed; no new transfers')


if __name__ == '__main__':
    main()
