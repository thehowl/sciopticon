#!/usr/bin/env bash
# Start a persistent Silo browser on the private Xvfb display (no window on
# the laptop) with the extension and CDP on 127.0.0.1:9222.
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
URL="${SILO_URL:-http://127.0.0.1:8091}"
PROFILE="${RIG_PROFILE:-$DIR/profile}"
PORT="${RIG_CDP_PORT:-9222}"
CHROME="${RIG_CHROME:-$(cd "$DIR" && node -e "import('playwright').then(m=>process.stdout.write(m.chromium.executablePath()))")}"
mkdir -p "$PROFILE" "$DIR/logs"
if [[ -f "$DIR/logs/browser.pid" ]] && kill -0 "$(cat "$DIR/logs/browser.pid")" 2>/dev/null; then
  echo "browser already running (pid $(cat "$DIR/logs/browser.pid"))"
  curl -fsS "http://127.0.0.1:$PORT/json/version" >/dev/null && echo "CDP: http://127.0.0.1:$PORT"
  exit 0
fi
nohup "$DIR/with-display.sh" "$CHROME" \
  --app="$URL" \
  --user-data-dir="$PROFILE" \
  --load-extension="$DIR/../extension" \
  --disable-extensions-except="$DIR/../extension" \
  --remote-debugging-port="$PORT" \
  --no-first-run \
  --no-default-browser-check \
  --ozone-platform=x11 \
  --ozone-platform-hint=x11 \
  >"$DIR/logs/browser.log" 2>&1 &
echo $! >"$DIR/logs/browser.pid"
for _ in $(seq 1 50); do
  if curl -fsS --max-time 1 "http://127.0.0.1:$PORT/json/version" >/dev/null 2>&1; then
    echo "browser started (pid $(cat "$DIR/logs/browser.pid"))"
    echo "CDP: http://127.0.0.1:$PORT"
    echo "login: node $DIR/live-login.mjs"
    exit 0
  fi
  sleep 0.2
done
echo "browser did not expose CDP; see $DIR/logs/browser.log" >&2
exit 1
