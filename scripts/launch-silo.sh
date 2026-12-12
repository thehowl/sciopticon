#!/usr/bin/env bash
# Launch the Silo web app in a Chrome/Chromium app window with the
# Silo TV navigation extension loaded.
#
# Default mode uses your normal browser profile, where the extension has been
# loaded once from chrome://extensions. Google Chrome 137+ ignores
# --load-extension, so the dedicated mode is mainly for Chromium builds.
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
EXT="$DIR/extension"

if [[ -f "$DIR/config.env" ]]; then
  # shellcheck disable=SC1091
  source "$DIR/config.env"
fi

if [[ -z "${SILO_URL:-}" ]]; then
  echo "Set SILO_URL in $DIR/config.env (copy config.env.example first)." >&2
  exit 1
fi
if [[ ! "$SILO_URL" =~ ^https?:// ]]; then
  echo "SILO_URL must start with http:// or https://" >&2
  exit 1
fi
if [[ ! -f "$EXT/manifest.json" ]]; then
  echo "Extension not found at $EXT" >&2
  exit 1
fi

PROFILE_MODE="${SILO_PROFILE_MODE:-default}"
PROFILE="${SILO_PROFILE:-$HOME/.config/silo-deck/chromium}"

FLAGS=(
  --app="$SILO_URL"
  --start-fullscreen
  --no-first-run
  --no-default-browser-check
  --disable-session-crashed-bubble
  --hide-crash-restore-bubble
)

if [[ "$PROFILE_MODE" == "dedicated" ]]; then
  mkdir -p "$PROFILE"
  FLAGS+=(
    --user-data-dir="$PROFILE"
    # Keep the dedicated profile from stalling on a desktop keyring prompt.
    --password-store=basic
    --disable-extensions-except="$EXT"
    --load-extension="$EXT"
  )
fi

if [[ -n "${SILO_CHROME_FLAGS:-}" ]]; then
  read -r -a extra_flags <<<"$SILO_CHROME_FLAGS"
  FLAGS+=("${extra_flags[@]}")
fi

BROWSER="${SILO_BROWSER:-}"
if [[ -z "$BROWSER" ]]; then
  for candidate in google-chrome-stable google-chrome chromium chromium-browser; do
    if command -v "$candidate" >/dev/null 2>&1; then
      BROWSER="$(command -v "$candidate")"
      break
    fi
  done
fi

if [[ -z "$BROWSER" ]] && command -v flatpak >/dev/null 2>&1; then
  if flatpak info com.google.Chrome >/dev/null 2>&1; then
    exec flatpak run com.google.Chrome "${FLAGS[@]}"
  fi
  if flatpak info org.chromium.Chromium >/dev/null 2>&1; then
    exec flatpak run org.chromium.Chromium "${FLAGS[@]}"
  fi
fi

if [[ -z "$BROWSER" ]]; then
  echo "No Chrome/Chromium found. Install one, or set SILO_BROWSER in config.env." >&2
  exit 1
fi

if [[ "$PROFILE_MODE" == "dedicated" ]] && [[ "$(basename "$BROWSER")" == google-chrome* ]]; then
  echo "Note: Google Chrome 137+ may ignore --load-extension." >&2
  echo "If navigation does not work, load the extension manually and use" >&2
  echo "SILO_PROFILE_MODE=default, or use Chromium for dedicated mode." >&2
fi

exec "$BROWSER" "${FLAGS[@]}"
