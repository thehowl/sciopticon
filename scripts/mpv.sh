#!/bin/sh
# Keep the bundled multimedia stack out of Java and the host desktop.
set -eu
dir=$(dirname "$(readlink -f "$0")")
export LD_LIBRARY_PATH="$dir/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
exec "$dir/bin/mpv" "$@"
