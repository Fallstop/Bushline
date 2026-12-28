#!/usr/bin/env python3
"""Check what keeps the tile server up: its first process and the workers.

    uv run --no-project tileserver/scripts/process-test.py "$(tileserver/scripts/build.sh)"

The tests in Blood run a server within their own process. This runs the program over a tiny
store and ends its workers, takes away the reader of its log and its own file, and stops it.
"""
import http.client
import os
import pathlib
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import time

HERE = pathlib.Path(__file__).resolve().parent
STARTED = []


def until(what, seconds, test):
    end = time.monotonic() + seconds
    while not test():
        if time.monotonic() > end:
            sys.exit(f'not within {seconds} s: {what}')
        time.sleep(0.02)


class Server:
    def __init__(self, program, store):
        with socket.create_server(('127.0.0.1', 0)) as s:
            self.port = s.getsockname()[1]
        command = [program, '--data-dir', store, 'serve', '--listen', f'127.0.0.1:{self.port}', '--workers', '2']
        # SIGPIPE ends a program started so, unless it sees to that itself. It is the same in a shell and in Docker.
        self.process = subprocess.Popen(command, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        STARTED.append(self.process)
        until('the server answers', 10, self.answers)

    def answers(self, path='/healthz'):
        connection = http.client.HTTPConnection('127.0.0.1', self.port, timeout=5)
        try:
            connection.request('GET', path)
            return connection.getresponse().status == 200
        except (OSError, http.client.HTTPException):
            return False
        finally:
            connection.close()

    def workers(self):
        found = []
        for stat in pathlib.Path('/proc').glob('[0-9]*/stat'):
            try:
                state, parent = stat.read_text().rsplit(')', 1)[1].split()[:2]
            except OSError:
                continue
            if int(parent) == self.process.pid and state != 'Z':
                found.append(int(stat.parent.name))
        return found

    def end_workers(self, pids):
        """End these workers, and wait until none of them is left."""
        for pid in pids:
            os.kill(pid, signal.SIGKILL)
        until('killed workers are gone', 5, lambda: not set(pids) & set(self.workers()))


def main(program, folder):
    subprocess.run([sys.executable, HERE / 'small-inputs.py', folder], check=True)
    store = folder / 'store'
    configs = [x for name in ('osm', 'topo50', 'aerial') for x in ('--config', f'{name}.json')]
    order = ['assemble', '--release', 'one', '--published', '2026-11-01T00:00:00Z', *configs]
    subprocess.run([program, '--data-dir', store, *order], cwd=folder, check=True)
    copy, away = folder / 'server', folder / 'away'
    shutil.copy(program, copy)

    s = Server(copy, store)
    until('two workers', 5, lambda: len(s.workers()) == 2)
    s.end_workers(s.workers()[:1])
    assert s.answers(), 'one worker left does not answer'
    until('a new worker', 5, lambda: len(s.workers()) == 2)
    s.end_workers(s.workers())
    until('new workers answer', 10, s.answers)
    print('workers that die are replaced')

    until('two workers', 10, lambda: len(s.workers()) == 2)
    before = s.workers()
    s.process.stdout.close()
    assert all(s.answers('/v1/release') for _ in range(40)), 'without a reader for its log it does not answer'
    assert s.workers() == before, 'without a reader for its log workers die'
    print('a log that nobody reads ends nothing')

    copy.rename(away)
    s.end_workers(before[:1])
    time.sleep(0.5)
    assert s.process.poll() is None and s.answers(), 'a worker that cannot be started ends the server'
    away.rename(copy)
    until('a worker once there is a program again', 10, lambda: len(s.workers()) == 2)
    print('a worker that cannot be started is tried again')

    s.process.terminate()
    assert s.process.wait(3) == 0 and not s.answers()
    s = Server(copy, store)
    s.process.kill()
    s.process.wait()
    until('workers end with the first process', 10, lambda: not s.answers())
    print('all processes end together')


if __name__ == '__main__':
    with tempfile.TemporaryDirectory() as folder:
        try:
            main(pathlib.Path(sys.argv[1]).resolve(), pathlib.Path(folder))
        finally:
            for process in STARTED:
                process.kill()
