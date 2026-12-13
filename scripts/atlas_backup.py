"""Offline H2 backup and restore. Destinations must be new files."""

import argparse
import os
import shutil
import subprocess
import tempfile
from pathlib import Path
from zipfile import ZipFile


def archive(source, destination, war):
    if not source.name.endswith(".mv.db") or not source.is_file():
        raise ValueError("Expected an existing .mv.db database")
    if ";" in str(source):
        raise ValueError("H2 database paths cannot contain a semicolon")
    with tempfile.TemporaryDirectory(dir=destination.parent) as work:
        root = Path(work)
        with ZipFile(war) as bundle:
            (jar,) = [
                n
                for n in bundle.namelist()
                if n.startswith("WEB-INF/lib/h2-") and n.endswith(".jar")
            ]
            with bundle.open(jar) as src, (root / "h2.jar").open("wb") as out:
                shutil.copyfileobj(src, out)
        # Opening via H2 obtains its database lock. IFEXISTS prevents accidental creation.
        url = "jdbc:h2:file:" + str(source)[:-6] + ";IFEXISTS=TRUE"
        subprocess.run(
            [
                "java",
                "-cp",
                str(root / "h2.jar"),
                "org.h2.tools.Shell",
                "-url",
                url,
                "-user",
                "",
                "-password",
                "",
                "-sql",
                "BACKUP TO 'snapshot.zip'",
            ],
            cwd=root,
            check=True,
        )
        snapshot = root / "snapshot.zip"
        with ZipFile(snapshot) as backup:
            validate(backup)
        os.chmod(snapshot, 0o600)
        os.link(snapshot, destination)


def validate(backup):
    (entry,) = backup.infolist()
    if (
        not entry.filename.endswith(".mv.db")
        or entry.file_size == 0
        or backup.testzip()
    ):
        raise ValueError("Invalid single-database backup")
    return entry


def restore(source, destination):
    if not destination.name.endswith(".mv.db"):
        raise ValueError("Restore destination must end in .mv.db")
    with (
        ZipFile(source) as backup,
        tempfile.TemporaryDirectory(dir=destination.parent) as work,
    ):
        entry = validate(backup)
        staged = Path(work) / "restored"
        with backup.open(entry) as src, staged.open("xb") as out:
            shutil.copyfileobj(src, out)
        os.chmod(staged, 0o600)
        os.link(staged, destination)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    save = commands.add_parser("backup")
    save.add_argument("war", type=Path)
    for command in [save, commands.add_parser("restore")]:
        command.add_argument("source", type=Path)
        command.add_argument("destination", type=Path)
    args = parser.parse_args()
    destination = args.destination.absolute()
    if destination.exists():
        parser.error("Destination already exists")
    if args.command == "backup":
        archive(args.source.resolve(), destination, args.war.resolve())
    else:
        restore(args.source, destination)
