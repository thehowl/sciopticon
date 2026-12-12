#!/usr/bin/env bash
# Run a command on a private X display. By default nothing appears on the
# laptop's display: Xvfb serves a 1280x800 screen at :99 and Wayland is unset
# so Chromium uses X11 there.
#
# Set RIG_VISIBLE=1 to use the caller's display instead (debugging only).
set -euo pipefail

if [[ "${RIG_VISIBLE:-0}" == "1" ]]; then
  exec "$@"
fi

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DISPLAY_NUM="${RIG_DISPLAY:-:99}"
LOG_DIR="${RIG_LOG_DIR:-$DIR/logs}"
mkdir -p "$LOG_DIR"

if ! xdpyinfo -display "$DISPLAY_NUM" >/dev/null 2>&1; then
  if ! command -v Xvfb >/dev/null 2>&1; then
    echo "Xvfb is not installed; install it or set RIG_VISIBLE=1." >&2
    exit 1
  fi
  nohup Xvfb "$DISPLAY_NUM" -screen 0 1280x800x24 -nolisten tcp \
    >"$LOG_DIR/xvfb.log" 2>&1 &
  for _ in $(seq 1 50); do
    if xdpyinfo -display "$DISPLAY_NUM" >/dev/null 2>&1; then break; fi
    sleep 0.1
  done
  if ! xdpyinfo -display "$DISPLAY_NUM" >/dev/null 2>&1; then
    echo "Xvfb failed to start on $DISPLAY_NUM; see $LOG_DIR/xvfb.log" >&2
    exit 1
  fi
fi

export DISPLAY="$DISPLAY_NUM"
unset WAYLAND_DISPLAY
export XDG_SESSION_TYPE=x11
exec "$@"
