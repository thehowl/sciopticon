#!/usr/bin/env bash
# Ensure the virtual gamepad control server is running.
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
mkdir -p "$DIR/logs"
if curl -fsS --max-time 1 http://127.0.0.1:8766/health >/dev/null 2>&1; then
  exit 0
fi
if [[ ! -x "$DIR/.venv/bin/python" ]]; then
  python3 -m venv "$DIR/.venv"
  "$DIR/.venv/bin/pip" install --quiet evdev
fi
nohup "$DIR/.venv/bin/python" "$DIR/gamepad.py" >"$DIR/logs/gamepad.log" 2>&1 &
echo $! >"$DIR/logs/gamepad.pid"
for _ in $(seq 1 50); do
  if curl -fsS --max-time 1 http://127.0.0.1:8766/health >/dev/null 2>&1; then
    exit 0
  fi
  sleep 0.2
done
echo "gamepad server failed to start; see $DIR/logs/gamepad.log" >&2
exit 1
