#!/usr/bin/env bash
# Start the Linux TV app invisibly on the rig display. Writes pid + log under
# rig/logs and keeps durable state under rig/.state by default.
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$DIR/.." && pwd)"
STATE_DIR="${SCIOPTICON_RIG_STATE:-$DIR/.state}"
LOG_DIR="${RIG_LOG_DIR:-$DIR/logs}"
DATA_DIR="${SCIOPTICON_DATA_DIR:-$STATE_DIR/app-data}"
DISPLAY_NUM="${RIG_DISPLAY:-:99}"
if [[ "${RIG_VISIBLE:-0}" == "1" ]]; then DISPLAY_NUM="${DISPLAY:?No display set}"; fi
mkdir -p "$LOG_DIR" "$DATA_DIR"

if [[ -z "${SCIOPTICON_RIG_BINARY:-}" && "${SCIOPTICON_SKIP_BUILD:-0}" != "1" ]]; then
  "$DIR/with-display.sh" "$DIR/build-app.sh" >/dev/null
fi
JAR="$ROOT/linuxTvApp/build/compose/jars/sciopticon-linux-x64-$(cat "$ROOT/VERSION").jar"
if [[ -z "${SCIOPTICON_RIG_BINARY:-}" && ! -f "$JAR" ]]; then
  echo "Build first: $DIR/build-app.sh" >&2
  exit 1
fi
JDK="${SCIOPTICON_JDK:-}"
if [[ -z "$JDK" ]]; then
  for candidate in \
    "$HOME/.local/jdks/java-21-openjdk-amd64" \
    "/usr/lib/jvm/java-21-openjdk-amd64" \
    "/usr/lib/jvm/java-25-openjdk-amd64"; do
    if [[ -x "$candidate/bin/java" ]]; then JDK="$candidate"; break; fi
  done
fi
JAVA_BIN="${JDK:+$JDK/bin/java}"
JAVA_BIN="${JAVA_BIN:-$(command -v java)}"

"$DIR/with-display.sh" true
"$DIR/ensure-gamepad.sh"

LOG="$LOG_DIR/app.log"
PID_FILE="$LOG_DIR/app.pid"
if [[ -n "${SCIOPTICON_RIG_BINARY:-}" ]]; then
  command=("$SCIOPTICON_RIG_BINARY")
else
  # The JAR can be rebuilt while a previous JVM is still loading classes.
  RUN_JAR="$LOG_DIR/sciopticon.jar"
  cp --reflink=auto "$JAR" "$RUN_JAR.tmp"
  mv "$RUN_JAR.tmp" "$RUN_JAR"
  command=("$JAVA_BIN" -jar "$RUN_JAR")
fi
# Xvfb needs software rendering. Keep the shipped renderer selection on
# Gamescope so the test covers accelerated Compose and video together.
if [[ "${RIG_GAMESCOPE:-0}" != "1" ]]; then
  export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Dskiko.renderApi=SOFTWARE"
fi
# This uinput Xbox pad emits digital LT/RT as well as trigger axes. Its
# Back and Start buttons are consequently two slots after a stock 360 pad.
export SDL_GAMECONTROLLERCONFIG="${SDL_GAMECONTROLLERCONFIG:-030081b85e0400008e02000014010000,Rig Xbox 360,a:b0,b:b1,x:b2,y:b3,leftshoulder:b4,rightshoulder:b5,back:b8,start:b9,guide:b10,leftstick:b11,rightstick:b12,lefttrigger:a2,righttrigger:a5,dpdown:h0.4,dpleft:h0.8,dpright:h0.2,dpup:h0.1,leftx:a0,lefty:a1,rightx:a3,righty:a4,platform:Linux,}"
nohup env -u WAYLAND_DISPLAY XDG_SESSION_TYPE=x11 \
  DISPLAY="$DISPLAY_NUM" \
  SCIOPTICON_DATA_DIR="$DATA_DIR" \
  SCIOPTICON_SERVER_URL="${SCIOPTICON_SERVER_URL-http://127.0.0.1:8091}" \
  SCIOPTICON_MUTE_AUDIO="${SCIOPTICON_MUTE_AUDIO:-1}" \
  SCIOPTICON_DEVICE_NAME="${SCIOPTICON_DEVICE_NAME:-}" \
  SCIOPTICON_FULLSCREEN="${SCIOPTICON_FULLSCREEN:-1}" \
  SCIOPTICON_RIG_TRACE="${SCIOPTICON_RIG_TRACE:-1}" \
  "${command[@]}" >"$LOG" 2>&1 &
echo $! >"$PID_FILE"
echo "started Sciopticon pid $(cat "$PID_FILE") on display $DISPLAY_NUM (data: $DATA_DIR)"
