#!/bin/sh
set -eu
command -v python3 >/dev/null || { echo "ERROR Install Python 3.9 or newer." >&2; exit 1; }
exec python3 "$(dirname "$0")/scripts/ops.py" install "$@"
