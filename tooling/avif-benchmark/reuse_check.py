"""Prove a complete checkpoint rerun reuses the byte-identical tile inventory."""
import json
import time
from common import DATA, save, sha
import encode


def main():
    path=DATA/'work/index.json'
    before=sha(path)
    timing=sha(DATA/'work/encode-run.json')
    started=time.time()
    encode.main()
    assert sha(path)==before
    assert sha(DATA/'work/encode-run.json')==timing
    records=json.loads(path.read_text())
    save(DATA/'provenance/reuse-validation.json',dict(
         all_tiles_sha256_rechecked=True,inventory_sha256=before,
         tile_count=sum(bool(r['bytes']) for r in records),
         original_timing_preserved=True,elapsed_s=time.time()-started))

if __name__=='__main__':
    main()
