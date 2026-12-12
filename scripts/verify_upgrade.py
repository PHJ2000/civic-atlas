"""Rehearse a v1.4.0 or v1.5.0 upgrade on disposable data using two executable WARs."""
import argparse
from contextlib import contextmanager
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import time
from urllib.request import Request, urlopen
from urllib.error import URLError

BACKUP = Path(__file__).with_name("atlas_backup.py")


def api(base, path, method="GET", body=None):
    data = None if body is None else json.dumps(body).encode()
    req = Request(base + path, data=data, method=method, headers={"Content-Type": "application/json"})
    with urlopen(req, timeout=4) as response:
        raw = response.read()
        return json.loads(raw) if raw else None


@contextmanager
def server(war, database):
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    base = f"http://127.0.0.1:{port}/api/reports"
    with tempfile.TemporaryFile() as log:
        proc = subprocess.Popen(["java", "-jar", war, f"--server.port={port}"],
                                env={**os.environ, "ATLAS_DATA": str(database), "ATLAS_BIND": "127.0.0.1"},
                                stdout=log, stderr=subprocess.STDOUT)
        try:
            for _ in range(150):
                try:
                    api(base, "")
                    break
                except URLError:
                    if proc.poll() is not None:
                        log.seek(0)
                        raise RuntimeError(log.read().decode())
                    time.sleep(.2)
            else:
                raise TimeoutError("Startup timeout")
            yield base
        finally:
            proc.terminate()
            proc.wait(timeout=30)


def rehearsal(old, new, root):
    db = root / "atlas"
    with server(old, db) as base:
        api(base, "", "POST", {"description":"가로등 고장", "lat":37.5699, "lon":126.9778})
        rid = "/" + str(api(base, "")[0]["id"])
        api(base, rid + "/facility", "PATCH", {"facilityId":"ST-1611", "version":0, "reason":"현장 확인"})
        api(base, rid, "PATCH", {"category":"조명"})
        for stage in ["진행", "완료"]:
            api(base, rid + "/stage", "PATCH", {"stage":stage})
        old_rows = api(base, "")
        changes = api(base, rid + "/facility-changes")
    with server(new, db) as base:
        migrated = api(base, "")
        assert len(migrated) == len(old_rows)
        for row, prior in zip(migrated, old_rows):
            assert {k: row[k] for k in prior} == prior
            assert row["receivedAt"] == prior.get("receivedAt")
            assert row["workVersion"] == 0 and not row["urgent"]
            assert row["assignee"] is None and row["dueOn"] is None
        assert api(base, rid + "/facility-changes") == changes
        api(base, "", "POST", {"description":"보도블록 파손", "lat":37.5699, "lon":126.9778})
        new_rid = "/" + str(api(base, "")[0]["id"])
        api(base, new_rid + "/dispatch", "PATCH", {
            "version":0, "assignee":"현장 1팀", "dueOn":"2026-12-17", "urgent":True, "note":"보도 확인"})
        work = api(base, new_rid + "/work-history")
        assert work[0]["note"] == "보도 확인"
        expected = api(base, "")
        assert expected[0]["receivedAt"]
    backup = root / "backup.zip"
    subprocess.run([sys.executable, BACKUP, "backup", new, db.with_suffix(".mv.db"), backup], check=True)
    refused = subprocess.run([sys.executable, BACKUP, "restore", backup, db.with_suffix(".mv.db")],
                             capture_output=True)
    assert refused.returncode != 0, "Restore overwrote an existing database"
    corrupt = root / "truncated.zip"
    corrupt.write_bytes(backup.read_bytes()[:256])
    partial = root / "partial.mv.db"
    refused = subprocess.run([sys.executable, BACKUP, "restore", corrupt, partial], capture_output=True)
    assert refused.returncode != 0 and not partial.exists(), "Partial database published"
    restored = root / "restored"
    subprocess.run([sys.executable, BACKUP, "restore", backup, restored.with_suffix(".mv.db")], check=True)
    with server(new, restored) as base:
        assert api(base, "") == expected
        assert api(base, rid + "/facility-changes") == changes
        assert api(base, new_rid + "/work-history") == work
    print(f"PASS: {old.name} upgrade, timestamps, facility changes, work history and restored reports")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("old", type=Path)
    parser.add_argument("new", type=Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as root:
        rehearsal(args.old.resolve(), args.new.resolve(), Path(root))
