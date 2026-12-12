#!/usr/bin/env bash
# Small CLI for the virtual gamepad control API.
#   ./pad.sh press A
#   ./pad.sh release A
#   ./pad.sh axis x 0.8
#   ./pad.sh reset
#   ./pad.sh state
set -euo pipefail
PAD_URL="${PAD_URL:-http://127.0.0.1:8766}"
cmd="${1:-state}"
case "$cmd" in
  press)
    curl -fsS -X POST "$PAD_URL/press" -H 'Content-Type: application/json' \
      -d "{\"button\":\"${2:?button}\",\"value\":1}" ;;
  release)
    curl -fsS -X POST "$PAD_URL/press" -H 'Content-Type: application/json' \
      -d "{\"button\":\"${2:?button}\",\"value\":0}" ;;
  axis)
    curl -fsS -X POST "$PAD_URL/axis" -H 'Content-Type: application/json' \
      -d "{\"axis\":\"${2:?axis}\",\"value\":${3:?value}}" ;;
  reset)
    curl -fsS -X POST "$PAD_URL/reset" ;;
  state|*)
    curl -fsS "$PAD_URL/state" ;;
esac
echo
