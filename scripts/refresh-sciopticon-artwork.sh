#!/usr/bin/env bash
# Copy Sciopticon's Steam artwork onto every Sciopticon non-Steam shortcut.
set -euo pipefail

INSTALL_ROOT="${SCIOPTICON_INSTALL_ROOT:-$HOME/apps/sciopticon}"
ASSETS="$INSTALL_ROOT/current/assets"

if [ ! -d "$ASSETS" ]; then
  echo "Sciopticon assets not found at $ASSETS; run install-sciopticon.sh first." >&2
  exit 1
fi
for asset in hero.png logo.png capsule.png portrait.png icon.png; do
  if [ ! -f "$ASSETS/$asset" ]; then
    echo "Missing artwork asset: $ASSETS/$asset" >&2
    exit 1
  fi
done

python3 - "$HOME" "$ASSETS" <<'PY'
import glob
import os
import shutil
import struct
import sys

home, assets = sys.argv[1], sys.argv[2]

def read_cstr(data, pos):
    end = data.index(b"\0", pos)
    return data[pos:end].decode("utf-8", "replace"), end + 1

def parse_map(data, pos):
    result = {}
    while pos < len(data):
        kind = data[pos]
        pos += 1
        if kind == 8:
            return result, pos
        key, pos = read_cstr(data, pos)
        if kind == 0:
            value, pos = parse_map(data, pos)
        elif kind == 1:
            value, pos = read_cstr(data, pos)
        elif kind == 2:
            value = struct.unpack_from("<i", data, pos)[0]
            pos += 4
        elif kind == 3:
            value = struct.unpack_from("<f", data, pos)[0]
            pos += 4
        elif kind == 7:
            value = struct.unpack_from("<Q", data, pos)[0]
            pos += 8
        else:
            raise ValueError("unknown VDF type %d" % kind)
        result[key] = value
    raise ValueError("truncated VDF")

def parse_shortcuts(data):
    if data[0] != 0:
        raise ValueError("missing shortcuts map")
    key, pos = read_cstr(data, 1)
    if key != "shortcuts":
        raise ValueError("missing shortcuts key")
    root, _ = parse_map(data, pos)
    return root

def collect(value, found):
    if isinstance(value, dict):
        if isinstance(value.get("appid"), int):
            name = str(value.get("appname", value.get("AppName", "")))
            exe = str(value.get("exe", value.get("Exe", "")))
            if "sciopticon" in name.lower() or "sciopticon" in exe.lower():
                found.append((value["appid"], name, exe))
        for child in value.values():
            collect(child, found)
    elif isinstance(value, list):
        for child in value:
            collect(child, found)

patterns = [
    os.path.join(home, ".local/share/Steam/userdata/*/config/shortcuts.vdf"),
    os.path.join(home, ".steam/steam/userdata/*/config/shortcuts.vdf"),
    os.path.join(home, ".steam/root/userdata/*/config/shortcuts.vdf"),
]
files = []
seen = set()
for pattern in patterns:
    for path in glob.glob(pattern):
        real = os.path.realpath(path)
        if real not in seen:
            seen.add(real)
            files.append(real)

matches = []
for path in files:
    try:
        root = parse_shortcuts(open(path, "rb").read())
    except Exception:
        continue
    found = []
    collect(root, found)
    matches.extend((path, appid & 0xFFFFFFFF, name, exe) for appid, name, exe in found)

if not matches:
    print("No Sciopticon shortcuts found in Steam's shortcuts.vdf.", file=sys.stderr)
    print("Add ~/.local/share/applications/sciopticon.desktop in Steam first.", file=sys.stderr)
    sys.exit(1)

artwork = [
    ("hero.png", "_hero.png"),
    ("logo.png", "_logo.png"),
    ("capsule.png", ".png"),
    ("capsule.png", "_header.png"),
    ("portrait.png", "p.png"),
    ("icon.png", "_icon.png"),
]
for path, appid, name, exe in matches:
    grid_dir = os.path.join(os.path.dirname(path), "grid")
    os.makedirs(grid_dir, exist_ok=True)
    for source, suffix in artwork:
        shutil.copyfile(os.path.join(assets, source), os.path.join(grid_dir, "%d%s" % (appid, suffix)))
    print("Installed Steam artwork for %s (%d) -> %s" % (name or "Sciopticon", appid, grid_dir))
PY
