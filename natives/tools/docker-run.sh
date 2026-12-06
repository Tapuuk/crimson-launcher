#!/bin/bash
# Builds the shared natives image and runs a script from natives/ inside it.
# Usage: natives/tools/docker-run.sh <script relative to natives/> [args...]
# JOBS (default 4) caps parallelism: nproc inside the container reports it.
# Docker uses the current context, or DOCKER_CONTEXT; it must run linux/amd64 (colima --vz-rosetta works on Apple silicon).
set -euo pipefail
NATIVES=$(cd "$(dirname "$0")/.." && pwd)
mkdir -p "$NATIVES/out"
docker build -q --platform linux/amd64 -t pl-natives-build "$NATIVES/docker" >/dev/null
docker volume create pl-natives-work >/dev/null
docker run --rm --platform linux/amd64 --cpus "${JOBS:-4}" -e JOBS="${JOBS:-4}" -e PL_RESUME="${PL_RESUME:-0}" \
  -v "$NATIVES/tools/nproc-cap":/usr/local/bin/nproc:ro \
  -v pl-natives-work:/work -v "$NATIVES/out":/out -v "$NATIVES":/opt/pl:ro \
  pl-natives-build nice -n 10 bash "/opt/pl/$1" "${@:2}"
