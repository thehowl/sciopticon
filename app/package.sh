#!/usr/bin/env bash
# Build the Linux package and put the user-facing launcher files in its root.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"
npx electron-packager . silo-deck \
  --platform=linux --arch=x64 --out=dist --overwrite \
  --extra-resource=../extension --ignore="^/dist($|/)"
cp run-silo-deck.sh silo-deck.desktop dist/silo-deck-linux-x64/
chmod +x dist/silo-deck-linux-x64/run-silo-deck.sh
