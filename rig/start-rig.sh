#!/usr/bin/env bash
# Start the whole invisible rig: local Silo, virtual gamepad, browser + CDP.
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$DIR"
mkdir -p logs

"$DIR/silo/start.sh"

if ! curl -fsS --max-time 1 http://127.0.0.1:8766/health >/dev/null 2>&1; then
  if [[ ! -x "$DIR/.venv/bin/python" ]]; then
    python3 -m venv "$DIR/.venv"
    "$DIR/.venv/bin/pip" install --quiet evdev
  fi
  nohup "$DIR/.venv/bin/python" "$DIR/gamepad.py" >"$DIR/logs/gamepad.log" 2>&1 &
  echo $! >"$DIR/logs/gamepad.pid"
  for _ in $(seq 1 30); do
    curl -fsS --max-time 1 http://127.0.0.1:8766/health >/dev/null 2>&1 && break
    sleep 0.2
  done
fi
if ! curl -fsS --max-time 1 http://127.0.0.1:8766/health >/dev/null 2>&1; then
  echo "gamepad server failed to start; see $DIR/logs/gamepad.log" >&2
  exit 1
fi

"$DIR/start-browser.sh"
node "$DIR/live-login.mjs" || true
echo
echo "Rig is running invisibly on Xvfb ${RIG_DISPLAY:-:99}."
echo "  Silo:  http://127.0.0.1:8091  (rig / rig-silo-2026!)"
echo "  CDP:   http://127.0.0.1:9222"
echo "  Pad:   $DIR/pad.sh state"
echo "  Test:  cd $DIR && npm test"
echo "  Stop:  $DIR/stop-rig.sh"
