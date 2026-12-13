"""Exercise a legacy WAR and Civic Atlas 2 on a disposable database only."""

import argparse
import json
import os
import re
import secrets
import socket
import subprocess
import sys
import tempfile
import time
from contextlib import contextmanager
from http.cookiejar import CookieJar
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import HTTPCookieProcessor, ProxyHandler, Request, build_opener

BACKUP = Path(__file__).with_name("atlas_backup.py")


class Client:
    def __init__(self, base):
        self.base = base
        self.opener = build_opener(ProxyHandler({}), HTTPCookieProcessor(CookieJar()))
        self.headers = {}

    def call(self, path, method="GET", body=None):
        data = None if body is None else json.dumps(body).encode()
        typ = "application/json"
        if path == "/login":
            data = urlencode(body).encode()
            typ = "application/x-www-form-urlencoded"
        req = Request(
            self.base + path,
            data=data,
            method=method,
            headers={"Content-Type": typ, **self.headers},
        )
        with self.opener.open(req, timeout=7) as response:
            content = response.read()
            return json.loads(content) if content else None

    def reports(self, path="", method="GET", body=None):
        return self.call("/api/reports" + path, method, body)

    def team(self, password, ticket=None):
        state = self.call("/api/session")
        assert state["team"] and not state["login"]
        self.headers = {state["header"]: state["token"]}
        if ticket:
            code = re.search("^CODE = (.+)$", ticket.read_text(encoding="utf-8"), re.M)[
                1
            ]
            self.call(
                "/api/enroll",
                "POST",
                {"login": "admin", "password": password, "code": code},
            )
            ticket.unlink()
        self.call("/login", "POST", {"username": "admin", "password": password})
        state = self.call("/api/session")
        assert state["login"] == "admin" and state["privilege"] == "ADMIN"
        self.headers = {state["header"]: state["token"]}


@contextmanager
def server(war, database, password=None, enroll=False):
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    client = Client(f"http://127.0.0.1:{port}")
    modern = password is not None
    ticket = database.parent / "test.setup"
    env = {
        k: v
        for k, v in os.environ.items()
        if not k.startswith(("ATLAS_", "SPRING_", "SERVER_"))
    }
    env.update(ATLAS_DATA=str(database), ATLAS_BIND="127.0.0.1")
    args = ["java", "-jar", war, f"--server.port={port}"]
    if modern:
        args.append(f"--atlas.ticket-file={ticket}")
    with tempfile.TemporaryFile() as log:
        proc = subprocess.Popen(
            args, cwd=database.parent, env=env, stdout=log, stderr=subprocess.STDOUT
        )
        try:
            for _ in range(220):
                try:
                    if modern:
                        client.call("/api/session")
                        if enroll and (
                            not ticket.is_file() or ticket.stat().st_size == 0
                        ):
                            time.sleep(0.1)
                            continue
                    else:
                        client.reports()
                        if len(client.reports()) < 3:
                            time.sleep(0.1)
                            continue
                    break
                except URLError:
                    if proc.poll() is not None:
                        log.seek(0)
                        raise RuntimeError(log.read().decode())
                    time.sleep(0.2)
            else:
                raise TimeoutError("Startup timeout")
            if modern:
                try:
                    client.reports()
                except HTTPError as err:
                    assert err.code == 401
                else:
                    raise AssertionError("Reports should require authentication")
                client.team(password, ticket if enroll else None)
            yield client
        finally:
            proc.terminate()
            proc.wait(timeout=30)
            log.seek(0)
            assert not re.search(rb"(?m)^CODE = ", log.read())


def rehearsal(old, new, root):
    db = root / "atlas"
    password = secrets.token_urlsafe(32)
    with server(old, db) as client:
        api = client.reports
        api("", "POST", {"description": "가로등 고장", "lat": 37.5699, "lon": 126.9778})
        rid = "/" + str(api()[0]["id"])
        api(
            rid + "/facility",
            "PATCH",
            {"facilityId": "ST-1611", "version": 0, "reason": "현장 확인"},
        )
        api(rid, "PATCH", {"category": "조명"})
        for stage in ["진행", "완료"]:
            api(rid + "/stage", "PATCH", {"stage": stage})
        if "workVersion" in api()[0]:
            api(
                "",
                "POST",
                {"description": "이전 업무", "lat": 37.5699, "lon": 126.9778},
            )
            api(
                "/" + str(api()[0]["id"]) + "/dispatch",
                "PATCH",
                {
                    "assignee": "보수팀",
                    "dueOn": "2026-12-16",
                    "urgent": False,
                    "note": "예전 메모",
                    "version": 0,
                },
            )
        old_rows = api()
        changes = api(rid + "/facility-changes")
    with server(new, db, password, True) as client:
        api = client.reports
        migrated = api()
        assert len(migrated) == len(old_rows)
        for row, prior in zip(migrated, old_rows, strict=True):
            assert {k: row[k] for k in prior} == prior
            assert row["receivedAt"] == prior.get("receivedAt")
            assert row["workVersion"] == prior.get("workVersion", 0)
            assert row["intakeBy"] is None and row["reviewedBy"] is None
        assert api(rid + "/facility-changes") == [
            dict(row, changedBy=None) for row in changes
        ]
        if "workVersion" in old_rows[0]:
            assert (
                api("/" + str(old_rows[0]["id"]) + "/work-history")[0]["note"]
                == "예전 메모"
            )
        api(
            "",
            "POST",
            {"description": "보도블록 파손", "lat": 37.5699, "lon": 126.9778},
        )
        new_rid = "/" + str(api()[0]["id"])
        api(
            new_rid + "/dispatch",
            "PATCH",
            {
                "version": 0,
                "assignee": "현장 1팀",
                "dueOn": "2026-12-17",
                "urgent": True,
                "note": "보도 확인",
            },
        )
        work = api(new_rid + "/work-history")
        assert work[0]["note"] == "보도 확인" and work[0]["changedBy"] == "admin"
        expected = api()
        assert expected[0]["receivedAt"] and expected[0]["intakeBy"] == "admin"
        team = client.call("/api/admin/team")
    backup = root / "backup.zip"
    subprocess.run(
        [sys.executable, BACKUP, "backup", new, db.with_suffix(".mv.db"), backup],
        check=True,
    )
    refused = subprocess.run(
        [sys.executable, BACKUP, "restore", backup, db.with_suffix(".mv.db")],
        capture_output=True,
    )
    assert refused.returncode != 0, "Restore overwrote an existing database"
    corrupt = root / "truncated.zip"
    corrupt.write_bytes(backup.read_bytes()[:256])
    partial = root / "partial.mv.db"
    refused = subprocess.run(
        [sys.executable, BACKUP, "restore", corrupt, partial], capture_output=True
    )
    assert refused.returncode != 0 and not partial.exists(), (
        "Partial database published"
    )
    restored = root / "restored"
    subprocess.run(
        [sys.executable, BACKUP, "restore", backup, restored.with_suffix(".mv.db")],
        check=True,
    )
    with server(new, restored, password) as client:
        assert client.reports() == expected
        assert client.reports(rid + "/facility-changes") == [
            dict(row, changedBy=None) for row in changes
        ]
        assert client.reports(new_rid + "/work-history") == work
        assert client.call("/api/admin/team") == team
    print(
        f"PASS: {old.name} upgrade, login, reports, facility and work history, backup, restore"
    )


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("old", type=Path)
    parser.add_argument("new", type=Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as root:
        rehearsal(args.old.resolve(), args.new.resolve(), Path(root))
