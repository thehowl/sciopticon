#!/usr/bin/env bash
# Run the controller suite on a real Gamescope/Xwayland display without
# attaching to the desktop, launching Steam or driving a physical output.
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
command -v gamescope >/dev/null
command -v gamescopectl >/dev/null
unset DISPLAY WAYLAND_DISPLAY WAYLAND_SOCKET DBUS_SESSION_BUS_ADDRESS
runtime="$(mktemp -d)"
trap 'rm -rf "$runtime"' EXIT
export XDG_RUNTIME_DIR="$runtime" XDG_CONFIG_HOME="$runtime" XDG_CACHE_HOME="$runtime"
export XDG_SESSION_TYPE=x11 SCIOPTICON_VIDEO_BACKEND="${SCIOPTICON_VIDEO_BACKEND:-mpv}"
options=()
suite=test_linux_tv.py
case "${1:-}" in
  "") ;;
  --overlay) options+=(--steam); suite=test_gamescope_overlay.py ;;
  --profile-return) options+=(--steam); suite=test_profile_return.py ;;
  --hdr) suite=test_hdr_playback.py ;;
  *) echo "usage: $0 [--overlay|--profile-return|--hdr]" >&2; exit 2 ;;
esac
gamescope "${options[@]}" --backend headless -W 1280 -H 800 -w 1280 -h 800 -r 60 -- \
  bash -ec 'export RIG_DISPLAY="${DISPLAY:?}" RIG_GAMESCOPE=1
            python3 -u "$1"
            touch "$XDG_RUNTIME_DIR/passed"' bash "$DIR/$suite"
# Gamescope can return success when its primary child failed.
test -f "$runtime/passed"
