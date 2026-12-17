#!/usr/bin/env bash
# Keep the Steam-launched process alive across a managed update.
set -euo pipefail
dir=$(dirname "$(readlink -f "$0")")
root=$(dirname "$(dirname "$dir")")
if [[ "$dir" == "$root"/versions/* && -L "$root/current" && "$root/current" -ef "$dir" ]]; then
  export SCIOPTICON_INSTALL_ROOT="$root"
  "$dir/sciopticon" "$@"
  if [[ ! "$root/current" -ef "$dir" ]]; then
    exec "$root/current/run-sciopticon.sh" "$@"
  fi
else
  unset SCIOPTICON_INSTALL_ROOT
  exec "$dir/sciopticon" "$@"
fi
