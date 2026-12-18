#!/usr/bin/env bash
# Stop the rigged Linux TV app.
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
LOG_DIR="${RIG_LOG_DIR:-$DIR/logs}"
PID_FILE="$LOG_DIR/app.pid"
if [[ -f "$PID_FILE" ]]; then
  pid="$(cat "$PID_FILE")"
  is_app() {
    [[ "$pid" =~ ^[0-9]+$ && -r "/proc/$pid/cmdline" ]] || return 1
    if [[ -n "${SCIOPTICON_RIG_BINARY:-}" && "/proc/$pid/exe" -ef "$SCIOPTICON_RIG_BINARY" ]]; then return 0; fi
    grep -Fzxq -- "$LOG_DIR/sciopticon.jar" "/proc/$pid/cmdline"
  }
  if is_app; then
    kill "$pid" 2>/dev/null || true
    for _ in $(seq 1 30); do
      is_app || break
      sleep 0.1
    done
    if is_app; then kill -9 "$pid" 2>/dev/null || true; fi
  fi
  rm -f "$PID_FILE" "$LOG_DIR/sciopticon.jar"
fi
echo "app stopped"
