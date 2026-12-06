#!/bin/bash
# Usage: natives/lwjgl/merge-jars-3.3.3.sh
# Writes out/lwjgl3-3.3.3/lwjgl-3.3.3-merged-modules.jar: Amethyst's jar with its GLCapabilities shim rebuilt by
# caps-3.3.3.py to match our upstream-built 3.3.3 natives. Needs a JDK 17+ javac and jar on PATH.
set -euo pipefail
NATIVES=$(cd "$(dirname "$0")/.." && pwd)
AMETHYST=$NATIVES/../third_party/amethyst
IN=$AMETHYST/app_pojavlauncher/src/main/assets/components/lwjgl3/3.3.3
SHIM=$AMETHYST/jre_lwjgl3glfw/lwjgl-3.3.3/src/main/java/org/lwjgl/opengl/GLCapabilities.java
OUT=$NATIVES/out/lwjgl3-3.3.3

T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
mkdir -p "$T/src/org/lwjgl/opengl" "$T/classes"
python3 "$NATIVES/lwjgl/caps-3.3.3.py" "$SHIM" "$T/src/org/lwjgl/opengl/GLCapabilities.java"
javac --release 8 -nowarn -encoding UTF-8 -d "$T/classes" -cp "$IN/lwjgl-3.3.3-merged-modules.jar:$IN/lwjgl.jar:$IN/jsr305.jar" \
  "$T/src/org/lwjgl/opengl/GLCapabilities.java"
rm -rf "$OUT"; mkdir -p "$OUT"
python3 - "$IN/lwjgl-3.3.3-merged-modules.jar" "$T/classes/org/lwjgl/opengl/GLCapabilities.class" "$OUT/lwjgl-3.3.3-merged-modules.jar" <<'PY'
import sys, zipfile
src, cls, dst = sys.argv[1:]
with zipfile.ZipFile(src) as i, zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED) as o:
    for e in i.infolist():
        data = open(cls, "rb").read() if e.filename == "org/lwjgl/opengl/GLCapabilities.class" else i.read(e)
        o.writestr(e, data)
PY
ls -l "$OUT"
