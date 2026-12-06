#!/bin/bash
# Extracts each .tar.xz/.aar/.zip/.apk given and runs check-align.py over its contents; plain files/dirs are checked directly.
set -uo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
rc=0
for f in "$@"; do
  case "$f" in
    *.tar.xz|*.txz) d=$(mktemp -d); tar xJf "$f" -C "$d" ;;
    *.aar|*.zip|*.apk|*.jar) d=$(mktemp -d); unzip -q "$f" -d "$d" ;;
    *) python3 -I "$HERE/check-align.py" "$f" || rc=1; continue ;;
  esac
  echo "== $f"
  python3 -I "$HERE/check-align.py" "$d" | sed "s|$d/||" || rc=1
  [[ ${PIPESTATUS[0]} == 0 ]] || rc=1
  rm -rf "$d"
done
exit $rc
