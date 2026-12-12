#!/usr/bin/env bash
# Clear playback progress for the disposable rig profile so the player tests
# always start a title from the beginning. Never point this at a real server.
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$DIR"

RIG_USER="${SILO_USER:-rig}"
docker exec -u silo silo-rig-silo-1 psql -d silo -v ON_ERROR_STOP=1 -q \
  -c "delete from user_watch_progress where user_id = (select id from users where username = '$RIG_USER');"
