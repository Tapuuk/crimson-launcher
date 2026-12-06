#!/bin/bash
# Usage: natives/lwjgl/patch-glfw.sh <GLFW.java> <patch> <merged-modules.jar> [classpath-extra]
# Rewrites the GLFW classes in a prebuilt lwjgl-*-merged-modules.jar from the submodule's GLFW.java with <patch> applied
# (patches/glfw-*.patch), and rehashes the jar's directory into its `version` file the way merge-jars.sh does.
# The jar is replaced in place. The submodule is not touched. Needs javac, jar, unzip and patch.
set -euo pipefail
SRC=$1 PATCH=$2 JAR=$3 EXTRA=${4:-}
SRC=$(cd "$(dirname "$SRC")" && pwd)/$(basename "$SRC")
PATCH=$(cd "$(dirname "$PATCH")" && pwd)/$(basename "$PATCH")
JAR=$(cd "$(dirname "$JAR")" && pwd)/$(basename "$JAR")
JAVA_BIN=${JAVA_HOME:+$JAVA_HOME/bin/}
[[ -f $SRC && -f $PATCH && -f $JAR ]] || { echo "missing input" >&2; exit 1; }

T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
mkdir -p "$T/src/org/lwjgl/glfw" "$T/classes" "$T/jar"
cp "$SRC" "$T/src/org/lwjgl/glfw/GLFW.java"
patch -s -p1 -d "$T/src" < "$PATCH"
"${JAVA_BIN}javac" --release 8 -g -nowarn -encoding UTF-8 -d "$T/classes" -cp "$JAR:$(dirname "$JAR")/*${EXTRA:+:$EXTRA}" "$T/src/org/lwjgl/glfw/GLFW.java"

(cd "$T/jar" && unzip -q "$JAR")
rm -f "$T"/jar/org/lwjgl/glfw/GLFW.class "$T"/jar/org/lwjgl/glfw/GLFW\$*.class
cp -R "$T/classes/." "$T/jar/"
"${JAVA_BIN}jar" --create --date=1980-01-01T00:00:02Z --file "$T/patched.jar" -C "$T/jar" .
unzip -p "$T/patched.jar" org/lwjgl/glfw/GLFW.class | grep -aq glVersionHigher || { echo "patched GLFW.class lacks glVersionHigher" >&2; exit 1; }
mv "$T/patched.jar" "$JAR"

DIR=$(dirname "$JAR")
if [[ -f $DIR/version ]]; then
  others=$(cd "$DIR" && ls ./*.jar | sed 's#^\./##' | grep -vxF "$(basename "$JAR")" | sort)
  (cd "$DIR" && cat "$(basename "$JAR")" $others) | shasum -a 1 | cut -d' ' -f1 | tr -d '\n' > "$DIR/version"
fi
