#!/usr/bin/env sh
set -eu
umask 077
cd "$(dirname "$0")"
if ! command -v java >/dev/null; then
    echo "Java 17 이상을 준비한 뒤 다시 실행하세요." >&2
    exit 1
fi
exec java -jar civic-atlas-2.0.0.war --menu
