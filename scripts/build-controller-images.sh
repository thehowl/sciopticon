#!/usr/bin/env bash
# Package the same SDL runtime for input and for ControllerImage. The LWJGL
# Linux build loads optional desktop/audio drivers dynamically on SteamOS.
set -euo pipefail
out=$1
cache=$2
mkdir -p "$out" "$cache"
cd "$cache"
fetch() {
  local name=$1 hash=$2 url=$3
  if ! echo "$hash  $name" | sha256sum --status -c; then
    if [[ ${OFFLINE:-false} == true ]]; then
      echo "Missing verified $name. Run the initial build without --offline." >&2
      exit 1
    fi
    curl -fsSL --retry 3 "$url" -o "$name.part"
    echo "$hash  $name.part" | sha256sum -c
    mv "$name.part" "$name"
  fi
}

images=0460d85ff3241f193df59617c51d5c90eba31679
sdl=147a8ee32dbf9ac02f3794964490687b6bbda1bc
fetch "$images.tar.gz" 20fb3ebf37d8c9d2e8a7637c549160419e69620e6523e1442a65243b321ddbf3 \
  "https://codeload.github.com/icculus/ControllerImage/tar.gz/$images"
fetch "$sdl.tar.gz" 29d9362282d347b8ae25c7f572a535e72de0749e60528abb1523daaf43d072fd \
  "https://codeload.github.com/libsdl-org/SDL/tar.gz/$sdl"
fetch sdl-3.4.3.jar e1880683a4af33299e9a1b8d7ec1799bed8fb709064ea08dcc2a15cd1101c0b3 \
  https://repo.maven.apache.org/maven2/org/lwjgl/lwjgl-sdl/3.4.3/lwjgl-sdl-3.4.3-natives-linux.jar

tmp=$(mktemp -d "$cache/build.XXXXXXXX")
trap 'rm -rf "$tmp"' EXIT
tar -xzf "$images.tar.gz" -C "$tmp" --strip-components=1
tar -xzf "$sdl.tar.gz" -C "$tmp" "SDL-$sdl/include" "SDL-$sdl/LICENSE.txt"
cd "$tmp"
lib="$out/linux-x86-64"
mkdir -p "$lib" "$out/controllers"
unzip -p ../sdl-3.4.3.jar linux/x64/org/lwjgl/sdl/libSDL3.so > "$lib/libscio-sdl3.so"
cc -O2 -shared -fPIC -I"SDL-$sdl/include" src/controllerimage.c "$lib/libscio-sdl3.so" -lm -o "$lib/libscio-controllerimage.so"
cc -O2 src/make-controllerimage-data.c -o generator
# ControllerImage's device GUID includes a driver and CRC. Also index the
# built-in pad by VID/PID for SDL's Steam virtual gamepad metadata.
echo 00000000de2800000512000000000000 >> art/kenney/gamepad/steamdeck/guids
./generator art
cp controllerimage-{standard,kenney}.bin LICENSE.txt DATA-LICENSE.txt "$out/controllers/"
cp "SDL-$sdl/LICENSE.txt" "$out/controllers/SDL-LICENSE.txt"
cp art/standard/credits.txt "$out/controllers/standard-credits.txt"
cp art/kenney/credits.txt "$out/controllers/kenney-credits.txt"
