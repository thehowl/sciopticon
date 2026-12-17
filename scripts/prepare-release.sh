#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version=$(cat VERSION)
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
dist=linuxTvApp/build/distributions
asset="sciopticon-$version-linux-x64.tar.gz"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
tar -xzf "$dist/$asset" -C "$tmp"
app="$tmp/sciopticon-linux-x64"
for f in sciopticon run-sciopticon.sh bin/sciopticon resources/install-sciopticon.sh resources/player/mpv; do
  test -x "$app/$f"
done
for f in linuxTvApp/assets/*.png; do cmp "$f" "$app/assets/${f##*/}"; done
"$app/resources/player/mpv" --version
test -s "$app/lib/runtime/lib/server/libjvm.so"
grep '^JAVA_VERSION=' "$app/lib/runtime/release"
(
  cd "$dist"
  sha256sum "$asset" > "$asset.sha256"
  python3 - "$version" "$asset" <<'PY'
import json, os, sys
version, name = sys.argv[1:]
with open(name + ".sha256") as checksums:
    digest = checksums.read().split()[0]
manifest = {
    "version": version,
    "url": f"https://zxq.co/howl/sciopticon/releases/download/v{version}/{name}",
    "sha256": digest,
    "size": os.stat(name).st_size,
    "notes": f"https://zxq.co/howl/sciopticon/releases/tag/v{version}",
}
with open("latest.json", "w") as out:
    print(json.dumps(manifest, indent=2), file=out)
PY
  cat latest.json
)
