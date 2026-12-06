#!/bin/bash
# Builds a 16 KB aligned Android JRE in Docker. Usage: natives/openjdk/build.sh <17|21|25> [aarch64|aarch32]
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
"$HERE/../tools/docker-run.sh" openjdk/build-in-container.sh "$@"
"$HERE/../tools/check-archive.sh" "$HERE/../out/jre$1-android-$([[ ${2:-aarch64} == aarch64 ]] && echo arm64 || echo arm).tar.xz"
