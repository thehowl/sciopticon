#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version=$(cat VERSION)
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ && ${TAG:?} == "v$version" ]]
api=https://zxq.co/api/v1/repos/howl/sciopticon/releases
auth="Authorization: token ${FORGEJO_TOKEN:?}"
asset="sciopticon-$version-linux-x64.tar.gz"
cd linuxTvApp/build/distributions
sha256sum -c "$asset.sha256"
# Never delete a published release on retries. Publish only after every upload succeeds.
body=$(python3 - "$TAG" <<'PY'
import json, sys
tag = sys.argv[1]
print(json.dumps(dict(tag_name=tag, name=f"Sciopticon {tag}", draft=True,
    body="Native Linux client with bundled Java and mpv. In Desktop Mode, save `install-sciopticon.sh`, mark it executable in Dolphin and double-click it to install and add the Steam shortcut. Existing users can update from the profile menu. See the [installation guide](https://zxq.co/howl/sciopticon#installation).")))
PY
)
id=$(curl -fsS -X POST -H "$auth" -H 'Content-Type: application/json' \
  --data-binary "$body" "$api" | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
for file in "$asset" "$asset.sha256" latest.json ../../../scripts/install-sciopticon.sh; do
  curl -fsS -X POST -H "$auth" -F "attachment=@$file" "$api/$id/assets?name=${file##*/}" >/dev/null
done
curl -fsS -X PATCH -H "$auth" -H 'Content-Type: application/json' \
  -d '{"draft":false,"prerelease":false}' "$api/$id" >/dev/null
