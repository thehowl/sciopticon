#!/bin/sh
# Keep the bundled multimedia stack out of Java and the host desktop.
set -eu
dir=$(dirname "$(readlink -f "$0")")
# Use host graphics libraries with the installed drivers, falling back to
# Debian's loaders on systems missing an optional backend such as VA-API.
export LD_LIBRARY_PATH="$dir/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}:/usr/lib/x86_64-linux-gnu:/usr/lib64:/usr/lib:$dir/graphics"
exec "$dir/bin/mpv" "$@"
