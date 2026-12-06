#!/bin/bash
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
"$HERE/../tools/docker-run.sh" turnip/build-in-container.sh
"$HERE/../tools/check-align.py" "$HERE/../out/turnip"
