#!/usr/bin/env bash
# Launch the packaged Electron app on a Linux desktop / SteamOS desktop mode.
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
exec "$DIR/sciopticon" --no-sandbox --ozone-platform=x11 "$@"
