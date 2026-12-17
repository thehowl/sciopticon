#!/usr/bin/env bash
# Install or update Sciopticon without modifying SteamOS or shortcuts.vdf.
set -euo pipefail

API_BASE="https://zxq.co/api/v1/repos/howl/sciopticon"
INSTALL_ROOT="${SCIOPTICON_INSTALL_ROOT:-$HOME/apps/sciopticon}"
DESKTOP_DIR="${XDG_DATA_HOME:-$HOME/.local/share}/applications"
MODE="${1:-}"
case "$MODE" in
  ""|--steam|--no-steam) version="${SCIOPTICON_VERSION:-}" ;;
  --check) version="" ;;
  --update) version="${2:?Missing release version}" ;;
  *) echo "Usage: $0 [--steam|--no-steam]" >&2; exit 2 ;;
esac
# Dolphin launches scripts without a terminal. Keep updater calls silent.
notify() {
  [[ -z "$MODE" && ! -t 1 && -n "${DISPLAY:-}${WAYLAND_DISPLAY:-}" ]] || return 0
  if command -v notify-send >/dev/null; then
    notify-send "Sciopticon" "$1" || true
  elif command -v kdialog >/dev/null; then
    kdialog --title Sciopticon --passivepopup "$1" 6 || true
  fi
}

incoming=""
finish() {
  local status=$?
  if [[ -n "$incoming" ]]; then rm -rf "$incoming"; fi
  if (( status != 0 )); then
    notify "Installation failed. Run the installer in Konsole to see the error."
  fi
}
trap finish EXIT
notify "Installing Sciopticon…"

for tool in curl sha256sum tar python3 flock; do
  command -v "$tool" >/dev/null || { echo "Missing required command: $tool" >&2; exit 1; }
done

download() {
  curl --proto '=https' -fsSL --retry 2 --connect-timeout 10 "$@"
}
if [[ -z "$version" ]]; then
  version=$(download --max-time 15 "$API_BASE/releases/latest" |
    python3 -c 'import json,sys; print(json.load(sys.stdin)["tag_name"])')
fi
VERSION="${version#v}"
[[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "Invalid release version" >&2; exit 1; }
if [[ "$MODE" == --check ]]; then
  echo "$VERSION"
  exit 0
fi
ASSET="sciopticon-${VERSION}-linux-x64.tar.gz"
RELEASE_BASE="https://zxq.co/howl/sciopticon/releases/download/v$VERSION"
URL="$RELEASE_BASE/$ASSET"
mkdir -p "$INSTALL_ROOT/versions"
exec 9>"$INSTALL_ROOT/.install.lock"
flock -n 9 || { echo "Another Sciopticon installation is running" >&2; exit 1; }
incoming=$(mktemp -d "$INSTALL_ROOT/versions/.incoming-XXXXXX")
target="$INSTALL_ROOT/versions/$VERSION"
if [[ ! -x "$target/sciopticon" || ! -x "$target/run-sciopticon.sh" ]]; then
  [[ ! -e "$target" ]] || { echo "Incomplete installation at $target" >&2; exit 1; }
  echo "Downloading Sciopticon v${VERSION}..."
  download --max-time 20 "$RELEASE_BASE/latest.json" -o "$incoming/latest.json"
  digest=$(python3 - "$incoming/latest.json" "$VERSION" "$URL" <<'PY'
import json, re, sys
with open(sys.argv[1]) as f:
    data = json.load(f)
if (data["version"] != sys.argv[2] or data["url"] != sys.argv[3]
        or not re.fullmatch("[0-9a-f]{64}", data["sha256"])):
    sys.exit("Invalid Sciopticon manifest")
print(data["sha256"])
PY
  )
  download --max-time 900 "$URL" -o "$incoming/$ASSET"
  (cd "$incoming" && printf '%s  %s\n' "$digest" "$ASSET" | sha256sum -c -)
  tar --no-same-owner -xzf "$incoming/$ASSET" -C "$incoming"
  package="$incoming/sciopticon-linux-x64"
  [[ -x "$package/sciopticon" && -x "$package/run-sciopticon.sh" && -f "$package/assets/icon.png" ]]
  mv -T "$package" "$target"
fi
if [[ "$MODE" == --update ]]; then
  [[ -x "$target/resources/player/mpv" && -x "$target/bin/sciopticon" ]]
fi

# Stage on the same filesystem so a failed download never breaks the active version.
ln -s "versions/$VERSION" "$incoming/current"
mv -Tf "$incoming/current" "$INSTALL_ROOT/current"
if [[ "$MODE" == --update ]]; then exit 0; fi
cat > "$incoming/launcher" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
exec "$DIR/current/run-sciopticon.sh" "$@"
EOF
chmod +x "$incoming/launcher"
mv -Tf "$incoming/launcher" "$INSTALL_ROOT/run-sciopticon.sh"
mkdir -p "$DESKTOP_DIR"
cat > "$INSTALL_ROOT/sciopticon.desktop" <<EOF
[Desktop Entry]
Type=Application
Version=1.0
Name=Sciopticon for Silo
Comment=Controller-first media client for Silo servers
Exec="$INSTALL_ROOT/run-sciopticon.sh"
Icon=$INSTALL_ROOT/current/assets/icon.png
Terminal=false
Categories=AudioVideo;Video;Player;
StartupNotify=true
StartupWMClass=sciopticon
EOF
cp "$INSTALL_ROOT/sciopticon.desktop" "$DESKTOP_DIR/sciopticon.desktop"

# Copy Sciopticon's blue artwork into Steam's grid folder for every matching
# non-Steam shortcut. Never write shortcuts.vdf.
install_steam_artwork() {
  python3 - "$HOME" "$INSTALL_ROOT/current/assets" <<'PY'
import glob
import os
import shutil
import struct
import sys

home, assets = sys.argv[1:]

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
    pos = 0
    if data[pos] != 0:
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
    os.path.join(home, ".var/app/com.valvesoftware.Steam/.local/share/Steam/userdata/*/config/shortcuts.vdf"),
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
unreadable = False
for path in files:
    try:
        data = open(path, "rb").read()
        root = parse_shortcuts(data)
    except (OSError, ValueError, IndexError, struct.error):
        unreadable = True
        continue
    found = []
    collect(root, found)
    for appid, name, exe in found:
        matches.append((path, appid & 0xFFFFFFFF, name, exe))

if not matches:
    sys.exit(2 if unreadable else 3)

artwork = [
    ("hero.png", "_hero.png"),
    ("logo.png", "_logo.png"),
    ("capsule.png", ".png"),
    ("capsule.png", "_header.png"),
    ("portrait.png", "p.png"),
    ("icon.png", "_icon.png"),
]
for path, appid, name, _ in matches:
    grid_dir = os.path.join(os.path.dirname(path), "grid")
    os.makedirs(grid_dir, exist_ok=True)
    for source, suffix in artwork:
        source_path = os.path.join(assets, source)
        if os.path.exists(source_path):
            shutil.copyfile(source_path, os.path.join(grid_dir, "%d%s" % (appid, suffix)))
    print("Installed Steam artwork for %s (%d)" % (name or "Sciopticon", appid))
PY
}

# Check saved shortcuts first, including those created by the Electron installer.
# Only status 3 means we know the shortcut is missing.
message="Sciopticon v$VERSION installed. Launch it from the applications menu."
if [[ "$MODE" != --no-steam ]]; then
  if install_steam_artwork; then
    message="Sciopticon v$VERSION installed. Steam artwork refreshed."
  elif [[ $? != 3 ]]; then
    message="Sciopticon installed. Could not read or update Steam shortcuts. Close Steam and run the installer again."
  elif command -v steamos-add-to-steam >/dev/null; then
    steamos-add-to-steam "$DESKTOP_DIR/sciopticon.desktop"
    message="Sciopticon installed. Exit Steam and run the installer again if the artwork is missing."
    for _ in {1..15}; do
      if install_steam_artwork; then
        message="Sciopticon v$VERSION installed. Find it in Steam under Library → Non-Steam."
        break
      fi
      sleep 1
    done
  else
    echo "To add Sciopticon to Steam, select $DESKTOP_DIR/sciopticon.desktop in Add a Non-Steam Game."
    if [[ "$MODE" == --steam ]]; then
      echo "steamos-add-to-steam was not found." >&2
      exit 1
    fi
  fi
fi
echo "$message"
notify "$message"
echo
echo "Installed Sciopticon v${VERSION} to $INSTALL_ROOT"
echo "Desktop entry: $DESKTOP_DIR/sciopticon.desktop"
echo "Launch once to sign in and pick your Silo server:"
echo "  $INSTALL_ROOT/run-sciopticon.sh"
