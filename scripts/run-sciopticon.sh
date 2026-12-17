#!/usr/bin/env bash
# Gamescope ties the game session to the first window. Relaunch only on desktop.
set -euo pipefail
dir=$(dirname "$(readlink -f "$0")")
root=$(dirname "$(dirname "$dir")")
if [[ "$dir" == "$root"/versions/* && -L "$root/current" && "$root/current" -ef "$dir" ]]; then
  desktop=${XDG_CURRENT_DESKTOP:-}
  if [[ -n "${GAMESCOPE_WAYLAND_DISPLAY:-}" || ":${desktop,,}:" == *:gamescope:* ]]; then
    # The 0.3.0/0.3.1 launcher execs the new script with the root exported
    # after updating. End that handoff before creating another game window.
    if [[ "${SCIOPTICON_INSTALL_ROOT:-}" == "$root" ]]; then exit 0; fi
    export SCIOPTICON_INSTALL_ROOT="$root" SCIOPTICON_EXIT_AFTER_UPDATE=1
    exec "$dir/sciopticon" "$@"
  fi
  export SCIOPTICON_INSTALL_ROOT="$root"
  "$dir/sciopticon" "$@"
  if [[ ! "$root/current" -ef "$dir" ]]; then
    exec "$root/current/run-sciopticon.sh" "$@"
  fi
else
  unset SCIOPTICON_INSTALL_ROOT
  exec "$dir/sciopticon" "$@"
fi
