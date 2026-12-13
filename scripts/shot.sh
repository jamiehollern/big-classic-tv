#!/usr/bin/env bash
# Debug builds: capture the app's UI layer from the TV into a local PNG.
#   scripts/shot.sh <name> [output-dir]
set -euo pipefail
cd "$(dirname "$0")/.."
serial="$(cat .device)"
name="${1:?usage: scripts/shot.sh <name> [output-dir]}"
out="${2:-build/shots}"
mkdir -p "$out"
adb -s "$serial" shell am start -n tv.bigclassic/dev.iptiv.MainActivity --es shot "$name" >/dev/null
sleep 1.5
adb -s "$serial" pull "/sdcard/Android/data/tv.bigclassic/files/shots/$name.png" "$out/$name.png" >/dev/null
echo "$out/$name.png"
