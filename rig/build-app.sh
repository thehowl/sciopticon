#!/usr/bin/env bash
# Build the runnable Linux TV app jar. Needs a JDK with javac (Gradle uses it
# for the shared KMP module's Java compilation step).
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$DIR/.." && pwd)"
LOG_DIR="${RIG_LOG_DIR:-$DIR/logs}"
mkdir -p "$LOG_DIR"

find_jdk() {
  local candidate
  for candidate in \
    "${JAVA_HOME:-}" \
    "$HOME/.local/jdks/java-21-openjdk-amd64" \
    "/usr/lib/jvm/java-21-openjdk-amd64" \
    "/usr/lib/jvm/java-25-openjdk-amd64"; do
    if [[ -n "$candidate" && -x "$candidate/bin/javac" && -x "$candidate/bin/java" ]]; then
      echo "$candidate"
      return 0
    fi
  done
  return 1
}

JDK="${SCIOPTICON_JDK:-$(find_jdk || true)}"
if [[ -z "$JDK" ]]; then
  echo "No JDK with javac found; set SCIOPTICON_JDK to a JDK 21+ installation." >&2
  exit 1
fi
export JAVA_HOME="$JDK"

cd "$ROOT"
./gradlew :linuxTvApp:packageUberJarForCurrentOS \
  --console=plain "$@"
JAR="$ROOT/linuxTvApp/build/compose/jars/sciopticon-linux-x64-$(cat "$ROOT/VERSION").jar"
if [[ ! -f "$JAR" ]]; then
  echo "Expected app jar missing: $JAR" >&2
  exit 1
fi
echo "$JAR"
