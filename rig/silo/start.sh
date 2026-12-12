#!/usr/bin/env bash
# Ensure the disposable local Silo server is running. First run creates the
# admin and the two sample libraries; later runs just start the container.
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$DIR"

RIG_USER="${SILO_USER:-rig}"
RIG_PASS="${SILO_PASS:-rig-silo-2026!}"
RIG_EMAIL="${SILO_EMAIL:-rig@example.test}"

if [[ ! -f .env ]]; then
  secret="$(openssl rand -base64 48)"
  cat > .env <<EOF
MEDIA_ROOT=$DIR/../media
MEDIA_CONTAINER_ROOT=/mnt/media
SILO_DATA_ROOT=$DIR/data
SECRET_KEY=$secret
PORT=8091
JF_PORT=8097
ABS_PORT=13379
PUID=$(id -u)
PGID=$(id -g)
TZ=Etc/UTC
ENABLE_REDIS=false
EOF
  chmod 600 .env
fi

docker compose -f docker-compose.yml --project-directory . --project-name silo-rig up -d

for _ in $(seq 1 90); do
  if curl -fsS --max-time 2 http://127.0.0.1:8091/api/v2/system/setup >/tmp/silo-rig-setup.json 2>/dev/null; then
    break
  fi
  sleep 1
done
if ! curl -fsS --max-time 2 http://127.0.0.1:8091/api/v2/system/setup >/tmp/silo-rig-setup.json; then
  echo "Silo did not start on http://127.0.0.1:8091" >&2
  docker logs --tail 30 silo-rig-silo-1 2>&1 >&2 || true
  exit 1
fi

needs_setup="$(python3 -c 'import json;print(str(json.load(open("/tmp/silo-rig-setup.json"))["needs_setup"]).lower())')"
if [[ "$needs_setup" == "true" ]]; then
  code="$(curl -sS -o admin.json -w '%{http_code}' -X POST http://127.0.0.1:8091/api/v2/auth/setup \
    -H 'Content-Type: application/json' \
    -d "{\"username\":\"$RIG_USER\",\"email\":\"$RIG_EMAIL\",\"password\":\"$RIG_PASS\",\"create_default_profile\":true}")"
  if [[ "$code" != "201" ]]; then
    echo "Silo setup failed (HTTP $code):" >&2
    cat admin.json >&2
    exit 1
  fi
  chmod 600 admin.json
  python3 - <<'PY'
import json
d = json.load(open("admin.json"))
open("access_token", "w").write(d["access_token"])
open("refresh_token", "w").write(d["refresh_token"])
PY
fi

if [[ ! -s access_token ]]; then
  echo "No access token in $DIR/access_token; delete the rig data to start fresh." >&2
  exit 1
fi
token="$(cat access_token)"
libraries="$(curl -sS http://127.0.0.1:8091/api/v2/libraries -H "Authorization: Bearer $token")"
count="$(printf '%s' "$libraries" | python3 -c 'import json,sys; d=json.load(sys.stdin); print(len(d.get("items", [])))')"
if [[ "$count" == "0" ]]; then
  curl -sS -X POST http://127.0.0.1:8091/api/v2/libraries \
    -H "Authorization: Bearer $token" -H 'Content-Type: application/json' \
    -d '{"paths":["/mnt/media/movies"],"type":"movies","name":"Movies"}' >/dev/null
  curl -sS -X POST http://127.0.0.1:8091/api/v2/libraries \
    -H "Authorization: Bearer $token" -H 'Content-Type: application/json' \
    -d '{"paths":["/mnt/media/shows"],"type":"series","name":"Shows"}' >/dev/null
  echo "created sample Movies and Shows libraries"
fi

echo "Silo rig: http://127.0.0.1:8091 ($RIG_USER / $RIG_PASS)"
