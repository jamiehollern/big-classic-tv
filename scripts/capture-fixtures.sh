#!/usr/bin/env bash
# Refresh testdata/real from the provider, through the debug build on the TV.
# The app downloads the real responses, scrubs them on the device (credentials,
# server address, URLs, IPs) and keeps a small sample; only that sample is pulled.
# It runs in the background: nothing changes on the TV screen.
#   scripts/capture-fixtures.sh
set -euo pipefail
cd "$(dirname "$0")/.."
serial="$(cat .device)"
remote=/sdcard/Android/data/tv.bigclassic/files/fixtures

adb -s "$serial" shell pm path tv.bigclassic >/dev/null || { echo "Install the debug build first: scripts/tv.sh run" >&2; exit 1; }
adb -s "$serial" logcat -c
adb -s "$serial" shell am broadcast --include-stopped-packages -n tv.bigclassic/dev.iptiv.data.debug.FixtureCaptureReceiver >/dev/null
echo "Capturing (the guide download takes a minute)…"
for _ in $(seq 1 90); do
  line="$(adb -s "$serial" logcat -d -s BigClassic:I | grep 'fixtures:' | tail -1 || true)"
  [[ -n $line ]] && break
  sleep 2
done
[[ -n ${line:-} ]] || { echo "No answer from the app. Is it the debug build?" >&2; exit 1; }
echo "${line##*fixtures: }"
[[ $line == *"leak check passed"* ]] || { echo "Not pulling anything." >&2; exit 1; }
rm -rf testdata/real && mkdir -p testdata/real
adb -s "$serial" pull "$remote/." testdata/real >/dev/null
adb -s "$serial" shell rm -rf "$remote"
ls -lh testdata/real
