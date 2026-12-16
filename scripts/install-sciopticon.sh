#!/usr/bin/env bash
# Install or reinstall Sciopticon into the managed ~/apps/sciopticon layout.
set -euo pipefail

VERSION="${SCIOPTICON_VERSION:-0.2.1}"
ASSET="sciopticon-${VERSION}-linux-x64.tar.gz"
RELEASE_BASE="https://zxq.co/howl/sciopticon/releases/download/v${VERSION}"
INSTALL_ROOT="${SCIOPTICON_INSTALL_ROOT:-$HOME/apps/sciopticon}"

for tool in curl sha256sum tar; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "Missing required command: $tool" >&2
    exit 1
  fi
done

tmp="$(mktemp -d)"
cleanup() { rm -rf "$tmp"; }
trap cleanup EXIT

cd "$tmp"
echo "Downloading Sciopticon v${VERSION}..."
curl -fsSL --retry 3 -o "$ASSET" "$RELEASE_BASE/$ASSET"
curl -fsSL --retry 3 -o "$ASSET.sha256" "$RELEASE_BASE/$ASSET.sha256"
sha256sum -c "$ASSET.sha256"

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
