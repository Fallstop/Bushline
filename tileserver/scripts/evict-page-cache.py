#!/usr/bin/env python3
"""Drop the listed files from the OS page cache, for a cold benchmark run without root.

Reads one path per line (the `sample --objects` list). Only clean, unmapped pages are
dropped, and only for these files, so a server sharing the store keeps the rest of its cache.
"""
import os
import sys

dropped = 0
for line in open(sys.argv[1]):
    path = line.strip()
    if not path:
        continue
    fd = os.open(path, os.O_RDONLY)
    try:
        os.posix_fadvise(fd, 0, 0, os.POSIX_FADV_DONTNEED)
        dropped += 1
    finally:
        os.close(fd)
print(f"dropped {dropped} files from the page cache")
