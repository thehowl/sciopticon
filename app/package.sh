#!/usr/bin/env bash
# Build the Linux package and put the user-facing launcher files in its root.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"
npx electron-packager . sciopticon \
  --platform=linux --arch=x64 --out=dist --overwrite \
  --extra-resource=../extension --ignore="^/dist($|/)"
cp run-sciopticon.sh sciopticon.desktop dist/sciopticon-linux-x64/
cp -r assets dist/sciopticon-linux-x64/assets
chmod +x dist/sciopticon-linux-x64/run-sciopticon.sh
