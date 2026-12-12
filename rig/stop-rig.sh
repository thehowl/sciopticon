#!/usr/bin/env bash
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
"$DIR/stop-browser.sh" || true
if [[ -f "$DIR/logs/gamepad.pid" ]]; then
  kill "$(cat "$DIR/logs/gamepad.pid")" 2>/dev/null || true
  rm -f "$DIR/logs/gamepad.pid"
fi
if [[ "${1:-}" == "--all" ]]; then
  docker compose -f "$DIR/silo/docker-compose.yml" --project-directory "$DIR/silo" --project-name silo-rig down
  echo "Silo stopped"
fi
echo "rig stopped"
