#!/usr/bin/env bash
# Install or reinstall Sciopticon into the managed ~/apps/sciopticon layout.
set -euo pipefail

API_BASE="https://zxq.co/api/v1/repos/howl/sciopticon"
INSTALL_ROOT="${SCIOPTICON_INSTALL_ROOT:-$HOME/apps/sciopticon}"

for tool in curl sha256sum tar sed; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "Missing required command: $tool" >&2
    exit 1
  fi
done

if [ -n "${SCIOPTICON_VERSION:-}" ]; then
  TAG="v${SCIOPTICON_VERSION#v}"
else
  release_json="$(curl -fsSL --retry 3 --max-time 20 "$API_BASE/releases/latest")"
  TAG="$(printf '%s' "$release_json" | sed -n 's/.*"tag_name":"\([^"]*\)".*/\1/p' | head -1)"
  if [ -z "$TAG" ]; then
    echo "Could not determine the latest Sciopticon release" >&2
    exit 1
  fi
fi

RELEASE_BASE="https://zxq.co/howl/sciopticon/releases/download/$TAG"
manifest="$(curl -fsSL --retry 3 --max-time 20 "$RELEASE_BASE/latest.json")"
VERSION="$(printf '%s\n' "$manifest" | sed -n 's/.*"version"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' | head -1)"
ASSET_URL="$(printf '%s\n' "$manifest" | sed -n 's/.*"url"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' | head -1)"
SHA256="$(printf '%s\n' "$manifest" | sed -n 's/.*"sha256"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' | head -1)"

if [ -z "$VERSION" ] || [ -z "$ASSET_URL" ] || [ -z "$SHA256" ]; then
  echo "The latest release manifest is missing version, URL, or SHA-256" >&2
  exit 1
fi
case "$VERSION" in
  *[!0-9A-Za-z._-]*) echo "Invalid version in release manifest: $VERSION" >&2; exit 1 ;;
esac

ASSET="sciopticon-${VERSION}-linux-x64.tar.gz"
tmp="$(mktemp -d)"
cleanup() { rm -rf "$tmp"; }
trap cleanup EXIT

cd "$tmp"
echo "Downloading Sciopticon v${VERSION}..."
curl -fsSL --retry 3 -o "$ASSET" "$ASSET_URL"
printf '%s  %s\n' "$SHA256" "$ASSET" | sha256sum -c -

mkdir -p "$INSTALL_ROOT/versions"
incoming="$(mktemp -d "$INSTALL_ROOT/versions/.incoming-XXXXXX")"
if ! tar -xzf "$ASSET" -C "$incoming"; then
  rm -rf "$incoming"
  exit 1
fi
if [ ! -x "$incoming/sciopticon-linux-x64/sciopticon" ]; then
  echo "Downloaded archive does not look like a Sciopticon package" >&2
  rm -rf "$incoming"
  exit 1
fi

rm -rf "$INSTALL_ROOT/versions/$VERSION"
mv "$incoming/sciopticon-linux-x64" "$INSTALL_ROOT/versions/$VERSION"
rmdir "$incoming"
chmod +x "$INSTALL_ROOT/versions/$VERSION/run-sciopticon.sh"

ln -sfn "versions/$VERSION" "$INSTALL_ROOT/current"
cat > "$INSTALL_ROOT/run-sciopticon.sh" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
exec "$DIR/current/run-sciopticon.sh" "$@"
EOF
chmod +x "$INSTALL_ROOT/run-sciopticon.sh"

if [ "${1:-}" = "--steam" ]; then
  if command -v steamos-add-to-steam >/dev/null 2>&1; then
    steamos-add-to-steam "$INSTALL_ROOT/run-sciopticon.sh"
  else
    echo "steamos-add-to-steam was not found; add $INSTALL_ROOT/run-sciopticon.sh in Steam instead." >&2
    exit 1
  fi
fi

echo
echo "Installed Sciopticon v${VERSION} to $INSTALL_ROOT"
echo "Launch once to sign in and pick your Silo server:"
echo "  $INSTALL_ROOT/run-sciopticon.sh"
echo "Add it to Steam:"
echo "  steamos-add-to-steam $INSTALL_ROOT/run-sciopticon.sh"
echo "Or use Steam -> Games -> Add a Non-Steam Game and select run-sciopticon.sh."
