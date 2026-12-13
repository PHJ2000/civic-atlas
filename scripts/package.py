"""Package the tested WAR, user instructions and notices. Exclude all mutable data."""

import argparse
import json
from hashlib import sha256
from io import BytesIO
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parents[1]
STATIC = ROOT / "src/main/resources/static"
NAME = "civic-atlas-2.0.0.war"


def entries():
    items = {NAME: (ROOT / "target" / NAME).read_bytes()}
    with ZipFile(BytesIO(items[NAME])) as war:
        libraries = {}
        for name in sorted(war.namelist()):
            if name.startswith("WEB-INF/lib/") and name.endswith(".jar"):
                data = war.read(name)
                with ZipFile(BytesIO(data)) as jar:
                    libraries[name] = {
                        "sha256": sha256(data).hexdigest(),
                        "notices": [
                            path
                            for path in jar.namelist()
                            if "license" in path.lower() or "notice" in path.lower()
                        ],
                    }
            if name.endswith((".mv.db", ".trace.db", ".env", ".civic", ".setup")):
                raise ValueError("Mutable data in WAR")
        if not libraries:
            raise ValueError("Missing runtime dependencies")
        for path in (
            "index.html",
            "login.html",
            "desk.js",
            "handover.js",
            "login.js",
            "desk.css",
            "queue.js",
            "streets/seoul.json",
            "streets/seoul.svg",
        ):
            if (
                war.read("WEB-INF/classes/static/" + path)
                != (STATIC / path).read_bytes()
            ):
                raise ValueError("Stale WAR. Run mvn clean verify.")
    items["notices/jars.json"] = (json.dumps(libraries, indent=2) + "\n").encode()
    for notice in sorted((STATIC / "notices").glob("*.txt")):
        items["notices/" + notice.name] = notice.read_bytes()
    for item in ("streets/README.txt", "streets/seoul.json", "fonts/OFL.txt"):
        items["notices/" + item] = (STATIC / item).read_bytes()
    for item in ("start.cmd", "start.sh", "START.txt"):
        source = (ROOT / "distribution" / item).read_text(encoding="utf8")
        items[item] = (
            source.replace("\n", "\r\n") if item.endswith(".cmd") else source
        ).encode()
    for doc in (
        "README.md",
        "docs/workspace.png",
        "docs/shift.png",
        "scripts/streets.py",
        "pom.xml",
    ):
        items[doc] = (ROOT / doc).read_bytes()
    items["SHA256SUMS.txt"] = "".join(
        f"{sha256(data).hexdigest()}  {name}\n" for name, data in sorted(items.items())
    ).encode()
    return items


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="new ZIP file")
    args = parser.parse_args()
    files = entries()
    with ZipFile(args.output, "x") as out:
        for name, item in sorted(files.items()):
            info = ZipInfo("CivicAtlas/" + name, (2026, 12, 13, 0, 0, 0))
            info.create_system = 3
            info.external_attr = (0o100755 if name == "start.sh" else 0o100644) << 16
            out.writestr(info, item, compress_type=ZIP_DEFLATED, compresslevel=7)
    print(sha256(args.output.read_bytes()).hexdigest(), args.output)
