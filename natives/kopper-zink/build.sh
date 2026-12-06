#!/bin/bash
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
"$HERE/../tools/docker-run.sh" kopper-zink/build-in-container.sh
"$HERE/../tools/check-align.py" "$HERE/../out/kopper-zink"
