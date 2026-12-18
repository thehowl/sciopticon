#!/usr/bin/env bash
# Ensure the virtual Xbox gamepad control API is running on 127.0.0.1:8766.
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PAD_URL="${PAD_URL:-http://127.0.0.1:8766}"
LOG_DIR="${RIG_LOG_DIR:-$DIR/logs}"
mkdir -p "$LOG_DIR"

if curl -fsS --max-time 1 "$PAD_URL/health" >/dev/null 2>&1; then
  exit 0
fi

VENV="${SCIOPTICON_RIG_VENV:-$DIR/.venv}"
if [[ ! -x "$VENV/bin/python" ]]; then
  python3 -m venv "$VENV"
  "$VENV/bin/pip" install --quiet evdev
fi
if ! "$VENV/bin/python" -c 'import evdev' >/dev/null 2>&1; then
  "$VENV/bin/pip" install --quiet evdev
fi
nohup "$VENV/bin/python" "$DIR/gamepad.py" >"$LOG_DIR/gamepad.log" 2>&1 &
echo $! >"$LOG_DIR/gamepad.pid"
for _ in $(seq 1 40); do
  curl -fsS --max-time 1 "$PAD_URL/health" >/dev/null 2>&1 && exit 0
  sleep 0.15
done
echo "virtual gamepad failed to start; see $LOG_DIR/gamepad.log" >&2
exit 1