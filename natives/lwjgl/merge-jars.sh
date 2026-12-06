#!/bin/bash
# Usage: natives/lwjgl/merge-jars.sh <version>   (after lwjgl/build.sh <version> arm64)
# Writes out/lwjgl3-<version>/ the way Amethyst's jre_lwjgl3glfw Gradle project writes components/lwjgl3/<version>/:
# its GLFW/OpenGL/SDL shims compiled against the rebuilt module jars and merged ahead of lwjgl-glfw and lwjgl-opengl,
# the other modules copied as built, and a version file hashing them. Needs a JDK 17+ javac and jar on PATH.
# The shims are compiled from a copy of the submodule's sources with patches/glfw-3.4.1.patch applied.
set -euo pipefail
V=$1
NATIVES=$(cd "$(dirname "$0")/.." && pwd)
IN=$NATIVES/out/lwjgl-$V-jars
SRC=$NATIVES/../third_party/amethyst/jre_lwjgl3glfw/lwjgl-3.4.1/src/main/java
OUT=$NATIVES/out/lwjgl3-$V
JSPECIFY=$NATIVES/.work/jspecify-1.0.0.jar
SEPARATE=(lwjgl.jar jsr305.jar lwjgl-freetype.jar lwjgl-jemalloc.jar lwjgl-nanovg.jar lwjgl-openal.jar
  lwjgl-stb.jar lwjgl-tinyfd.jar lwjgl-shaderc.jar lwjgl-spvc.jar lwjgl-vma.jar lwjgl-vulkan.jar lwjgl-sdl.jar lwjgl-spng.jar)

[[ -f $IN/lwjgl.jar ]] || { echo "missing $IN/lwjgl.jar" >&2; exit 1; }
if [[ ! -f $JSPECIFY ]]; then
  mkdir -p "$(dirname "$JSPECIFY")"
  curl -sfL -o "$JSPECIFY" https://repo1.maven.org/maven2/org/jspecify/jspecify/1.0.0/jspecify-1.0.0.jar
  [[ $(shasum -a 1 "$JSPECIFY" | cut -d' ' -f1) == $(curl -sfL https://repo1.maven.org/maven2/org/jspecify/jspecify/1.0.0/jspecify-1.0.0.jar.sha1) ]]
fi

T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
cp -R "$SRC" "$T/src"
patch -s -p1 -d "$T/src" < "$NATIVES/lwjgl/patches/glfw-3.4.1.patch"
javac --release 8 -nowarn -encoding UTF-8 -d "$T/merged" -cp "$IN/*:$JSPECIFY" $(find "$T/src" -name '*.java')
for jar in "$IN"/*.jar; do
  name=$(basename "$jar")
  [[ " ${SEPARATE[*]} " == *" $name "* ]] && continue
  # New in 3.4.3; its native isn't built for Android and the engine sets org.lwjgl.system.allocator=system.
  [[ $name == lwjgl-mimalloc.jar ]] && continue
  # -n keeps what is already there, so the shims win over the module classes they replace, like Gradle's EXCLUDE.
  (cd "$T/merged" && unzip -qn "$jar" -x 'META-INF/MANIFEST.MF')
done
rm -rf "$OUT"; mkdir -p "$OUT"
jar --create --date=1980-01-01T00:00:02Z --file "$OUT/lwjgl-$V-merged-modules.jar" -C "$T/merged" .
hashed=("$OUT/lwjgl-$V-merged-modules.jar")
for name in "${SEPARATE[@]}"; do
  [[ -f $IN/$name ]] || continue
  cp "$IN/$name" "$OUT/"
  hashed+=("$OUT/$name")
done
cat "${hashed[@]}" | shasum -a 1 | cut -d' ' -f1 | tr -d '\n' > "$OUT/version"
unzip -p "$OUT/lwjgl.jar" META-INF/MANIFEST.MF | grep -E "Specification-Version|Implementation-Version" || true
ls -l "$OUT"
