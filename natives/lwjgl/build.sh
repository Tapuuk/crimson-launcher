#!/bin/bash
# Usage: natives/lwjgl/build.sh <3.3.3|3.4.1|3.4.3> [arm64|arm32]
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
"$HERE/../tools/docker-run.sh" lwjgl/build-in-container.sh "$@"
"$HERE/../tools/check-align.py" "$HERE/../out/lwjgl-$1-natives"
